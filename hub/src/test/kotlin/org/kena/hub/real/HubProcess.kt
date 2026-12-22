package org.kena.hub.real

import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.sql.ResultSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.kena.core.CertificatePin
import org.kena.core.Event
import org.kena.core.KenaJson
import org.kena.core.PinnedTrustManager
import org.sqlite.SQLiteConfig

/** A free port on this PC, at the time of asking. */
fun freePort(): Int = ServerSocket(0).use { it.localPort }

/** An HTTPS client that trusts only the certificate with this fingerprint, as the app does. */
fun pinnedClient(pin: CertificatePin): OkHttpClient.Builder {
    val trust = PinnedTrustManager(pin)
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
    return OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, trust).hostnameVerifier { _, _ -> true }
}

/** One row of the hub's event log. */
data class StoredEvent(
    val event: Event,
    val device: String,
    val person: String,
    val sequence: Long,
    val hubTimeMillis: Long,
    val timeUncertain: Boolean,
)

/** One record from a lost hub. [device] is the phone's ID here. */
data class CarriedRow(val id: String, val device: String, val json: String, val accepted: Boolean, val note: String?)

/**
 * The real hub (`org.kena.hub.MainKt`) as its own process, listening on 127.0.0.1 only, with its data in [folder].
 *
 * [start], [stop] (SIGTERM), [kill] (SIGKILL) and [restart] keep the same folder and ports. [restore] runs the real
 * `restore` command and moves the hub to the restored folder. Output goes to [log]. [close], or the end of this
 * JVM, kills the process. The database is only ever read here, never written: an admin's actions go through the
 * web pages (see [HubAdmin]).
 *
 * Each process has a temporary folder of its own, deleted once it is gone. SQLite unpacks its library there, and a
 * killed hub cannot tidy up: `/tmp` is often kept in memory, where hundreds of copies add up.
 *
 * The classpath is the system property `kena.hub.classpath` (set by Gradle), or else this JVM's own.
 */
class HubProcess(
    folder: Path,
    val log: Path,
    val port: Int = freePort(),
    val webPort: Int = freePort(),
) : AutoCloseable {
    var folder: Path = folder
        private set
    private var process: Process? = null
    private var temporary: Path? = null

    /** Known once the hub has started. */
    val pin: CertificatePin get() = checkNotNull(knownPin) { "The hub has not been started" }
    private var knownPin: CertificatePin? = null

    private val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
    private val classpath = System.getProperty("kena.hub.classpath") ?: System.getProperty("java.class.path")

    val alive: Boolean get() = process?.isAlive == true

    fun start(): HubProcess {
        check(!alive) { "The hub is already running" }
        Files.createDirectories(log.toAbsolutePath().parent)
        val logged = if (Files.exists(log)) Files.size(log) else 0
        val ownTemporary = newTemporary()
        val builder = ProcessBuilder(java, "-Xmx512m", "-Djava.io.tmpdir=$ownTemporary", "-cp", classpath, "org.kena.hub.MainKt")
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
        builder.environment().putAll(
            mapOf(
                "KENA_HUB_HOST" to "127.0.0.1",
                "KENA_HUB_DATA" to folder.toAbsolutePath().toString(),
                "KENA_HUB_PORT" to port.toString(),
                "KENA_HUB_WEB_PORT" to webPort.toString(),
            ),
        )
        temporary = ownTemporary
        val started = builder.start()
        process = started
        running += started
        awaitReady(logged)
        return this
    }

    /** Ready when `/v1/status` answers and the pages do. */
    private fun awaitReady(logFrom: Long) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        var last: Exception? = null
        while (System.nanoTime() < end) {
            check(alive) { "The hub stopped while starting:\n${logText().takeLast(3000)}" }
            try {
                val output = Files.readAllBytes(log).let { it.copyOfRange(logFrom.toInt(), it.size) }.decodeToString()
                val found = Regex("Certificate fingerprint: ([0-9a-fA-F:]+)").find(output)
                if (found != null && "Hub pages" in output) {
                    knownPin = CertificatePin.parse(found.groupValues[1])
                    pinnedClient(pin).build().newCall(Request.Builder().url("https://127.0.0.1:$port/v1/status").build())
                        .execute().use { check(it.code == 200) }
                    OkHttpClient().newCall(Request.Builder().url("http://127.0.0.1:$webPort/kena.css").build())
                        .execute().use { check(it.code == 200) }
                    return
                }
            } catch (e: Exception) {
                last = e
            }
            Thread.sleep(50)
        }
        kill()
        throw IllegalStateException("The hub did not answer:\n${logText().takeLast(3000)}", last)
    }

    /** A normal stop, as when the PC shuts down. */
    fun stop() {
        val running = process ?: return
        running.destroy()
        check(running.waitFor(30, TimeUnit.SECONDS)) { "The hub did not stop" }
        forget()
    }

    /** Pulls the plug: SIGKILL. */
    fun kill() {
        val running = process ?: return
        running.destroyForcibly()
        check(running.waitFor(30, TimeUnit.SECONDS)) { "The hub could not be killed" }
        forget()
    }

    private fun forget() {
        process?.let(running::remove)
        process = null
        temporary?.let(::deleteTemporary)
        temporary = null
    }

    fun restart(): HubProcess {
        stop()
        return start()
    }

    /**
     * Runs `restore <file> <into>` with the passphrase on standard input. The hub must be stopped; it uses [into]
     * from the next [start].
     */
    fun restore(file: Path, passphrase: String, into: Path) {
        check(!alive) { "Stop the hub before restoring" }
        val ownTemporary = newTemporary()
        val command = ProcessBuilder(
            java, "-Djava.io.tmpdir=$ownTemporary", "-cp", classpath, "org.kena.hub.MainKt", "restore", "$file", "$into",
        )
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
            .start()
        running += command
        try {
            command.outputStream.use { it.write("$passphrase\n".toByteArray()) }
            check(command.waitFor(60, TimeUnit.SECONDS)) { "Restore did not finish" }
            check(command.exitValue() == 0) { "Restore failed:\n${logText().takeLast(2000)}" }
        } finally {
            command.destroyForcibly().waitFor(30, TimeUnit.SECONDS)
            running.remove(command)
            deleteTemporary(ownTemporary)
        }
        folder = into
    }

    /**
     * Limits how big a file the running hub may write (`prlimit --fsize`, soft limit only), so that writes fail as
     * on a full disk. Null lifts the limit again.
     */
    fun limitFileSize(bytes: Long?) {
        val pid = checkNotNull(process).pid()
        val set = ProcessBuilder("prlimit", "--pid=$pid", "--fsize=${bytes ?: "unlimited"}:unlimited").inheritIO().start()
        check(set.waitFor() == 0) { "prlimit failed" }
    }

    fun logText(): String = if (Files.exists(log)) File(log.toString()).readText() else ""

    // --- Looking into the database, read only ---
    fun <T> query(sql: String, row: (ResultSet) -> T): List<T> {
        val config = SQLiteConfig().apply { setReadOnly(true); busyTimeout = 10_000 }
        return config.createConnection("jdbc:sqlite:${folder.resolve("hub.db")}").use { db ->
            db.createStatement().use { s ->
                s.executeQuery(sql).use { results -> buildList { while (results.next()) add(row(results)) } }
            }
        }
    }

    fun count(table: String, where: String = "1"): Int = query("SELECT count(*) FROM $table WHERE $where") { it.getInt(1) }.single()

    /** Event ID to the JSON exactly as stored. */
    fun eventJson(): Map<String, String> = query("SELECT id, json FROM event") { it.getString(1) to it.getString(2) }.toMap()

    fun events(): Map<String, StoredEvent> = query(
        "SELECT id, json, device_id, person_id, sequence, hub_time_millis, time_uncertain FROM event",
    ) {
        val event = KenaJson.decodeFromString<Event>(it.getString(2))
        check(event.id.value == it.getString(1)) { "Row ${it.getString(1)} holds another event" }
        event.id.value to
            StoredEvent(event, it.getString(3), it.getString(4), it.getLong(5), it.getLong(6), it.getBoolean(7))
    }.toMap()

    /** What phones handed over from a lost hub, exactly as kept, with why it was left behind. */
    fun carried(): List<CarriedRow> = query("SELECT id, device_id, json, accepted_millis IS NOT NULL, note FROM carried_event") {
        CarriedRow(it.getString(1), it.getString(2), it.getString(3), it.getBoolean(4), it.getString(5))
    }

    override fun close() = kill()

    private companion object {
        val running: MutableSet<Process> = ConcurrentHashMap.newKeySet()
        val temporaries: MutableSet<Path> = ConcurrentHashMap.newKeySet()

        fun newTemporary(): Path = Files.createTempDirectory("kena-hub-").also(temporaries::add)

        fun deleteTemporary(folder: Path) {
            folder.toFile().deleteRecursively()
            temporaries.remove(folder)
        }

        init {
            Runtime.getRuntime().addShutdownHook(Thread {
                running.forEach { it.destroyForcibly() }
                running.forEach { it.waitFor(5, TimeUnit.SECONDS) }
                temporaries.forEach { it.toFile().deleteRecursively() }
            })
        }
    }
}

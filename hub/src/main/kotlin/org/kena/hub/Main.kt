package org.kena.hub

import java.nio.file.Path
import kotlin.system.exitProcess
import org.kena.hub.api.HubAnnouncer
import org.kena.hub.backup.NightlyBackup
import org.kena.hub.backup.restore
import org.kena.hub.data.HubDataException
import org.kena.hub.data.HubStore
import org.kena.hub.web.webServer

const val DEFAULT_PORT = 8443
const val DEFAULT_WEB_PORT = 8080

/** With no arguments, runs the hub. `restore <file> <folder>` puts a backup into an empty folder. */
fun main(args: Array<String>) {
    when {
        args.isEmpty() -> run()
        args.size == 3 && args[0] == "restore" -> restoreBackup(Path.of(args[1]), Path.of(args[2]))
        else -> {
            System.err.println("Usage: hub [restore <backup file> <empty folder>]")
            exitProcess(2)
        }
    }
}

private fun run() {
    val directory = Path.of(System.getenv("KENA_HUB_DATA") ?: "hub-data")
    val port = System.getenv("KENA_HUB_PORT")?.toInt() ?: DEFAULT_PORT
    val host = System.getenv("KENA_HUB_HOST") ?: "0.0.0.0"
    val identity = HubIdentity.loadOrCreate(directory)
    println("Certificate fingerprint: ${identity.pin}")
    val store = HubStore(directory, identity.pin, port)
    val server = hubServer(identity, port, host, store)
    val webPort = System.getenv("KENA_HUB_WEB_PORT")?.toInt() ?: DEFAULT_WEB_PORT
    val pages = webServer(store, webPort)
    val announcer = HubAnnouncer(port)
    val backup = NightlyBackup(store)
    Runtime.getRuntime().addShutdownHook(
        Thread {
            announcer.close()
            pages.stop(500, 3000)
            server.stop(1000, 5000)
            backup.close()
            store.close()
        },
    )
    // What failed before may work now, for example after an update.
    runCatching { store.retryFailed() }
    server.start()
    // The pages for the hub PC have their own listener, which the network cannot reach.
    pages.start()
    println("Hub pages, on this PC only: http://localhost:$webPort")
    // A hub that only listens to its own PC has nothing to announce.
    if (host != "127.0.0.1") announcer.start()
    backup.start()
    Thread.currentThread().join()
}

private fun restoreBackup(file: Path, folder: Path) {
    val console = System.console()
    val passphrase = if (console != null) {
        String(console.readPassword("Backup passphrase: ") ?: CharArray(0))
    } else {
        readlnOrNull().orEmpty()
    }
    try {
        restore(file, passphrase, folder)
        println("Restored. Start the hub with KENA_HUB_DATA set to that folder.")
    } catch (e: HubDataException) {
        System.err.println(e.message)
        exitProcess(1)
    }
}

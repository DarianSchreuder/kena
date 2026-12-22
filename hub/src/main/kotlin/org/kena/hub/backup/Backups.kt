package org.kena.hub.backup

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.security.DigestInputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.inputStream
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import org.kena.hub.data.BackupStatus
import org.kena.hub.data.Db
import org.kena.hub.data.HubDataException
import org.kena.hub.data.bytes
import org.kena.hub.data.pbkdf2

/**
 * Encrypted copies of the database and the hub's certificate. The certificate must be included: phones trust
 * only that one, so a restore without it would mean pairing every phone again.
 *
 * So that nights need no typing, the key derived from the passphrase (never the passphrase) is kept in
 * `hub_setting`. Someone who has the hub PC already has the data that key protects.
 */
internal class Backups(
    private val db: Db,
    private val folder: Path,
    private val zone: ZoneId,
    private val random: SecureRandom,
    private val iterations: Int,
    private val now: () -> Long,
) {
    fun status(): BackupStatus = db.read {
        BackupStatus(
            db.setting(FOLDER)?.let(Path::of),
            db.setting(LAST_SUCCESS)?.toLong(),
            db.setting(LAST_FILE)?.let(Path::of),
            db.setting(LAST_ERROR),
        )
    }

    fun setUp(target: Path, passphrase: String) {
        if (passphrase.length < MIN_PASSPHRASE) {
            throw HubDataException("The backup passphrase needs at least $MIN_PASSPHRASE characters.")
        }
        val destination = target.toAbsolutePath().normalize()
        try {
            destination.createDirectories()
        } catch (e: IOException) {
            throw HubDataException("The backup folder cannot be made. Check the drive and the folder name.", e)
        }
        if (!Files.isWritable(destination)) throw HubDataException("The hub cannot write to that folder.")
        val salt = random.bytes(16)
        val key = pbkdf2(passphrase, salt, iterations)
        val base64 = Base64.getEncoder()
        db.write {
            db.setSetting(FOLDER, destination.toString())
            db.setSetting(KEY, base64.encodeToString(key))
            db.setSetting(SALT, base64.encodeToString(salt))
            db.setSetting(ITERATIONS, iterations.toString())
            db.setSetting(LAST_ERROR, null)
        }
    }

    /** One at a time, so the nightly run and a button press cannot collide. */
    @Synchronized
    fun backUpNow(): Path = try {
        val (target, key) = db.read { settings() }
        val file = create(target, key)
        db.write {
            db.setSetting(LAST_SUCCESS, now().toString())
            db.setSetting(LAST_FILE, file.toString())
            db.setSetting(LAST_ERROR, null)
        }
        prune(target, file)
        file
    } catch (e: Exception) {
        val message = if (e is HubDataException) {
            e.message!!
        } else {
            "The backup could not be written. Check that the backup drive is connected and has space."
        }
        db.write { db.setSetting(LAST_ERROR, message) }
        throw HubDataException(message, e)
    }

    private fun settings(): Pair<Path, BackupKey> {
        val target = db.setting(FOLDER) ?: throw HubDataException("Choose a backup folder and passphrase first.")
        val base64 = Base64.getDecoder()
        val key = BackupKey(
            base64.decode(db.setting(KEY)), base64.decode(db.setting(SALT)), checkNotNull(db.setting(ITERATIONS)).toInt(),
        )
        return Path.of(target) to key
    }

    private fun create(target: Path, key: BackupKey): Path {
        // A missing USB drive must be an error, not a new folder on the system disk.
        if (!target.isDirectory()) throw HubDataException("The backup folder is not there. Is the drive connected?")
        val name = "kena-backup-" + STAMP.format(Instant.ofEpochMilli(now()).atZone(zone)) + ".kenabak"
        val temporary = target.resolve("$name.tmp")
        val work = Files.createTempDirectory(folder, "snapshot-")
        val snapshot = work.resolve(DATABASE)
        try {
            db.read { db.update("VACUUM INTO ?", snapshot.toString()) }
            val files = listOf(snapshot) + IDENTITY.map(folder::resolve).filter(Files::exists)
            temporary.deleteIfExists()
            FileChannel.open(temporary, CREATE_NEW, WRITE).use { channel ->
                val out: OutputStream = Channels.newOutputStream(channel)
                BackupFile.write(out, key, files, random)
                channel.force(true)
            }
            check(temporary, key, files)
            return Files.move(temporary, target.resolve(name), ATOMIC_MOVE)
        } finally {
            temporary.deleteIfExists()
            work.toFile().deleteRecursively()
        }
    }

    /** Reads the new file back and compares it with what went in. */
    private fun check(file: Path, key: BackupKey, originals: List<Path>) {
        val expected = originals.associate { it.name to it.inputStream().use(::digest) }
        val found = mutableMapOf<String, String>()
        BackupFile.verify(file, key) { name, content -> found[name] = digest(content) }
        if (found != expected) throw HubDataException("The backup did not read back correctly.")
    }

    private fun digest(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(input, digest).transferTo(OutputStream.nullOutputStream())
        return Base64.getEncoder().encodeToString(digest.digest())
    }

    /** Only files with exactly our names are ever deleted, and never the one just made. */
    private fun prune(target: Path, newest: Path) {
        runCatching {
            target.listDirectoryEntries()
                .filter { OUR_NAME.matches(it.name) && it.name != newest.name }
                .sortedByDescending { it.name }
                .drop(KEEP - 1)
                .forEach { it.deleteIfExists() }
        }
    }

    companion object {
        const val DATABASE = "hub.db"
        val IDENTITY = listOf("hub.jks", "hub.key")
        const val KEEP = 14
        const val MIN_PASSPHRASE = 12
        private const val FOLDER = "backup.folder"
        private const val KEY = "backup.key"
        private const val SALT = "backup.salt"
        private const val ITERATIONS = "backup.iterations"
        private const val LAST_SUCCESS = "backup.lastSuccess"
        private const val LAST_FILE = "backup.lastFile"
        private const val LAST_ERROR = "backup.lastError"
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
        private val OUR_NAME = Regex("kena-backup-\\d{8}-\\d{6}-\\d{3}\\.kenabak")
    }
}

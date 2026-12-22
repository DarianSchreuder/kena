package org.kena.hub.backup

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.outputStream
import org.kena.hub.data.Changes
import org.kena.hub.data.Db
import org.kena.hub.data.HubDataException
import org.kena.hub.data.HubDatabase

/**
 * Puts a backup into [target], which must not already hold a hub. Nothing is written there until the whole
 * file has been checked. Stop the hub first.
 */
fun restore(file: Path, passphrase: String, target: Path, now: Long = System.currentTimeMillis()) {
    val database = target.resolve(Backups.DATABASE)
    if (database.exists()) {
        throw HubDataException("That folder already has a hub database. Restore into an empty folder.")
    }
    if (!file.exists()) throw HubDataException("The backup file was not found.")
    val expected = listOf(Backups.DATABASE) + Backups.IDENTITY
    val names = mutableListOf<String>()
    BackupFile.read(file, passphrase) { name, _ -> names += name }
    if (names.distinct() != names || Backups.DATABASE !in names || !expected.containsAll(names)) {
        throw HubDataException("This backup does not hold what a hub backup should.")
    }

    target.createDirectories()
    if ("posix" in target.fileSystem.supportedFileAttributeViews()) {
        Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rwx------"))
    }
    val work = Files.createTempDirectory(target, "restore-")
    try {
        BackupFile.read(file, passphrase) { name, content ->
            work.resolve(name).outputStream().use { content.transferTo(it) }
        }
        moveForward(work.resolve(Backups.DATABASE), now)
        // Left behind by an earlier database, these would be read as part of the restored one.
        listOf("-wal", "-shm", "-journal").forEach { target.resolve(Backups.DATABASE + it).deleteIfExists() }
        // The database goes last: without it, a restore that was cut off can simply be run again.
        for (name in Backups.IDENTITY.filter { it in names } + Backups.DATABASE) {
            Files.move(work.resolve(name), target.resolve(name), REPLACE_EXISTING)
        }
    } finally {
        work.toFile().deleteRecursively()
    }
}

/**
 * Phones may have downloaded changes that this copy never had. Moving every change above a new base makes
 * each of them start again. See "Downloading changes" in the sync protocol.
 */
private fun moveForward(database: Path, now: Long) {
    Db(HubDatabase.open(database)).use { db ->
        if (db.first("PRAGMA integrity_check") { it.getString(1) } != "ok") {
            throw HubDataException("The database in this backup is damaged.")
        }
        db.write {
            val counter = checkNotNull(db.first("SELECT value FROM change_counter") { it.getLong(1) })
            val base = maxOf(counter, now)
            db.update("UPDATE change_counter SET value = value + ?", base)
            Changes.TABLES.forEach { db.update("UPDATE $it SET changed_at = changed_at + ?", base) }
            db.setSetting(Changes.RESTORE_BASE, base.toString())
            db.update("DELETE FROM hub_setting WHERE name LIKE ?", Changes.RESTORE_SEQUENCE + "%")
            db.update(
                "INSERT INTO hub_setting SELECT ? || device_id, max(sequence) FROM event GROUP BY device_id",
                Changes.RESTORE_SEQUENCE,
            )
            db.update("UPDATE pairing_code SET used = 1")
            // A phone revoked after this backup was made is not revoked in it, so nobody gets in unconfirmed.
            db.update("UPDATE device SET held = 1 WHERE revoked = 0 AND token_hash NOT LIKE 'none:%'")
        }
    }
}

package org.kena.hub.web

import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.h2
import kotlinx.html.p

private const val MIN_PASSPHRASE_LENGTH = 12

internal val backupRoutes = listOf(
    get("/backup", Access.ADMIN) {
        val status = data.backupStatus()
        val warning = backupWarning()
        session()
        Reply.Page("Backup") {
            if (warning != null) warning(warning)
            p { +"The hub makes an encrypted copy of its records every night." }
            p { +"Folder: ${status.folder ?: "not chosen"}" }
            p { +"Last successful backup: ${status.lastSuccessMillis?.let(::time) ?: "never"}" }
            status.lastFile?.let { p { +"File: $it" } }
            status.lastError?.let { warning("The last attempt failed: $it") }
            if (status.folder != null) action("/backup/run", "Back up now")

            h2 { +"Set up backup" }
            p {
                +"Choose a folder, best on a USB drive. Write the passphrase down and keep it away from this PC. "
                +"Without it a backup cannot be opened, and the hub does not keep it."
            }
            post("/backup/setup", classes = "stack") {
                field("folder", "Folder, such as E:\\Kena", status.folder?.toString().orEmpty())
                field("passphrase", "Passphrase (at least $MIN_PASSPHRASE_LENGTH characters)", type = InputType.password)
                field("again", "Passphrase again", type = InputType.password)
                button { +"Save" }
            }
        }
    },

    post("/backup/setup", Access.ADMIN) {
        val passphrase = form["passphrase"]
        if (passphrase.length < MIN_PASSPHRASE_LENGTH) {
            refuse("The passphrase needs at least $MIN_PASSPHRASE_LENGTH characters.")
        }
        if (passphrase != form["again"]) refuse("The two passphrases are not the same.")
        val folder = try {
            Path.of(form["folder"].trim())
        } catch (e: InvalidPathException) {
            refuse("That is not a folder name.")
        }
        if (!folder.isAbsolute) refuse("Give the whole folder name, starting at the drive.")
        data.setUpBackup(folder, passphrase)
        redirect("/backup", "Backup is set up. Make one now to check that it works.")
    },

    post("/backup/run", Access.ADMIN) {
        try {
            data.backUpNow()
        } catch (e: IOException) {
            refuse("The backup could not be written. Check that the folder or drive is there.")
        }
        redirect("/backup", "Backup made.")
    },
)

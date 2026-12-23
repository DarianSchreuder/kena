package org.kena.hub.web

import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.html.*

private const val MIN_PASSPHRASE_LENGTH = 12

private fun Context.backupForm(on: FlowContent, folder: String) = with(on) {
    p {
        +"Choose a folder, best on a USB drive. Write the passphrase down and keep it away from this PC. "
        +"Without it a backup cannot be opened, and the hub does not keep it."
    }
    post("/backup/setup", classes = "stack") {
        field("folder", "Folder, such as E:\\Kena", folder)
        field("passphrase", "Passphrase (at least $MIN_PASSPHRASE_LENGTH characters)", type = InputType.password)
        field("again", "Passphrase again", type = InputType.password)
        button { +"Save" }
    }
}

internal val backupRoutes = listOf(
    get("/backup", Access.ADMIN) {
        val status = data.backupStatus()
        val warning = backupWarning()
        session()
        Reply.Page("Backup") {
            if (warning != null) warning(warning)
            status.lastError?.let { warning("The last attempt failed: $it") }
            if (status.folder == null) {
                p { +"The hub can make an encrypted copy of its records every night. Set it up once, here." }
                div("box") { backupForm(this, status.folder?.toString().orEmpty()) }
                return@Page
            }
            div("box") {
                h2 { +"An encrypted copy is made every night" }
                dl("facts") {
                    dt { +"Last backup" }
                    dd { +(status.lastSuccessMillis?.let(::time) ?: "Never") }
                    dt { +"Folder" }
                    dd { +status.folder.toString() }
                    status.lastFile?.let {
                        dt { +"File" }
                        dd { +it.fileName.toString() }
                    }
                }
                div("bar") {
                    action("/backup/run", "Back up now", style = "main")
                    popup("setup", "Change folder or passphrase", "Set up the backup again") {
                        backupForm(this, status.folder.toString())
                    }
                }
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

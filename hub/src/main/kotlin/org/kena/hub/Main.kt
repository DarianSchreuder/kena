package org.kena.hub

import java.nio.file.Path
import kotlin.system.exitProcess
import org.kena.hub.api.HubAnnouncer
import org.kena.hub.backup.NightlyBackup
import org.kena.hub.backup.restore
import org.kena.hub.data.HubDataException
import org.kena.hub.data.HubStore

const val DEFAULT_PORT = 8443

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
    val announcer = HubAnnouncer(port)
    val backup = NightlyBackup(store)
    Runtime.getRuntime().addShutdownHook(
        Thread {
            announcer.close()
            server.stop(1000, 5000)
            backup.close()
            store.close()
        },
    )
    server.start()
    // A hub that only listens to its own PC has nothing to announce.
    if (host != "127.0.0.1") announcer.start()
    backup.start()
    // The web pages for the hub PC start here, on their own listener: they need only `store` as HubData.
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

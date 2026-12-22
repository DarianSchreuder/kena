package org.kena.hub

import io.ktor.network.tls.certificates.buildKeyStore
import io.ktor.network.tls.certificates.saveToFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.kena.core.CertificatePin

/** The hub's own certificate. Created on first start and then kept, because phones pin it. */
class HubIdentity private constructor(val keyStore: KeyStore, val password: CharArray) {
    val pin: CertificatePin
        get() = CertificatePin.of(keyStore.getCertificate(ALIAS) as X509Certificate)

    companion object {
        const val ALIAS = "kena-hub"
        private const val TEN_YEARS_IN_DAYS = 3650L

        fun loadOrCreate(directory: Path): HubIdentity {
            directory.createDirectories()
            restrictToOwner(directory)
            val storeFile = directory.resolve("hub.jks")
            val passwordFile = directory.resolve("hub.key")
            if (storeFile.exists()) {
                val password = passwordFile.readText().toCharArray()
                return HubIdentity(KeyStore.getInstance(storeFile.toFile(), password), password)
            }
            val password = randomPassword()
            val store = buildKeyStore {
                certificate(ALIAS) {
                    this.password = password
                    domains = listOf("localhost")
                    daysValid = TEN_YEARS_IN_DAYS
                }
            }
            passwordFile.writeText(password)
            store.saveToFile(storeFile.toFile(), password)
            return HubIdentity(store, password.toCharArray())
        }

        private fun randomPassword(): String =
            ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

        // Windows has no POSIX permissions; the installer (M4) must restrict the folder there.
        private fun restrictToOwner(directory: Path) {
            if ("posix" in directory.fileSystem.supportedFileAttributeViews()) {
                Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"))
            }
        }
    }
}

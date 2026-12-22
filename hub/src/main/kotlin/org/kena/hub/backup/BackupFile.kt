package org.kena.hub.backup

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.Path
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.inputStream
import org.kena.hub.data.HubDataException
import org.kena.hub.data.bytes
import org.kena.hub.data.pbkdf2

/** Derived from the passphrase. The salt and iteration count travel with every file. */
class BackupKey(val key: ByteArray, val salt: ByteArray, val iterations: Int)

/**
 * The backup file: a header (magic and version, iterations, salt, a random value for this file), then
 * AES-256-GCM chunks of `last?`, length, data. Each file has its own key, so chunk numbers serve as nonces.
 * The header and the `last` mark are authenticated with every chunk, so a changed, cut short, reordered or
 * extended file is refused.
 */
internal object BackupFile {
    private val MAGIC = "KENABK01".toByteArray()
    private const val SALT = 16
    private const val FILE_RANDOM = 32
    private const val CHUNK = 1 shl 20
    private const val TAG = 16
    private const val MAX_ITERATIONS = 10_000_000

    /** Writes [files] as name, length and bytes. Does not close [out]. */
    fun write(out: OutputStream, key: BackupKey, files: List<Path>, random: SecureRandom) {
        val header = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).run {
                write(MAGIC)
                writeInt(key.iterations)
                write(key.salt)
                write(random.bytes(FILE_RANDOM))
            }
        }.toByteArray()
        out.write(header)
        val chunks = Encryptor(DataOutputStream(out), header, fileKey(key.key, header))
        val data = DataOutputStream(chunks)
        for (file in files) {
            data.writeUTF(file.fileName.toString())
            data.writeLong(java.nio.file.Files.size(file))
            file.inputStream().use { it.copyTo(data) }
        }
        data.writeUTF("")
        chunks.finish()
    }

    /**
     * Decrypts the whole file, giving each stored file to [onFile]. Throws [HubDataException] if the passphrase
     * is wrong or anything about the file is not as written, possibly after [onFile] has seen some of it.
     */
    fun read(file: Path, passphrase: String, onFile: (name: String, content: InputStream) -> Unit) {
        file.inputStream().buffered().use { input ->
            val header = input.readNBytes(MAGIC.size + 4 + SALT + FILE_RANDOM)
            if (header.size != MAGIC.size + 4 + SALT + FILE_RANDOM || !header.copyOf(MAGIC.size).contentEquals(MAGIC)) {
                throw HubDataException("This is not a Kena backup file.")
            }
            val iterations = ByteBuffer.wrap(header, MAGIC.size, 4).int
            if (iterations !in 1..MAX_ITERATIONS) throw damaged()
            val salt = header.copyOfRange(MAGIC.size + 4, MAGIC.size + 4 + SALT)
            read(input, header, pbkdf2(passphrase, salt, iterations), onFile)
        }
    }

    /** As [read], for checking a file just written, without deriving the key again. */
    fun verify(file: Path, key: BackupKey, onFile: (name: String, content: InputStream) -> Unit) {
        file.inputStream().buffered().use { input ->
            read(input, input.readNBytes(MAGIC.size + 4 + SALT + FILE_RANDOM), key.key, onFile)
        }
    }

    private fun read(input: InputStream, header: ByteArray, key: ByteArray, onFile: (String, InputStream) -> Unit) {
        val chunks = Decryptor(DataInputStream(input), header, fileKey(key, header))
        val data = DataInputStream(chunks)
        try {
            while (true) {
                val name = data.readUTF()
                if (name.isEmpty()) break
                val content = Limited(data, data.readLong())
                onFile(name, content)
                content.skipRest()
            }
        } catch (e: EOFException) {
            throw damaged()
        }
        if (chunks.read() != -1) throw damaged()
    }

    private fun damaged() = HubDataException("The passphrase is wrong, or the backup file is damaged.")

    private fun fileKey(key: ByteArray, header: ByteArray): SecretKeySpec {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        return SecretKeySpec(mac.doFinal(header), "AES")
    }

    private fun cipher(mode: Int, key: SecretKeySpec, header: ByteArray, index: Long, last: Boolean): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(TAG * 8, ByteBuffer.allocate(12).putInt(0).putLong(index).array()))
            updateAAD(header)
            updateAAD(byteArrayOf(if (last) 1 else 0))
        }

    private class Encryptor(private val out: DataOutputStream, private val header: ByteArray, private val key: SecretKeySpec) :
        OutputStream() {
        private val buffer = ByteArray(CHUNK)
        private var filled = 0
        private var index = 0L

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var at = off
            while (at < off + len) {
                if (filled == CHUNK) emit(last = false)
                val count = minOf(CHUNK - filled, off + len - at)
                b.copyInto(buffer, filled, at, at + count)
                filled += count
                at += count
            }
        }

        fun finish() {
            emit(last = true)
            out.flush()
        }

        private fun emit(last: Boolean) {
            val encrypted = cipher(Cipher.ENCRYPT_MODE, key, header, index++, last).doFinal(buffer, 0, filled)
            out.writeBoolean(last)
            out.writeInt(encrypted.size)
            out.write(encrypted)
            filled = 0
        }
    }

    private class Decryptor(private val input: DataInputStream, private val header: ByteArray, private val key: SecretKeySpec) :
        InputStream() {
        private var chunk = ByteArray(0)
        private var at = 0
        private var index = 0L
        private var finished = false

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (at == chunk.size) {
                if (finished) {
                    if (input.read() != -1) throw damaged()
                    return -1
                }
                next()
            }
            val count = minOf(len, chunk.size - at)
            chunk.copyInto(b, off, at, at + count)
            at += count
            return count
        }

        private fun next() {
            try {
                val last = input.readBoolean()
                val length = input.readInt()
                if (length !in TAG..CHUNK + TAG) throw damaged()
                val encrypted = ByteArray(length).also(input::readFully)
                chunk = cipher(Cipher.DECRYPT_MODE, key, header, index++, last).doFinal(encrypted)
                at = 0
                finished = last
            } catch (e: EOFException) {
                throw damaged()
            } catch (e: java.security.GeneralSecurityException) {
                throw damaged()
            }
        }
    }

    /** The next [remaining] bytes of [source]. */
    private class Limited(private val source: InputStream, private var remaining: Long) : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val count = source.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (count == -1) throw damaged()
            remaining -= count
            return count
        }

        fun skipRest() {
            val buffer = ByteArray(8192)
            while (read(buffer, 0, buffer.size) != -1) {}
        }
    }
}

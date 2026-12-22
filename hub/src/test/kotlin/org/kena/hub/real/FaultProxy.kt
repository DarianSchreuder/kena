package org.kena.hub.real

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * A plain TCP proxy on 127.0.0.1:[port] in front of the hub's HTTPS port. TLS passes through untouched, so the
 * phone still checks the hub's own certificate. [mode] applies to every connection, old and new.
 */
class FaultProxy(@Volatile var targetPort: Int, listenPort: Int = 0) : AutoCloseable {
    sealed interface Mode {
        data object Pass : Mode

        /** The hub cannot be reached: new connections are closed at once. */
        data object Offline : Mode

        /** Passes [bytes] more bytes from the phone, then closes that connection. Counted over all connections. */
        class CutUpload(bytes: Long) : Mode {
            internal val left = AtomicLong(bytes)
        }

        /**
         * Once [committed] is true, the next bytes from the hub are not passed on and the connection is closed.
         * [committed] is asked before every chunk, so a reply sent after the commit cannot slip through. It happens
         * once; then the proxy goes on as [then].
         */
        class DropReply(internal val then: Mode = Pass, internal val committed: () -> Boolean) : Mode
    }

    private val server = ServerSocket(listenPort, 100, InetAddress.getByName("127.0.0.1"))
    val port: Int = server.localPort
    private val open: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

    /** How often a connection was cut mid-upload, and how often a reply was dropped. */
    val cuts = AtomicInteger()
    val drops = AtomicInteger()

    /** Bytes read from phones, whether or not they were passed on. Shows that something was, or was not, sent. */
    val fromPhones = AtomicLong()

    @Volatile
    var mode: Mode = Mode.Pass
        set(value) {
            field = value
            if (value == Mode.Offline) closeAll()
        }

    init {
        thread(isDaemon = true, name = "fault-proxy-$port") {
            while (!server.isClosed) {
                val phone = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                connect(phone)
            }
        }
    }

    private fun connect(phone: Socket) {
        if (mode == Mode.Offline) return phone.close()
        val hub = try {
            Socket("127.0.0.1", targetPort)
        } catch (e: IOException) {
            return phone.close()
        }
        open += phone
        open += hub
        pump(phone, hub, fromPhone = true)
        pump(hub, phone, fromPhone = false)
    }

    private fun pump(from: Socket, to: Socket, fromPhone: Boolean) = thread(isDaemon = true) {
        val buffer = ByteArray(8 * 1024)
        try {
            while (true) {
                val count = from.getInputStream().read(buffer)
                if (count < 0) break
                if (fromPhone) fromPhones.addAndGet(count.toLong())
                var pass = count
                var close = false
                when (val now = mode) {
                    Mode.Pass -> Unit
                    Mode.Offline -> break
                    is Mode.CutUpload -> if (fromPhone) {
                        val before = now.left.getAndAdd(-count.toLong())
                        if (before < count) {
                            pass = before.coerceAtLeast(0).toInt()
                            close = true
                            cuts.incrementAndGet()
                        }
                    }
                    is Mode.DropReply -> if (!fromPhone && now.committed()) {
                        drops.incrementAndGet()
                        mode = now.then
                        break
                    }
                }
                to.getOutputStream().write(buffer, 0, pass)
                if (close) break
            }
        } catch (e: IOException) {
            // Either end went away.
        } finally {
            listOf(from, to).forEach {
                it.close()
                open -= it
            }
        }
    }

    fun closeAll() = open.toList().forEach { it.close() }

    override fun close() {
        server.close()
        closeAll()
    }
}

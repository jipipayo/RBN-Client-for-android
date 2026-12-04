package rbn.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

enum class Feed(val port: Int) { CW_RTTY(7000), DIGITAL(7001) }

sealed interface RbnEvent {
    data object Connecting : RbnEvent
    data object Connected : RbnEvent
    data class Disconnected(val reason: String) : RbnEvent
    data class Received(val spot: Spot) : RbnEvent
    data class Unrecognized(val line: String) : RbnEvent
}

class RbnClient(
    private val callsign: String,
    private val port: Int,
    private val host: String = "telnet.reversebeacon.net",
    private val idleTimeoutMillis: Long = 120_000,
    private val initialBackoffMillis: Long = 1_000,
) {
    /** Connects while collected and reconnects with exponential backoff. Cancel to stop. */
    fun events(): Flow<RbnEvent> = flow {
        var backoff = initialBackoffMillis
        while (true) {
            emit(RbnEvent.Connecting)
            var loggedIn = false
            val reason = try {
                session { loggedIn = true }
                "Connection closed by server"
            } catch (e: IOException) {
                e.message ?: e.javaClass.simpleName
            }
            emit(RbnEvent.Disconnected(reason))
            if (loggedIn) backoff = initialBackoffMillis
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(60_000)
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<RbnEvent>.session(onLogin: () -> Unit) {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 10_000)
            socket.keepAlive = true
            // Short read timeout so that cancellation is noticed quickly.
            socket.soTimeout = 500
            val input = socket.getInputStream().buffered()
            val line = ByteArrayOutputStream()
            var loggedIn = false
            var lastData = System.nanoTime()
            var skip = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val byte = try {
                    input.read()
                } catch (e: SocketTimeoutException) {
                    if ((System.nanoTime() - lastData) / 1_000_000 > idleTimeoutMillis) {
                        throw IOException("No data received")
                    }
                    continue
                }
                if (byte == -1) return
                lastData = System.nanoTime()
                when {
                    skip > 0 -> skip--
                    byte == 0xFF -> skip = 2 // Telnet negotiation: IAC, command, option.
                    byte == '\n'.code -> {
                        val text = line.toString(Charsets.UTF_8.name()).trimEnd()
                        line.reset()
                        if (loggedIn && text.startsWith("DX de")) {
                            val spot = SpotParser.parse(text)
                            emit(if (spot != null) RbnEvent.Received(spot) else RbnEvent.Unrecognized(text))
                        }
                    }
                    else -> {
                        if (line.size() < 4096) line.write(byte)
                        // The login prompt is not terminated by a newline.
                        if (!loggedIn && byte == ':'.code &&
                            line.toString(Charsets.UTF_8.name()).endsWith("call:", ignoreCase = true)
                        ) {
                            socket.getOutputStream().apply {
                                write("$callsign\r\n".toByteArray())
                                flush()
                            }
                            line.reset()
                            loggedIn = true
                            onLogin()
                            emit(RbnEvent.Connected)
                        }
                    }
                }
            }
        }
    }
}

object Callsigns {
    private val VALID = Regex("""(?=.*[A-Z])(?=.*\d)[A-Z0-9]{3,}(/[A-Z0-9]+)*""")
    fun isValid(call: String): Boolean = VALID.matches(call.trim().uppercase())
}

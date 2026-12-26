package io.github.horstbuchholz.scanapp.core

import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** A failure with a message meant for the person using the app. */
open class ScanException(message: String, cause: Throwable? = null) : Exception(message, cause)

class NetTimeout(message: String) : ScanException(message)

private val selector by lazy { SelectorManager(Dispatchers.IO) }

/** Run [block] and turn a timeout or a network error into a [ScanException] that names [what]. */
internal suspend fun <T> limited(ms: Long, what: String, block: suspend () -> T): T =
    try {
        withTimeout(ms) { block() }
    } catch (e: TimeoutCancellationException) {
        throw NetTimeout("$what: keine Antwort nach ${ms / 1000} s")
    } catch (e: CancellationException) {
        throw e
    } catch (e: ScanException) {
        throw e
    } catch (e: Exception) {
        throw ScanException("$what: Verbindung fehlgeschlagen (${e.message ?: e::class.simpleName})", e)
    }

/** One TCP connection with buffered line and block reads. */
internal class TcpConnection private constructor(private val socket: Socket, private val name: String) {
    private val input: ByteReadChannel = socket.openReadChannel()
    private val output: ByteWriteChannel = socket.openWriteChannel()
    private val buf = ByteArray(16 * 1024)
    private var pos = 0
    private var end = 0

    private suspend fun fill(ms: Long): Boolean {
        val n = limited(ms, name) { input.readAvailable(buf, 0, buf.size) }
        pos = 0
        end = maxOf(n, 0)
        return n > 0
    }

    /** Next line without its line end, or null at the end of the stream. */
    suspend fun readLine(ms: Long): String? {
        var line = ByteArray(0)
        while (true) {
            if (pos == end && !fill(ms)) return if (line.isEmpty()) null else line.decodeToString()
            var i = pos
            while (i < end && buf[i] != '\n'.code.toByte()) i++
            line += buf.copyOfRange(pos, i)
            if (i < end) {
                pos = i + 1
                if (line.isNotEmpty() && line.last() == '\r'.code.toByte()) line = line.copyOf(line.size - 1)
                return line.decodeToString()
            }
            pos = end
            if (line.size > 64 * 1024) throw ScanException("$name: unerwartete Antwort")
        }
    }

    /** Up to [max] bytes into [target], 0 at the end of the stream. */
    suspend fun read(target: ByteArray, offset: Int, max: Int, ms: Long): Int {
        if (pos == end && !fill(ms)) return 0
        val n = minOf(max, end - pos)
        buf.copyInto(target, offset, pos, pos + n)
        pos += n
        return n
    }

    suspend fun write(data: ByteArray, ms: Long, offset: Int = 0, length: Int = data.size - offset) =
        limited(ms, name) {
            output.writeFully(data, offset, offset + length)
            output.flush()
        }

    /** Send everything that is still buffered, then close. */
    suspend fun finish(ms: Long) {
        try {
            limited(ms, name) { output.flushAndClose() }
        } finally {
            close()
        }
    }

    fun close() {
        socket.close()
    }

    companion object {
        suspend fun open(host: String, port: Int, ms: Long, name: String): TcpConnection {
            // The name lookup blocks, which Android forbids on the main thread.
            val socket = limited(ms, "$name ($host)") {
                withContext(Dispatchers.IO) { aSocket(selector).tcp().connect(host, port) }
            }
            return TcpConnection(socket, name)
        }
    }
}

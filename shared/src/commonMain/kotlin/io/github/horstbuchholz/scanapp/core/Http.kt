package io.github.horstbuchholz.scanapp.core

internal class HttpReply(val status: Int, val body: ByteArray)

/** Minimal HTTP/1.1 client that keeps one connection open, like the vendor software does. */
internal class Http(private val host: String, private val port: Int, private val name: String = "Scanner") {
    private var connection: TcpConnection? = null

    fun close() {
        connection?.close()
        connection = null
    }

    suspend fun request(
        method: String,
        path: String,
        body: String? = null,
        timeoutMs: Long = 30_000,
        connectTimeoutMs: Long = 10_000,
        maxBytes: Int = 64 * 1024 * 1024,
    ): HttpReply {
        // Whatever goes wrong, the rest of the reply would corrupt the next one: drop the connection.
        var complete = false
        try {
            val c = connection ?: TcpConnection.open(host, port, connectTimeoutMs, name).also { connection = it }
            val payload = body?.encodeToByteArray()
            val hostHeader = if (port == 80) host else "$host:$port"
            var head = "$method $path HTTP/1.1\r\nHost: $hostHeader\r\nAccept: */*\r\nConnection: keep-alive\r\n"
            if (payload != null) head += "Content-Type: application/json\r\nContent-Length: ${payload.size}\r\n"
            c.write((head + "\r\n").encodeToByteArray() + (payload ?: ByteArray(0)), timeoutMs)

            val statusLine = c.readLine(timeoutMs) ?: throw ScanException("$name hat die Verbindung geschlossen")
            val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw ScanException("$name: unerwartete Antwort")
            var length: Int? = null
            var chunked = false
            var keep = true
            while (true) {
                val line = c.readLine(timeoutMs) ?: break
                if (line.isEmpty()) break
                val key = line.substringBefore(':').trim().lowercase()
                val value = line.substringAfter(':', "").trim().lowercase()
                when (key) {
                    "content-length" -> length = value.toIntOrNull()
                    "transfer-encoding" -> chunked = "chunked" in value
                    "connection" -> keep = value != "close"
                }
            }
            if ((length ?: 0) !in 0..maxBytes) throw ScanException("$name: Antwort zu groß")

            val data = when {
                chunked -> readChunked(c, maxBytes)
                length != null -> readExactly(c, length)
                else -> readToEnd(c, maxBytes).also { keep = false }
            }
            complete = keep
            return HttpReply(status, data)
        } finally {
            if (!complete) close()
        }
    }

    /**
     * Silence is not the only way a transfer can hang: a connection that still delivers a little
     * every few seconds would keep a scan waiting for minutes. So every block has a time limit too.
     */
    private suspend fun readExactly(c: TcpConnection, length: Int): ByteArray {
        val out = ByteArray(length)
        var got = 0
        while (got < length) {
            val blockEnd = minOf(length, got + BLOCK)
            got = limited(STALL_MS, "Übertragung vom $name") {
                var at = got
                while (at < blockEnd) {
                    val n = c.read(out, at, blockEnd - at, STALL_MS)
                    if (n == 0) throw ScanException("$name hat die Übertragung abgebrochen")
                    at += n
                }
                at
            }
        }
        return out
    }

    private suspend fun readChunked(c: TcpConnection, maxBytes: Int): ByteArray {
        val parts = mutableListOf<ByteArray>()
        var total = 0
        while (true) {
            val line = c.readLine(STALL_MS) ?: throw ScanException("$name hat die Übertragung abgebrochen")
            val size = line.substringBefore(';').trim().toIntOrNull(16)
                ?: throw ScanException("$name: unerwartete Antwort")
            if (size == 0) {
                while (!c.readLine(STALL_MS).isNullOrEmpty()) Unit // trailers
                break
            }
            if (size < 0 || size > maxBytes - total) throw ScanException("$name: Antwort zu groß")
            parts += readExactly(c, size)
            total += size
            c.readLine(STALL_MS)
        }
        return join(parts, total)
    }

    private suspend fun readToEnd(c: TcpConnection, maxBytes: Int): ByteArray {
        val parts = mutableListOf<ByteArray>()
        var total = 0
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = c.read(buf, 0, buf.size, STALL_MS)
            if (n == 0) break
            total += n
            if (total > maxBytes) throw ScanException("$name: Antwort zu groß")
            parts += buf.copyOf(n)
        }
        return join(parts, total)
    }

    private fun join(parts: List<ByteArray>, total: Int): ByteArray {
        val out = ByteArray(total)
        var at = 0
        for (p in parts) {
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }

    private companion object {
        const val BLOCK = 64 * 1024
        const val STALL_MS = 20_000L
    }
}

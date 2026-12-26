package io.github.horstbuchholz.scanapp.core

import kotlinx.coroutines.delay
import kotlinx.io.Source

class FtpRefused(message: String, val code: Int) : ScanException(message)

/** Just enough FTP for uploads: passive mode, binary. */
internal class Ftp(private val host: String, private val port: Int = 21, private val timeoutMs: Long = 30_000) {
    private var control: TcpConnection? = null

    private suspend fun reply(): Pair<Int, String> {
        val c = control ?: throw ScanException("FTP: nicht verbunden")
        while (true) {
            val line = c.readLine(timeoutMs) ?: throw ScanException("FTP-Server hat die Verbindung geschlossen")
            val code = line.take(3).toIntOrNull()
            if (code != null && code >= 100 && line.getOrElse(3) { ' ' } == ' ') return code to line.drop(4).trim()
        }
    }

    private suspend fun command(line: String): Pair<Int, String> {
        if (line.any { it == '\r' || it == '\n' }) throw ScanException("FTP: Zeilenumbruch in Name oder Passwort")
        val c = control ?: throw ScanException("FTP: nicht verbunden")
        c.write("$line\r\n".encodeToByteArray(), timeoutMs)
        return reply()
    }

    private suspend fun expect(line: String, vararg classes: Int): String {
        val (code, text) = command(line)
        if (code / 100 !in classes) throw FtpRefused("FTP-Server lehnt ${line.substringBefore(' ')} ab: $code $text", code)
        return text
    }

    suspend fun connect(user: String, password: String) {
        control = TcpConnection.open(host, port, 10_000, "FTP-Server")
        val (greeting, text) = reply()
        if (greeting / 100 != 2) throw FtpRefused("FTP-Server: $greeting $text", greeting)
        var code = command("USER $user").first
        if (code / 100 == 3) code = command("PASS $password").first
        if (code / 100 != 2) throw FtpRefused("FTP-Anmeldung abgelehnt. Bitte Benutzer und Passwort prüfen.", code)
        expect("TYPE I", 2)
    }

    /** Change into [path] and create what is missing on the way. */
    suspend fun enter(path: String) {
        if (path.startsWith("/")) expect("CWD /", 2)
        for (part in path.split('/').filter { it.isNotEmpty() }) {
            if (command("CWD $part").first / 100 != 2) {
                expect("MKD $part", 2)
                expect("CWD $part", 2)
            }
        }
    }

    private suspend fun openData(): TcpConnection {
        val (code, text) = command("PASV")
        val dataPort = if (code / 100 == 2) {
            val nums = text.substringAfter('(', "").substringBefore(')').split(',').mapNotNull { it.trim().toIntOrNull() }
            if (nums.size == 6) nums[4] * 256 + nums[5] else null
        } else {
            // PASV knows only IPv4. "fritz.box" may just as well lead to an IPv6 address.
            expect("EPSV", 2).substringAfter("|||", "").substringBefore('|').toIntOrNull()
        } ?: throw ScanException("FTP-Server: unerwartete Antwort auf PASV")
        // The control host, not the address in the reply: that one is often wrong behind NAT.
        return TcpConnection.open(host, dataPort, timeoutMs, "FTP-Server")
    }

    /** Upload [size] bytes as "[name].part", check the size on the server, then rename to [name]. */
    suspend fun upload(source: Source, size: Long, name: String, onSent: (Long) -> Unit) {
        val part = "$name.part"
        val data = openData()
        try {
            expect("STOR $part", 1)
            val buf = ByteArray(32 * 1024)
            var sent = 0L
            while (true) {
                val n = source.readAtMostTo(buf, 0, buf.size)
                if (n <= 0) break
                data.write(buf, STALL_MS, 0, n)
                sent += n
                onSent(sent)
            }
            data.finish(STALL_MS)
        } finally {
            data.close()
        }
        val (code, text) = reply()
        if (code / 100 != 2) throw FtpRefused("Upload abgelehnt: $code $text", code)
        checkSize(part, size)
        expect("RNFR $part", 3)
        expect("RNTO $name", 2)
    }

    private suspend fun checkSize(name: String, expected: Long) {
        var found = -1L
        repeat(8) {
            val (code, text) = command("SIZE $name")
            if (code != 213) return // the server cannot tell
            found = text.split(' ').last().toLongOrNull() ?: return
            if (found == expected) return
            delay(500) // the file may still be being written
        }
        throw ScanException("Upload unvollständig: $found von $expected Bytes angekommen")
    }

    suspend fun quit() {
        try {
            command("QUIT")
        } catch (e: ScanException) {
            // The connection is closed anyway.
        } finally {
            close()
        }
    }

    fun close() {
        control?.close()
        control = null
    }

    private companion object {
        const val STALL_MS = 20_000L
    }
}

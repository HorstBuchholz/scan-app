package io.github.horstbuchholz.scanapp

import io.github.horstbuchholz.scanapp.core.KeyValueStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlin.concurrent.thread

class MemoryStore : KeyValueStore {
    private val map = ConcurrentHashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun put(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }
}

private val loopback: InetAddress = InetAddress.getByName("127.0.0.1")

private fun InputStream.line(): String? {
    val out = ByteArrayOutputStream()
    while (true) {
        val b = read()
        if (b < 0) return if (out.size() == 0) null else out.toString(Charsets.UTF_8)
        if (b == '\n'.code) return out.toString(Charsets.UTF_8).trimEnd('\r')
        out.write(b)
    }
}

/** A grey page with a dark lead-in on top, like the images of the real scanner. */
fun testJpeg(sheet: Int, back: Boolean, w: Int = 620, h: Int = 928): ByteArray {
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    img.createGraphics().apply {
        color = Color(210, 210, 210); fillRect(0, 0, w, h)
        color = Color(245, 245, 245); fillRect(0, 49, w, h)
        color = Color(60, 60, 60); fillRect(60, 120, 60 * sheet, if (back) 20 else 60)
        dispose()
    }
    return ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
}

/** Speaks the fi-8170 protocol as far as docs/PROTOCOL.md describes it. */
class FakeScanner(
    private val sheets: Int,
    @Volatile var busyAnswers: Int = 0,
    /** Break the connection while this image (1, 2, ...) is transferred. */
    private val cutAtImage: Int = 0,
    /** Answer the block of this sheet with an unknown error, like a jam. */
    private val jamAtSheet: Int = 0,
    private val imageDelayMs: Long = 0,
) : AutoCloseable {
    private val server = ServerSocket(0, 50, loopback)
    val port: Int = server.localPort
    val methods = CopyOnWriteArrayList<String>()
    val bodies = CopyOnWriteArrayList<String>()
    val images = ConcurrentHashMap<Int, ByteArray>()
    @Volatile var openSession: String? = null

    init {
        for (s in 1..sheets) {
            images[2 * s - 1] = testJpeg(s, false)
            images[2 * s] = testJpeg(s, true)
        }
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (e: Exception) { break }
                thread(isDaemon = true) { s.use { runCatching { serve(it) } } }
            }
        }
    }

    private fun serve(s: Socket) {
        val input = s.getInputStream().buffered()
        val out = s.getOutputStream()
        while (true) {
            val request = input.line() ?: return
            var length = 0
            while (true) {
                val h = input.line() ?: return
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", true)) length = h.substringAfter(':').trim().toInt()
            }
            val body = String(input.readNBytes(length))
            val path = request.split(' ')[1]
            if (path.startsWith("/image/")) {
                val n = path.filter { it.isDigit() }.toInt()
                val data = images.getValue(n)
                Thread.sleep(imageDelayMs)
                out.write("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${data.size}\r\n\r\n".toByteArray())
                if (n == cutAtImage) {
                    out.write(data, 0, data.size / 2)
                    return
                }
                out.write(data)
            } else {
                val answer = if (path == "/api/privet/info") {
                    """{"manufacturer":"RICOH","model":"fi-8170","firmwareVersion":"0T00","inUse":"false"}"""
                } else command(body)
                // Chunked in two pieces, the client has to cope with both forms.
                val (a, b) = answer.chunked(answer.length / 2 + 1)
                out.write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n".toByteArray())
                for (p in listOf(a, b)) out.write("${p.length.toString(16)}\r\n$p\r\n".toByteArray())
                out.write("0\r\n\r\n".toByteArray())
            }
            out.flush()
        }
    }

    private fun command(body: String): String {
        bodies += body
        val json = Json.parseToJsonElement(body).jsonObject
        val params = json.getValue("parameters").jsonObject
        val method = json.getValue("method").jsonPrimitive.content
        methods += method
        fun ok(results: String = "{}") = """{"status":"success","results":$results}"""
        if (method != "createSession" && params.getValue("sessionId").jsonPrimitive.content != openSession) return """{"status":"invalidSession"}"""
        return when (method) {
            "createSession" -> when {
                busyAnswers > 0 -> { busyAnswers--; """{"status":"busyPsip","method":"createSession"}""" }
                openSession != null -> """{"status":"busyPsip","method":"createSession"}"""
                else -> { openSession = "S-42"; ok("""{"session":{"sessionId":"S-42"}}""") }
            }
            "readImageBlock" -> {
                val block = params.getValue("imageBlockNum").jsonPrimitive.content.toInt()
                val sheet = (block + 1) / 2
                when {
                    sheet > sheets -> """{"status":"noImage","results":{"metadata":[{"status":{"detected":"038003"}}]}}"""
                    sheet == jamAtSheet -> """{"status":"noImage","results":{"metadata":[{"status":{"detected":"038001"}}]}}"""
                    else -> ok("""{"metadata":[${side(sheet, block, "front", false)},${side(sheet, block + 1, "back", sheet == sheets)}]}""")
                }
            }
            "closeSession" -> { openSession = null; ok() }
            else -> ok()
        }
    }

    private fun side(sheet: Int, n: Int, source: String, last: Boolean) =
        """{"address":{"source":"$source","uri":"/image/image_$n.jpeg","sheetNumber":0},"image":{"size":${images.getValue(n).size},""" +
            """"pixelWidth":"620","pixelHeight":"928","resolution":75},"status":{"endOfScan":"$last"}}"""

    override fun close() = server.close()
}

/** An FTP server with exactly the commands that the app uses. */
class FakeFtp(
    private val password: String = "geheim",
    /** The first uploads break off after some bytes. */
    @Volatile var cutUploads: Int = 0,
    private val pasvWorks: Boolean = true,
) : AutoCloseable {
    private val server = ServerSocket(0, 50, loopback)
    val port: Int = server.localPort
    val files = ConcurrentHashMap<String, ByteArray>()
    val folders: MutableSet<String> = ConcurrentHashMap.newKeySet()

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (e: Exception) { break }
                thread(isDaemon = true) { s.use { runCatching { serve(it) } } }
            }
        }
    }

    private fun serve(s: Socket) {
        val input = s.getInputStream().buffered()
        fun say(t: String) = s.getOutputStream().write("$t\r\n".toByteArray())
        var dir = ""
        var data: ServerSocket? = null
        var from = ""
        say("220-FakeFtp\r\n220 ready")
        while (true) {
            val line = input.line() ?: return
            val arg = line.substringAfter(' ', "")
            when (line.substringBefore(' ')) {
                "USER" -> say("331 password")
                "PASS" -> say(if (arg == password) "230 ok" else "530 Login incorrect")
                "TYPE", "NOOP" -> say("200 ok")
                "CWD" -> if (arg == "/") { dir = ""; say("250 ok") } else if ("$dir/$arg" in folders) { dir = "$dir/$arg"; say("250 ok") } else say("550 no such folder")
                "MKD" -> { folders += "$dir/$arg"; say("257 created") }
                "PASV" -> if (pasvWorks) {
                    data = ServerSocket(0, 1, loopback)
                    // A wrong address, as routers sometimes send it.
                    say("227 Entering Passive Mode (10,0,0,1,${data.localPort / 256},${data.localPort % 256})")
                } else say("425 no IPv4")
                "EPSV" -> { data = ServerSocket(0, 1, loopback); say("229 Extended Passive Mode (|||${data.localPort}|)") }
                "STOR" -> data!!.use { d ->
                    say("150 go")
                    d.accept().use { c ->
                        if (cutUploads > 0) {
                            cutUploads--
                            files["$dir/$arg"] = c.getInputStream().readNBytes(1000)
                            c.setSoLinger(true, 0)
                        } else files["$dir/$arg"] = c.getInputStream().readBytes()
                    }
                    say("226 done")
                }
                "SIZE" -> say(files["$dir/$arg"]?.let { "213 ${it.size}" } ?: "550 no file")
                "RNFR" -> { from = "$dir/$arg"; say(if (files.containsKey(from)) "350 to?" else "550 no file") }
                "RNTO" -> { files["$dir/$arg"] = files.remove(from)!!; say("250 ok") }
                "QUIT" -> { say("221 bye"); return }
                else -> say("502 unknown")
            }
        }
    }

    override fun close() = server.close()
}

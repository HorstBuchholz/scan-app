package io.github.horstbuchholz.scanapp.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Client for the Ricoh/Fujitsu fi-8170 network protocol, see docs/PROTOCOL.md.
//
// The protocol knowledge and the scan task body come from Omascan
// (https://github.com/mattwolfgang/omascan), Copyright (c) 2026 Matt Wolfgang,
// MIT License, see LICENSES/omascan-MIT.txt.

private const val SESSION_PATH = "/api/privet/session"
private const val INFO_PATH = "/api/privet/info"
private const val NO_PAPER = "038003" // seen on the real device with an empty feeder

/** The scanner answered, but not with status "success". */
class ScannerRefused(message: String, val status: String, val detected: List<String>) : ScanException(message) {
    val noPaper: Boolean get() = NO_PAPER in detected
}

data class ScannerInfo(val host: String, val manufacturer: String, val model: String, val firmware: String, val inUse: Boolean)

/** One side of one sheet, already downloaded. */
class ScannedPage(
    val sheet: Int,
    val back: Boolean,
    val width: Int,
    val height: Int,
    val resolution: Int,
    val jpeg: ByteArray,
)

/** How a batch ended. [clean] is false when the scanner stopped without saying that the feeder is empty. */
class ScanEnd(val clean: Boolean, val reason: String)

private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
private fun JsonElement?.text(): String = (this as? JsonPrimitive)?.content.orEmpty()

private fun attrs(vararg pairs: Pair<String, Any>): String =
    pairs.joinToString(",", "[", "]") { (k, v) -> """{"attribute":"$k","values":{"value":"$v"}}""" }

/** The sendTask body captured from the vendor software. The order of the keys is part of it. */
internal fun scanTask(dpi: Int, width: Int, height: Int, jpegQuality: Int): String {
    val pixel = attrs(
        "resolution" to dpi,
        "height" to height,
        "width" to width,
        "automaticSize" to "disable",
        "offsetWidth" to "0",
        "offsetHeight" to "0",
        "compression" to "jpeg",
        "dropoutColor" to "green",
        "jpgSubSampling" to "422",
        "endOfPageDetection" to "on",
        "overscan" to "on",
        "automaticDeskew" to "disable",
        "cropMargin" to "0.0",
        "tabCropping" to "on",
        "jpegQuality" to jpegQuality,
        "highSpeedMode" to "off",
        "paperWidth" to width,
        "paperLength" to height,
        "sRGBPattern" to "deviceSpecification",
        "moireRemoval" to "deviceSpecification",
    )
    val doubleFeed = attrs(
        "overlap" to "disable",
        "length" to "disable",
        "response" to "notify",
        "deviceSpecification" to "disable",
        "iOMFLength" to "0",
    )
    val protection = attrs(
        "paperProtection" to "deviceSpecification",
        "soundJam" to "deviceSpecification",
        "paperProtection3" to "deviceSpecification",
    )
    return """{"actions":{"streams":{"sources":{""" +
        """"docAnnotations":{"verticalLine":{"attributes":${attrs("verticalLine" to "disable")}}},"feedControls":{""" +
        """"background":{"attributes":${attrs("bgColor" to "forceWhite")}},""" +
        """"doubleFeed":{"attributes":$doubleFeed},""" +
        """"ejection":{"attributes":${attrs("synchronousEjection" to "disable", "synchronousNextFeed" to "disable")}},""" +
        """"noSeparation":{"attributes":${attrs("noSeparationControl" to "deviceSpecification")}},""" +
        """"numberOfSheets":{"attributes":${attrs("sheetCounts" to "0")}},""" +
        """"paperProtection":{"attributes":$protection},""" +
        """"prePick":{"attributes":${attrs("prePickControl" to "enable")}}},"pixelFormats":{"attributes":$pixel""" +
        ""","pixelFormat":"rgb24"},"readControls":{""" +
        """"imageCacheMode":{"attributes":${attrs("imageCacheMode" to "scannerMemory")}},""" +
        """"imageTransferMethod":{"attributes":${attrs("imageTransferMethod" to "alternate")}}},"source":"feeder"}}}}"""
}

/** Where the id of the open scanner session is kept, so that an aborted app run can close it later. */
interface SessionMemory {
    var sessionId: String?
}

class Scanner(
    host: String,
    port: Int = 80,
    private val memory: SessionMemory,
    private val readTimeoutMs: Long = 30_000,
    private val startTimeoutMs: Long = 75_000,
    private val busyWaitMs: Long = 90_000,
    private val busyPollMs: Long = 5_000,
    private val log: (String) -> Unit = {},
) {
    private val http = Http(host, port)
    private var sessionId: String? = null
    private var counter = 0

    private suspend fun post(method: String, params: String, commandTimeout: String? = null, timeoutMs: Long = readTimeoutMs): JsonObject {
        counter++
        val id = counter.toString().padStart(3, '0')
        val tail = if (commandTimeout == null) "" else ""","commandTimeOut":"$commandTimeout""""
        val reply = http.request("POST", SESSION_PATH, """{"commandId":"Client$id","method":"$method","parameters":$params$tail}""", timeoutMs)
        if (reply.status != 200) throw ScanException("Scanner: HTTP ${reply.status} bei $method")
        val data = parse(reply.body) ?: throw ScanException("Scanner: unlesbare Antwort auf $method")
        val status = data["status"].text()
        val results = data["results"].obj() ?: JsonObject(emptyMap())
        if (status != "success") {
            val detected = (results["metadata"] as? JsonArray).orEmpty()
                .map { it.obj()?.get("status").obj()?.get("detected").text() }
                .filter { it.isNotEmpty() }.distinct()
            val codes = if (detected.isEmpty()) "" else ", Code ${detected.joinToString()}"
            throw ScannerRefused("Scanner meldet „$status“ bei $method$codes", status, detected)
        }
        return results
    }

    private fun quoted(text: String) = JsonPrimitive(text).toString()
    private fun sid() = quoted(sessionId ?: throw ScanException("Keine offene Scanner-Sitzung"))

    private suspend fun createSession() {
        val sendTo = (0..50).joinToString(",") { """{"id":"$it","locale":"0x0409","name":"${if (it == 0) "One Push Scan" else ""}"}""" }
        val result = post("createSession", """{"connect":"PSIP","sendTo":[$sendTo],"sessionTimeOut":"1","userId":"PFULimited"}""", "5")
        val id = result["session"].obj()?.get("sessionId").text()
        if (id.isEmpty()) throw ScanException("Scanner: Antwort ohne Sitzungsnummer")
        sessionId = id
        memory.sessionId = id
    }

    private suspend fun stopCapturing() =
        post("stopCapturing", """{"pauseScanning":"false","sessionId":${sid()}}""", "5", CLEANUP_MS)

    private suspend fun closeSession() = post("closeSession", """{"sessionId":${sid()}}""", "5", CLEANUP_MS)

    /** Close a session that an earlier run left open (app killed in the middle of a scan). */
    private suspend fun closeStale() {
        val old = memory.sessionId ?: return
        sessionId = old
        log("Schließe die Scanner-Sitzung eines früheren Auftrags")
        finish()
    }

    private suspend fun openSession(onBusy: () -> Unit) {
        var waited = 0L
        while (true) {
            try {
                return createSession()
            } catch (e: ScannerRefused) {
                // After an aborted job the scanner keeps the old session for a while ("busyPsip")
                // and then frees it by itself.
                if ("busy" !in e.status.lowercase()) throw e
                if (waited >= busyWaitMs) throw ScanException("Der Scanner ist noch durch einen anderen Auftrag oder ein USB-Kabel belegt", e)
                if (waited == 0L) log("Scanner ist noch belegt, warte bis zu ${busyWaitMs / 1000} s")
                onBusy()
                http.close()
                delay(busyPollMs)
                waited += busyPollMs
            }
        }
    }

    /**
     * Run one feeder batch and hand over every wanted side in order (front, back, front, ...).
     * [wanted] decides by side and size in bytes whether a side is downloaded at all.
     * Always call [finish] afterwards, also after an error or a cancellation.
     */
    suspend fun scan(
        dpi: Int,
        width: Int,
        height: Int,
        jpegQuality: Int,
        wanted: (back: Boolean, size: Int) -> Boolean,
        onBusy: () -> Unit = {},
        onStarted: () -> Unit = {},
        onPage: suspend (ScannedPage) -> Unit,
    ): ScanEnd {
        http.close() // every job starts on a fresh connection
        closeStale()
        openSession(onBusy)
        post("sendTask", """{"sessionId":${sid()},"task":${scanTask(dpi, width, height, jpegQuality)}}""", "5")
        try {
            post("startCapturing", """{"ignore_mf_detection":"false","restartCapturing":"false","sessionId":${sid()}}""", "70", startTimeoutMs)
        } catch (e: NetTimeout) {
            // The scanner answers only once the first sheet is drawn in.
            throw ScanException("Der Scanner hat kein Blatt eingezogen. Liegt Papier im Einzug?", e)
        }
        onStarted()

        var block = 1
        while (true) {
            val result = try {
                post("readImageBlock", """{"duplexMetadata":"enable","imageBlockNum":$block,"sessionId":${sid()},"withMetadata":"enable"}""")
            } catch (e: ScanException) {
                // An empty feeder ends up here, but a paper jam or a double feed as well.
                val empty = e is ScannerRefused && e.noPaper
                return ScanEnd(empty, if (empty) "kein Papier mehr im Einzug" else e.message.orEmpty())
            }
            val metadata = result["metadata"] as? JsonArray
            if (metadata.isNullOrEmpty()) return ScanEnd(true, "keine weiteren Seiten")

            // The device's own sheet number is always 0; one block pair is one sheet.
            val sheet = (block - 1) / 2 + 1
            var last = false
            for (entry in metadata) {
                val address = entry.obj()?.get("address").obj()
                val image = entry.obj()?.get("image").obj()
                val back = address?.get("source").text().lowercase() == "back"
                val size = image?.get("size").text().toIntOrNull() ?: 0
                val uri = address?.get("uri").text()
                if (!uri.startsWith("/")) throw ScanException("Scanner: Seite ohne Bildadresse")
                if (wanted(back, size)) {
                    val reply = http.request("GET", uri, timeoutMs = readTimeoutMs)
                    if (reply.status != 200) throw ScanException("Scanner: HTTP ${reply.status} beim Laden von Blatt $sheet")
                    onPage(
                        ScannedPage(
                            sheet, back,
                            image?.get("pixelWidth").text().toIntOrNull() ?: 0,
                            image?.get("pixelHeight").text().toIntOrNull() ?: 0,
                            image?.get("resolution").text().toIntOrNull() ?: 0,
                            reply.body,
                        ),
                    )
                } else {
                    // Fetched and thrown away, as the ESP32 version does: it is not known whether
                    // the scanner accepts releasing a side that was never downloaded.
                    http.request("GET", uri, timeoutMs = readTimeoutMs)
                    log("Blatt $sheet ${if (back) "Rückseite" else "Vorderseite"}: weggelassen (${size / 1024} kB)")
                }
                if (entry.obj()?.get("status").obj()?.get("endOfScan").text().lowercase() == "true") last = true
            }
            post("releaseImageBlocks", """{"imageBlockNum":$block,"lastImageBlockNum":${block + 1},"sessionId":${sid()}}""", "60", 60_000)
            if (last) return ScanEnd(true, "Stapel vollständig")
            block += 2
        }
    }

    /** Stop capturing and close the session. Safe to call more than once. */
    suspend fun finish() {
        if (sessionId == null) return
        for (step in listOf(::stopCapturing, ::closeSession)) {
            try {
                step()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                http.close() // the next step reconnects
            }
        }
        sessionId = null
        memory.sessionId = null
        http.close()
    }

    companion object {
        private const val CLEANUP_MS = 10_000L
        private val json = Json { isLenient = true }

        private fun parse(body: ByteArray): JsonObject? = try {
            json.parseToJsonElement(body.decodeToString()) as? JsonObject
        } catch (e: IllegalArgumentException) {
            null
        }

        /** Ask one address who it is. Read-only. */
        suspend fun info(host: String, port: Int = 80, connectTimeoutMs: Long = 5_000, timeoutMs: Long = 5_000): ScannerInfo {
            val http = Http(host, port)
            val reply = try {
                http.request("GET", INFO_PATH, timeoutMs = timeoutMs, connectTimeoutMs = connectTimeoutMs, maxBytes = 1024 * 1024)
            } finally {
                http.close()
            }
            val data = if (reply.status == 200) parse(reply.body) else null
            val model = data?.get("model").text()
            if (data == null || model.isEmpty()) {
                throw ScanException("Unter $host antwortet ein anderes Gerät, nicht der Scanner (HTTP ${reply.status})")
            }
            return ScannerInfo(host, data["manufacturer"].text(), model, data["firmwareVersion"].text(), data["inUse"].text() == "true")
        }

        /**
         * The scanner does not announce itself, so every address next to [neighbour]
         * (an IPv4 address in the home network) is asked once.
         */
        suspend fun find(neighbour: String, port: Int = 80): List<ScannerInfo> = coroutineScope {
            val prefix = neighbour.substringBeforeLast('.')
            val gate = Semaphore(48)
            (1..254).map { i ->
                async {
                    gate.withPermit {
                        try {
                            info("$prefix.$i", port, connectTimeoutMs = 1_000, timeoutMs = 3_000)
                        } catch (e: ScanException) {
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }
}

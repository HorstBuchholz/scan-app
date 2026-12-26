package io.github.horstbuchholz.scanapp.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.io.files.Path
import kotlin.time.Clock
import kotlin.time.TimeSource

enum class Phase { CONNECTING, BUSY, SCANNING, BUILDING, UPLOADING }

sealed interface JobState {
    data object Idle : JobState

    data class Running(
        val phase: Phase,
        val sheets: Int = 0,
        val pages: Int = 0,
        val bytes: Long = 0,
        /** Upload progress 0..1, null while it is unknown. */
        val progress: Float? = null,
        val stopping: Boolean = false,
    ) : JobState

    enum class Outcome { OK, WARNING, ERROR }

    data class Finished(val outcome: Outcome, val title: String, val detail: String) : JobState
}

/** Runs scans and uploads. Lives as long as the app process, independent of any screen. */
class ScanEngine(
    private val scope: CoroutineScope,
    dataDir: String,
    private val store: KeyValueStore,
    private val retryDelayMs: Long = 3_000,
    private val scannerReadTimeoutMs: Long = 30_000,
    private val busyPollMs: Long = 5_000,
) {
    private val outbox = Outbox(Path(dataDir))
    private val memory = object : SessionMemory {
        override var sessionId: String?
            get() = store.get("scanner_session")
            set(value) = store.put("scanner_session", value)
    }

    private val _state = MutableStateFlow<JobState>(JobState.Idle)
    val state: StateFlow<JobState> = _state.asStateFlow()
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()
    private val _pending = MutableStateFlow(outbox.items().size)

    /** Number of finished scans that still wait on the phone. */
    val pending: StateFlow<Int> = _pending.asStateFlow()

    private var job: Job? = null
    private var scanPart: Job? = null

    private fun note(text: String) {
        val t = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).time
        fun two(n: Int) = n.toString().padStart(2, '0')
        _log.update { (it + "${two(t.hour)}:${two(t.minute)}:${two(t.second)}  $text").takeLast(300) }
    }

    private fun running(change: (JobState.Running) -> JobState.Running) =
        _state.update { if (it is JobState.Running) change(it) else it }

    fun start(settings: AppSettings, password: String) {
        if (job?.isActive == true) return
        _state.value = JobState.Running(Phase.CONNECTING)
        job = scope.launch { guarded { scanAndUpload(settings, settings.selectedPreset, password) } }
    }

    fun uploadPending(settings: AppSettings, password: String) {
        if (job?.isActive == true) return
        _state.value = JobState.Running(Phase.UPLOADING)
        job = scope.launch {
            guarded {
                val error = uploadAll(settings, password)
                if (error == null) JobState.Finished(JobState.Outcome.OK, "Übertragen", "Alle wartenden Scans liegen auf dem Server.")
                else JobState.Finished(JobState.Outcome.ERROR, "Upload fehlgeschlagen", "$error Die Scans bleiben auf dem Handy gespeichert.")
            }
        }
    }

    /** End the batch now. Pages that have already arrived are kept and uploaded. */
    fun stop() {
        running { it.copy(stopping = true) }
        scanPart?.cancel()
    }

    fun dismiss() {
        if (job?.isActive != true) _state.value = JobState.Idle
    }

    private suspend fun guarded(block: suspend () -> JobState.Finished) {
        _state.value = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            note("FEHLER: ${e.message ?: e::class.simpleName}")
            JobState.Finished(JobState.Outcome.ERROR, "Fehler", e.message ?: "Unbekannter Fehler (${e::class.simpleName})")
        }
    }

    private class StoredPage(val file: Path, val page: ScannedPage)

    private suspend fun scanAndUpload(settings: AppSettings, preset: ScanPreset, password: String): JobState.Finished {
        val base = safeName(preset.filePrefix) + timestamp()
        note("Auftrag $base mit „${preset.name}“")
        outbox.clearWork()
        val stored = mutableListOf<StoredPage>()
        val scanner = Scanner(
            settings.scannerHost.trim(), settings.scannerPort, memory,
            readTimeoutMs = scannerReadTimeoutMs, busyPollMs = busyPollMs, log = ::note,
        )
        // The image starts before the paper does, so scan that much longer; the PDF hides it.
        // A little extra on top because the scanner rounds down.
        val lead = preset.scanLead
        val height = preset.height + if (lead > 0) lead + 48 else 0
        val clock = TimeSource.Monotonic.markNow()
        var end: ScanEnd? = null
        var error: Exception? = null
        var stopped = false

        supervisorScope {
            val part = async {
                scanner.scan(
                    preset.dpi, preset.width, height, preset.jpegQuality,
                    wanted = { back, size -> !back || (preset.keepBack && (size == 0 || size >= preset.blankBackBelowKb * 1024)) },
                    onBusy = { running { it.copy(phase = Phase.BUSY) } },
                    onStarted = { running { it.copy(phase = Phase.SCANNING) } },
                ) { page ->
                    val side = if (page.back) "back" else "front"
                    val name = "${page.sheet.toString().padStart(3, '0')}_$side.jpg"
                    val file = outbox.writePage(name, page.jpeg)
                    val light = ScannedPage(page.sheet, page.back, page.width, page.height, page.resolution, ByteArray(0))
                    stored += StoredPage(file, light)
                    note("Blatt ${page.sheet} ${if (page.back) "Rückseite" else "Vorderseite"}: ${page.jpeg.size / 1024} kB")
                    running { it.copy(sheets = page.sheet, pages = stored.size, bytes = it.bytes + page.jpeg.size) }
                }
            }
            scanPart = part
            try {
                end = part.await()
            } catch (e: CancellationException) {
                // Either the stop button (only this part is cancelled) or the end of the app.
                if (!part.isCancelled || scope.coroutineContext[Job]?.isCancelled == true) throw e
                stopped = true
            } catch (e: Exception) {
                error = e
            } finally {
                scanPart = null
                withContext(NonCancellable) { scanner.finish() }
            }
        }

        error?.let { note("FEHLER beim Scannen: ${it.message}") }
        note("${stored.size} Seite(n) in ${clock.elapsedNow().inWholeSeconds} s, Ende: ${if (stopped) "angehalten" else end?.reason ?: "Fehler"}")
        if (stored.isEmpty()) {
            return when {
                stopped -> JobState.Finished(JobState.Outcome.WARNING, "Angehalten", "Es wurde nichts gespeichert.")
                error != null -> JobState.Finished(JobState.Outcome.ERROR, "Scan fehlgeschlagen", error.message.orEmpty())
                end?.clean == true -> JobState.Finished(JobState.Outcome.WARNING, "Kein Papier", "Bitte Papier in den Einzug legen und noch einmal starten.")
                else -> JobState.Finished(JobState.Outcome.ERROR, "Scan fehlgeschlagen", end?.reason.orEmpty())
            }
        }

        running { it.copy(phase = Phase.BUILDING) }
        val broken = error != null || end?.clean == false
        val name = if (broken) "${base}_INCOMPLETE" else base
        val files = if (preset.output == Output.PDF) {
            listOf<Pair<String, (kotlinx.io.Sink) -> Unit>>("$name.pdf" to { sink -> writePdf(sink, stored, preset) })
        } else {
            stored.map { s ->
                "${name}_${s.file.name}" to { sink: kotlinx.io.Sink -> sink.write(outbox.read(s.file)) }
            }
        }
        outbox.add(name, preset.folder, files)
        outbox.clearWork()
        _pending.value = outbox.items().size

        running { it.copy(phase = Phase.UPLOADING, stopping = false) }
        val uploadError = uploadAll(settings, password)
        val what = "${stored.size} ${if (stored.size == 1) "Seite" else "Seiten"}"
        return when {
            uploadError != null -> JobState.Finished(
                JobState.Outcome.ERROR, "Upload fehlgeschlagen",
                "$uploadError Der Scan ($what) ist auf dem Handy gespeichert und kann erneut gesendet werden.",
            )
            broken -> JobState.Finished(
                JobState.Outcome.WARNING, "Stapel unvollständig",
                "$what gespeichert als $name. Grund: ${error?.message ?: end?.reason}. Bitte prüfe, ob Blätter fehlen.",
            )
            else -> JobState.Finished(JobState.Outcome.OK, "$what gespeichert", if (files.size == 1) files.first().first else preset.folder)
        }
    }

    private fun writePdf(sink: kotlinx.io.Sink, stored: List<StoredPage>, preset: ScanPreset) {
        val pdf = PdfWriter(sink)
        val lead = preset.scanLead
        val style = PageStyle(
            size = if (lead > 0) preset.width * POINTS_PER_UNIT to preset.height * POINTS_PER_UNIT else null,
            skipTop = lead * POINTS_PER_UNIT,
            levels = preset.levels,
            toneMethod = preset.toneMethod,
            edgeFill = preset.edgeFillMm * 72 / 25.4,
        )
        for (s in stored) {
            val jpeg = outbox.read(s.file)
            val info = jpegInfo(jpeg) ?: JpegInfo(s.page.width, s.page.height, 3)
            if (info.width <= 0 || info.height <= 0) throw ScanException("Blatt ${s.page.sheet}: unbekannte Bildgröße")
            pdf.addPage(
                jpeg, info.width, info.height, info.components,
                s.page.resolution.takeIf { it > 0 } ?: preset.dpi,
                if (s.page.back) preset.rotateBack else preset.rotateFront, style,
            )
        }
        pdf.finish()
    }

    /** Send everything in the outbox. Returns the last error as text, or null when all is done. */
    private suspend fun uploadAll(settings: AppSettings, password: String): String? {
        var lastError: String? = null
        for (item in outbox.items()) {
            var attempt = 1
            while (true) {
                try {
                    upload(item, settings, password)
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    note("FEHLER beim Upload von ${item.name} (Versuch $attempt): ${e.message}")
                    // Wrong login data does not get better by trying again.
                    if (attempt >= 3 || (e is FtpRefused && e.code == 530)) {
                        lastError = e.message ?: "Unbekannter Fehler."
                        break
                    }
                    attempt++
                    delay(retryDelayMs)
                }
            }
            _pending.value = outbox.items().size
        }
        return lastError?.let { if (it.endsWith(".")) it else "$it." }
    }

    private suspend fun upload(item: OutboxItem, settings: AppSettings, password: String) {
        val open = item.files.filter { outbox.exists(outbox.file(item, it)) }
        val total = open.sumOf { outbox.size(outbox.file(item, it)) }.coerceAtLeast(1)
        var before = 0L
        val ftp = Ftp(settings.ftpHost.trim(), settings.ftpPort)
        try {
            ftp.connect(settings.ftpUser, password)
            ftp.enter(item.folder)
            for (name in open) {
                val path = outbox.file(item, name)
                val size = outbox.size(path)
                val source = outbox.source(path)
                try {
                    ftp.upload(source, size, name) { sent -> running { it.copy(progress = ((before + sent).toFloat() / total)) } }
                } finally {
                    source.close()
                }
                before += size
                outbox.deleteFile(path)
                note("Gespeichert: ${item.folder}/$name (${size / 1024} kB)")
            }
            outbox.remove(item)
            ftp.quit()
        } finally {
            ftp.close()
        }
    }

    companion object {
        private const val POINTS_PER_UNIT = 72.0 / UNITS_PER_INCH

        internal fun safeName(text: String) = text.map { if (it < ' ' || it in "/\\:*?\"<>|") '_' else it }.joinToString("").trimStart('.')

        private fun timestamp(): String {
            val t = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
            return t.toString().take(19).padEnd(19, '0').replace("-", "").replace(":", "").replace("T", "_")
        }

        /** Log in and open the folder, nothing is uploaded. A missing folder is created. */
        suspend fun testFtp(settings: AppSettings, password: String, folder: String) {
            val ftp = Ftp(settings.ftpHost.trim(), settings.ftpPort)
            try {
                ftp.connect(settings.ftpUser, password)
                ftp.enter(folder)
                ftp.quit()
            } finally {
                ftp.close()
            }
        }
    }
}

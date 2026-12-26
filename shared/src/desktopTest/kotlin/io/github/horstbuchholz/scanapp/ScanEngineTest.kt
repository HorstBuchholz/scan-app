package io.github.horstbuchholz.scanapp

import io.github.horstbuchholz.scanapp.core.AppSettings
import io.github.horstbuchholz.scanapp.core.JobState
import io.github.horstbuchholz.scanapp.core.JobState.Outcome
import io.github.horstbuchholz.scanapp.core.Output
import io.github.horstbuchholz.scanapp.core.ScanEngine
import io.github.horstbuchholz.scanapp.core.ScanException
import io.github.horstbuchholz.scanapp.core.ScanPreset
import io.github.horstbuchholz.scanapp.core.Scanner
import io.github.horstbuchholz.scanapp.core.SettingsRepository
import io.github.horstbuchholz.scanapp.core.Tone
import io.github.horstbuchholz.scanapp.core.ToneMethod
import io.github.horstbuchholz.scanapp.core.scanTask
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScanEngineTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir: File = Files.createTempDirectory("scanapp").toFile()
    private val store = MemoryStore()
    private val engine by lazy { newEngine() }

    private fun newEngine() = ScanEngine(scope, dir.path, store, retryDelayMs = 20, scannerReadTimeoutMs = 2_000, busyPollMs = 20)

    @AfterTest
    fun tidy() {
        scope.cancel()
        dir.deleteRecursively()
    }

    private fun preset() = ScanPreset(id = "p", name = "Test", dpi = 75, folder = "/#scan_fb/Büro")

    private fun settings(scanner: FakeScanner?, ftp: FakeFtp, preset: ScanPreset = preset()) = AppSettings(
        scannerHost = "127.0.0.1", scannerPort = scanner?.port ?: 1, ftpHost = "127.0.0.1", ftpPort = ftp.port,
        ftpUser = "scan", presets = listOf(preset), selectedPresetId = preset.id,
    )

    private fun ScanEngine.await() = runBlocking {
        withTimeout(20_000) { state.first { it is JobState.Finished } as JobState.Finished }
    }

    private fun scan(scanner: FakeScanner, ftp: FakeFtp, preset: ScanPreset = preset(), password: String = "geheim"): JobState.Finished {
        engine.start(settings(scanner, ftp, preset), password)
        return engine.await()
    }

    @Test
    fun batchBecomesOnePdf() = FakeScanner(3).use { scanner ->
        FakeFtp().use { ftp ->
            val end = scan(scanner, ftp)
            assertEquals(Outcome.OK, end.outcome, end.toString())
            val (name, data) = ftp.files.entries.single()
            assertTrue(Regex("/#scan_fb/Büro/scan_\\d{8}_\\d{6}\\.pdf").matches(name), name)
            val text = String(data, Charsets.ISO_8859_1)
            assertEquals(6, Regex("/Type /Page ").findAll(text).count())
            for (jpeg in scanner.images.values) assertTrue(String(jpeg, Charsets.ISO_8859_1) in text)
            assertEquals(
                listOf("createSession", "sendTask", "startCapturing") +
                    List(3) { listOf("readImageBlock", "releaseImageBlocks") }.flatten() + listOf("stopCapturing", "closeSession"),
                scanner.methods.toList(),
            )
            assertNull(scanner.openSession)
            assertEquals(0, engine.pending.value)
            // The task asks for the paper plus the lead-in.
            assertTrue(""""attribute":"height","values":{"value":"14859"}""" in scanner.bodies[1])
        }
    }

    @Test
    fun jpegOutputWithoutBackSides() = FakeScanner(2).use { scanner ->
        FakeFtp(pasvWorks = false).use { ftp ->
            val end = scan(scanner, ftp, preset().copy(output = Output.JPEG, keepBack = false))
            assertEquals(Outcome.OK, end.outcome, end.toString())
            val names = ftp.files.keys.sorted()
            assertEquals(2, names.size)
            assertTrue(names[0].endsWith("_001_front.jpg") && names[1].endsWith("_002_front.jpg"), names.toString())
            assertContentEquals(scanner.images[3], ftp.files[names[1]])
        }
    }

    @Test
    fun brokenUploadIsRepeated() = FakeScanner(2).use { scanner ->
        FakeFtp(cutUploads = 2).use { ftp ->
            val end = scan(scanner, ftp)
            assertEquals(Outcome.OK, end.outcome, end.toString() + engine.log.value)
            assertTrue(String(ftp.files.values.single(), Charsets.ISO_8859_1).endsWith("%%EOF\n"))
        }
    }

    @Test
    fun failedUploadStaysOnThePhoneAndCanBeSentLater() = FakeScanner(1).use { scanner ->
        FakeFtp().use { ftp ->
            assertEquals(Outcome.ERROR, scan(scanner, ftp, password = "falsch").outcome)
            assertEquals(1, engine.pending.value)
            assertTrue(ftp.files.isEmpty())
            // Also after a restart of the app.
            val next = newEngine()
            assertEquals(1, next.pending.value)
            next.uploadPending(settings(scanner, ftp), "geheim")
            assertEquals(Outcome.OK, next.await().outcome)
            assertEquals(0, next.pending.value)
            assertEquals(1, ftp.files.size)
        }
    }

    @Test
    fun lostConnectionKeepsTheCompletePages() = FakeScanner(3, cutAtImage = 4).use { scanner ->
        FakeFtp().use { ftp ->
            val end = scan(scanner, ftp)
            assertEquals(Outcome.WARNING, end.outcome, end.toString())
            val (name, data) = ftp.files.entries.single()
            assertTrue(name.endsWith("_INCOMPLETE.pdf"), name)
            assertEquals(3, Regex("/Type /Page ").findAll(String(data, Charsets.ISO_8859_1)).count())
            assertNull(scanner.openSession)
        }
    }

    @Test
    fun jamIsReportedAsIncomplete() = FakeScanner(3, jamAtSheet = 2).use { scanner ->
        FakeFtp().use { ftp ->
            val end = scan(scanner, ftp)
            assertEquals(Outcome.WARNING, end.outcome)
            assertTrue("038001" in end.detail, end.detail)
        }
    }

    @Test
    fun emptyFeeder() = FakeScanner(0).use { scanner ->
        FakeFtp().use { ftp ->
            val end = scan(scanner, ftp)
            assertEquals("Kein Papier", end.title)
            assertNull(scanner.openSession)
        }
    }

    @Test
    fun stopKeepsWhatHasArrived() = FakeScanner(20, imageDelayMs = 60).use { scanner ->
        FakeFtp().use { ftp ->
            engine.start(settings(scanner, ftp), "geheim")
            runBlocking { withTimeout(10_000) { engine.state.first { it is JobState.Running && it.pages >= 3 } } }
            engine.stop()
            val end = engine.await()
            assertEquals(Outcome.OK, end.outcome, end.toString())
            val pages = Regex("/Type /Page ").findAll(String(ftp.files.values.single(), Charsets.ISO_8859_1)).count()
            assertTrue(pages in 3..6, "$pages")
            assertNull(scanner.openSession)
        }
    }

    @Test
    fun waitsForABusyScannerAndClosesItsOwnOldSession() = FakeScanner(1, busyAnswers = 2).use { scanner ->
        FakeFtp().use { ftp ->
            scanner.openSession = "S-old"
            store.put("scanner_session", "S-old")
            assertEquals(Outcome.OK, scan(scanner, ftp).outcome)
            assertEquals(listOf("stopCapturing", "closeSession", "createSession", "createSession", "createSession"), scanner.methods.take(5))
            assertNull(store.get("scanner_session"))
        }
    }

    @Test
    fun scannerNotReachable() = FakeFtp().use { ftp ->
        engine.start(settings(null, ftp), "geheim")
        assertEquals(Outcome.ERROR, engine.await().outcome)
    }

    @Test
    fun scannerInfo() = FakeScanner(0).use { scanner ->
        FakeFtp().use { ftp ->
            assertEquals("fi-8170", runBlocking { Scanner.info("127.0.0.1", scanner.port) }.model)
            runBlocking { ScanEngine.testFtp(settings(scanner, ftp), "geheim", "/#scan_fb") }
            assertFailsWith<ScanException> { runBlocking { ScanEngine.testFtp(settings(scanner, ftp), "falsch", "/") } }
            Unit
        }
    }

    @Test
    fun settingsSurviveARestartAndThePasswordStaysOutOfThem() {
        val secrets = MemoryStore()
        val repo = SettingsRepository(store, secrets)
        val changed = repo.load().copy(scannerHost = "192.168.1.5", presets = listOf(preset().copy(tone = Tone.CUSTOM, blackPoint = 77)))
        repo.save(changed)
        repo.password = "geheim"
        assertEquals(changed, SettingsRepository(store, secrets).load())
        assertTrue("geheim" !in store.get("settings")!!)
    }

    /** The reference comes from the MicroPython version that is proven with the real scanner. */
    @Test
    fun scanTaskIsByteForByteTheCapturedOne() {
        val reference = javaClass.getResource("/scan_task_75dpi.json")!!.readText()
        assertEquals(reference, scanTask(75, 9921, 14859, 80))
    }

    /** Leaves one PDF per tone method in build/samples for a look with a real PDF viewer. */
    @Test
    fun samples() {
        val target = File("build/samples").apply { mkdirs() }
        for (method in ToneMethod.entries) FakeScanner(2).use { scanner ->
            FakeFtp().use { ftp ->
                val end = scan(scanner, ftp, preset().copy(toneMethod = method, rotateBack = 180))
                assertEquals(Outcome.OK, end.outcome)
                File(target, "$method.pdf").writeBytes(ftp.files.values.single())
            }
        }
    }
}

package io.github.horstbuchholz.scanapp

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import io.github.horstbuchholz.scanapp.core.AppSettings
import io.github.horstbuchholz.scanapp.core.JobState
import io.github.horstbuchholz.scanapp.core.ScanEngine
import io.github.horstbuchholz.scanapp.core.SettingsRepository
import io.github.horstbuchholz.scanapp.ui.App
import io.github.horstbuchholz.scanapp.ui.Platform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.nio.file.Files
import kotlin.test.Test

private object TestPlatform : Platform {
    override val versionName = "0.1.0"
    override fun localIpv4(): String? = null

    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) = Unit
}

/** Draws every screen once (which also proves that it can be drawn) into build/screenshots. */
class ScreenshotTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val target = File("build/screenshots").apply { mkdirs() }

    private fun shot(name: String, engine: ScanEngine, repository: SettingsRepository, screen: String, height: Int = 800) {
        val scene = ImageComposeScene(400 * 2, height * 2, Density(2f)) { App(engine, repository, TestPlatform, screen) }
        try {
            // Two frames later every animation has reached its end.
            scene.render(0)
            scene.render(1_000_000_000)
            File(target, "$name.png").writeBytes(scene.render(2_000_000_000).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }

    @Test
    fun screens() = FakeScanner(6, imageDelayMs = 150).use { scanner ->
        FakeFtp().use { ftp ->
            val dir = Files.createTempDirectory("shots").toFile()
            try {
                val store = MemoryStore()
                val repository = SettingsRepository(store, MemoryStore())
                val engine = ScanEngine(scope, dir.path, store, retryDelayMs = 10)
                shot("1-first-start", engine, repository, "home")
                val settings = AppSettings(scannerHost = "127.0.0.1", scannerPort = scanner.port, ftpHost = "127.0.0.1", ftpPort = ftp.port, ftpUser = "scan")
                repository.save(settings)
                repository.password = "geheim"
                shot("2-home", engine, repository, "home")
                shot("3-preset", engine, repository, "preset:document", 1750)
                engine.start(settings, "geheim")
                runBlocking { withTimeout(10_000) { engine.state.first { it is JobState.Running && it.pages >= 5 } } }
                shot("4-running", engine, repository, "home")
                runBlocking { withTimeout(20_000) { engine.state.first { it is JobState.Finished } } }
                shot("5-done", engine, repository, "home")
                shot("6-settings", engine, repository, "settings", 1300)
                engine.start(settings, "falsch")
                runBlocking {
                    withTimeout(20_000) { engine.state.first { it is JobState.Running } }
                    withTimeout(20_000) { engine.state.first { it is JobState.Finished } }
                }
                shot("7-upload-failed", engine, repository, "home")
            } finally {
                scope.cancel()
                dir.deleteRecursively()
            }
        }
    }
}

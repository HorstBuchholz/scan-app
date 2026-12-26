package io.github.horstbuchholz.scanapp.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.github.horstbuchholz.scanapp.core.AppSettings
import io.github.horstbuchholz.scanapp.core.ScanEngine
import io.github.horstbuchholz.scanapp.core.ScanPreset
import io.github.horstbuchholz.scanapp.core.SettingsRepository
import kotlin.random.Random

/** What the shared user interface needs from the platform. */
interface Platform {
    val versionName: String

    /** IPv4 address of this device in the home network, or null. */
    fun localIpv4(): String?

    /** Call [onBack] for the system's back gesture while [enabled]. */
    @Composable
    fun BackHandler(enabled: Boolean, onBack: () -> Unit)
}

private const val HOME = "home"
private const val SETTINGS = "settings"
private const val NEW = "new"

/** Screens are plain strings so that they survive a rotation: home, settings, new:<copy of>, or a preset id. */
@Composable
fun App(engine: ScanEngine, repository: SettingsRepository, platform: Platform, startScreen: String = HOME) {
    var settings by remember { mutableStateOf(repository.load()) }
    var password by remember { mutableStateOf(repository.password) }
    var screen by rememberSaveable { mutableStateOf(startScreen) }

    fun change(next: AppSettings) {
        settings = next
        repository.save(next)
    }

    ScanTheme {
        when {
            screen == HOME -> HomeScreen(
                engine = engine,
                settings = settings,
                onSelect = { change(settings.copy(selectedPresetId = it)) },
                onEdit = { screen = "preset:$it" },
                onNew = { screen = NEW },
                onSettings = { screen = SETTINGS },
                onScan = { engine.start(settings, password) },
                onSendPending = { engine.uploadPending(settings, password) },
            )

            screen == SETTINGS -> SettingsScreen(
                engine = engine,
                initial = settings,
                initialPassword = password,
                platform = platform,
                onSave = { next, newPassword ->
                    change(next)
                    password = newPassword
                    repository.password = newPassword
                    screen = HOME
                },
                onClose = { screen = HOME },
            )

            else -> {
                val existing = settings.presets.firstOrNull { "preset:${it.id}" == screen }
                val newId = rememberSaveable(screen) { "p" + Random.nextLong(0, Long.MAX_VALUE).toString(36) }
                PresetScreen(
                    initial = existing ?: settings.selectedPreset.copy(id = newId, name = ""),
                    isNew = existing == null,
                    canDelete = existing != null && settings.presets.size > 1,
                    platform = platform,
                    onSave = { saved ->
                        change(
                            if (existing != null) settings.copy(presets = settings.presets.map { if (it.id == saved.id) saved else it })
                            else settings.copy(presets = settings.presets + saved, selectedPresetId = saved.id),
                        )
                        screen = HOME
                    },
                    onDelete = {
                        val rest: List<ScanPreset> = settings.presets.filter { it.id != existing?.id }
                        change(settings.copy(presets = rest, selectedPresetId = if (settings.selectedPresetId == existing?.id) rest.first().id else settings.selectedPresetId))
                        screen = HOME
                    },
                    onClose = { screen = HOME },
                )
            }
        }
    }
}

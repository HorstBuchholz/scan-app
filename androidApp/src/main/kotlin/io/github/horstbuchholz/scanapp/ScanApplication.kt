package io.github.horstbuchholz.scanapp

import android.app.Application
import io.github.horstbuchholz.scanapp.core.ScanEngine
import io.github.horstbuchholz.scanapp.core.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Holds the scan engine, so that a scan survives a rotation of the screen. */
class ScanApplication : Application() {
    private val plain by lazy { PreferencesStore(getSharedPreferences("scan-app", MODE_PRIVATE)) }
    val repository by lazy { SettingsRepository(plain, KeystoreStore(getSharedPreferences("scan-app-secrets", MODE_PRIVATE))) }
    val engine by lazy { ScanEngine(CoroutineScope(SupervisorJob() + Dispatchers.IO), filesDir.path, plain) }
}

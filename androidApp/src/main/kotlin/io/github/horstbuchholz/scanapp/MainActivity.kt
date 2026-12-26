package io.github.horstbuchholz.scanapp

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.github.horstbuchholz.scanapp.core.JobState
import io.github.horstbuchholz.scanapp.ui.App
import io.github.horstbuchholz.scanapp.ui.Platform
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ScanApplication
        setContent {
            val state by app.engine.state.collectAsState()
            val running = state is JobState.Running
            // A sleeping phone may cut the connection to the scanner in the middle of a batch.
            DisposableEffect(running) {
                if (running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
            App(app.engine, app.repository, AndroidPlatform)
        }
    }
}

private object AndroidPlatform : Platform {
    override val versionName = BuildConfig.VERSION_NAME

    override fun localIpv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .sortedByDescending { it.name.startsWith("wlan") }
            .flatMap { it.inetAddresses.asSequence() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    } catch (e: SocketException) {
        null
    }

    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) = androidx.activity.compose.BackHandler(enabled, onBack)
}

package io.github.horstbuchholz.scanapp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.horstbuchholz.scanapp.core.AppSettings
import io.github.horstbuchholz.scanapp.core.ScanEngine
import io.github.horstbuchholz.scanapp.core.ScanException
import io.github.horstbuchholz.scanapp.core.Scanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Result line of a connection test. */
private class Check(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var text by mutableStateOf("")
        private set
    var ok by mutableStateOf(true)
        private set

    fun run(message: String, block: suspend () -> String) {
        if (busy) return
        busy = true
        ok = true
        text = message
        scope.launch {
            try {
                text = block()
            } catch (e: ScanException) {
                ok = false
                text = e.message.orEmpty()
            } finally {
                busy = false
            }
        }
    }
}

@Composable
private fun CheckLine(check: Check) {
    if (check.text.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (check.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(
            check.text, style = MaterialTheme.typography.bodyMedium,
            color = if (check.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
    }
}

private val ipv4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

@Composable
internal fun SettingsScreen(
    engine: ScanEngine,
    initial: AppSettings,
    initialPassword: String,
    platform: Platform,
    onSave: (AppSettings, String) -> Unit,
    onClose: () -> Unit,
) {
    var scannerHost by rememberSaveable { mutableStateOf(initial.scannerHost) }
    var scannerPort by rememberSaveable { mutableStateOf(initial.scannerPort) }
    var ftpHost by rememberSaveable { mutableStateOf(initial.ftpHost) }
    var ftpPort by rememberSaveable { mutableStateOf(initial.ftpPort) }
    var ftpUser by rememberSaveable { mutableStateOf(initial.ftpUser) }
    // Not saveable on purpose: saved state is written to disk unencrypted.
    var password by remember { mutableStateOf(initialPassword) }
    var showPassword by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val scannerCheck = remember { Check(scope) }
    val ftpCheck = remember { Check(scope) }
    val log by engine.log.collectAsState()
    val current = initial.copy(
        scannerHost = scannerHost.trim(), scannerPort = scannerPort,
        ftpHost = ftpHost.trim(), ftpPort = ftpPort, ftpUser = ftpUser.trim(),
    )

    FormScreen(
        title = "Einstellungen",
        platform = platform,
        changed = current != initial || password != initialPassword,
        canSave = true,
        onSave = { onSave(current, password) },
        onClose = onClose,
    ) {
        Section("Scanner") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field("Adresse", scannerHost, Modifier.weight(1f), keyboard = KeyboardType.Uri) { scannerHost = it }
                NumberField("Port", scannerPort, 1..65535, Modifier.weight(0.5f)) { scannerPort = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton({
                    scannerCheck.run("Suche im Heimnetz …") {
                        val own = platform.localIpv4() ?: listOf(current.scannerHost, current.ftpHost).firstOrNull(ipv4::matches)
                            ?: throw ScanException("Keine WLAN-Adresse gefunden. Ist das Handy im Heimnetz?")
                        val found = Scanner.find(own, scannerPort)
                        if (found.isEmpty()) throw ScanException("Kein Scanner gefunden. Ist er eingeschaltet und im selben Netz?")
                        scannerHost = found.first().host
                        found.joinToString("\n") { "Gefunden: ${it.model} unter ${it.host}" }
                    }
                }, enabled = !scannerCheck.busy) { Text("Suchen") }
                OutlinedButton({
                    scannerCheck.run("Frage den Scanner …") {
                        val info = Scanner.info(current.scannerHost, scannerPort)
                        "${info.manufacturer} ${info.model} antwortet" + if (info.inUse) ", ist aber gerade belegt (USB-Kabel?)" else ""
                    }
                }, enabled = !scannerCheck.busy && scannerHost.isNotBlank()) { Text("Testen") }
            }
            CheckLine(scannerCheck)
            Hint("Am besten im Router einstellen, dass der Scanner immer dieselbe Adresse bekommt.")
        }

        Section("Ablage (FTP)") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field("Server", ftpHost, Modifier.weight(1f), keyboard = KeyboardType.Uri) { ftpHost = it }
                NumberField("Port", ftpPort, 1..65535, Modifier.weight(0.5f)) { ftpPort = it }
            }
            Field("Benutzer", ftpUser) { ftpUser = it }
            Field(
                "Passwort", password, keyboard = KeyboardType.Password,
                transformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailing = { TextButton({ showPassword = !showPassword }) { Text(if (showPassword) "Verbergen" else "Zeigen") } },
            ) { password = it }
            OutlinedButton({
                ftpCheck.run("Melde mich an …") {
                    ScanEngine.testFtp(current, password, initial.selectedPreset.folder)
                    "Anmeldung klappt, Ordner ${initial.selectedPreset.folder} ist erreichbar"
                }
            }, enabled = !ftpCheck.busy && ftpHost.isNotBlank() && ftpUser.isNotBlank()) { Text("Testen") }
            CheckLine(ftpCheck)
            Hint("Der Zielordner gehört zum Preset. FTP überträgt unverschlüsselt und ist nur für das Heimnetz gedacht.")
        }

        Section("Protokoll") {
            if (log.isEmpty()) Hint("Seit dem Start der App wurde nichts gescannt.")
            else SelectionContainer {
                Column { log.forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) } }
            }
        }
        Text(
            "Scan-App ${platform.versionName} · Scanner-Protokoll nach Omascan von Matt Wolfgang (MIT-Lizenz)",
            Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

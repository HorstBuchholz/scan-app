package io.github.horstbuchholz.scanapp.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.horstbuchholz.scanapp.core.AppSettings
import io.github.horstbuchholz.scanapp.core.JobState
import io.github.horstbuchholz.scanapp.core.JobState.Outcome
import io.github.horstbuchholz.scanapp.core.Output
import io.github.horstbuchholz.scanapp.core.Paper
import io.github.horstbuchholz.scanapp.core.Phase
import io.github.horstbuchholz.scanapp.core.ScanEngine
import io.github.horstbuchholz.scanapp.core.ScanPreset
import io.github.horstbuchholz.scanapp.core.Tone

internal fun Tone.label() = when (this) {
    Tone.OFF -> "Aus"
    Tone.SOFT -> "Weich"
    Tone.DOCUMENT -> "Klar"
    Tone.STRONG -> "Stark"
    Tone.CUSTOM -> "Eigen"
}

internal fun ScanPreset.summary(): String = listOfNotNull(
    "$dpi dpi",
    when (paper) { Paper.A4 -> "A4"; Paper.LETTER -> "Letter"; Paper.CUSTOM -> "Eigenes Format" },
    if (keepBack) "beidseitig" else "einseitig",
    if (output == Output.PDF) "PDF" else "JPEG",
    if (output == Output.PDF) "Kontrast ${tone.label().lowercase()}" else null,
).joinToString(" · ")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreen(
    engine: ScanEngine,
    settings: AppSettings,
    onSelect: (String) -> Unit,
    onEdit: (String) -> Unit,
    onNew: () -> Unit,
    onSettings: () -> Unit,
    onScan: () -> Unit,
    onSendPending: () -> Unit,
) {
    val state by engine.state.collectAsState()
    val pending by engine.pending.collectAsState()
    val running = state as? JobState.Running

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Scan-App", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onSettings, enabled = running == null) { Icon(Icons.Default.Settings, "Einstellungen") }
                },
            )
        },
        bottomBar = {
            Surface(shadowElevation = 8.dp, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), contentAlignment = Alignment.Center) {
                    val size = Modifier.widthIn(max = 560.dp).fillMaxWidth().height(60.dp)
                    if (running != null) {
                        val canStop = running.phase != Phase.BUILDING && running.phase != Phase.UPLOADING && !running.stopping
                        Button(
                            engine::stop, size, enabled = canStop,
                            colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError),
                        ) { Text(if (running.stopping) "Wird angehalten …" else "Anhalten", style = MaterialTheme.typography.titleMedium) }
                    } else {
                        Button(onScan, size, enabled = settings.isComplete) {
                            Text("Scannen", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 640.dp).selectableGroup(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!settings.isComplete) item {
                    Notice("Noch nicht eingerichtet", "Trage die Adresse des Scanners und den FTP-Zugang ein.", "Einrichten", onSettings)
                }
                item { StatusCard(state, settings.selectedPreset, engine::dismiss) }
                if (pending > 0 && running == null) item {
                    Notice(
                        if (pending == 1) "1 Scan wartet auf dem Handy" else "$pending Scans warten auf dem Handy",
                        "Der Upload hat nicht geklappt. Es ist nichts verloren.", "Jetzt senden", onSendPending,
                    )
                }
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Presets", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                        TextButton(onNew, enabled = running == null) {
                            Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                            Text("Neu", Modifier.padding(start = 6.dp))
                        }
                    }
                }
                items(settings.presets, key = { it.id }) { preset ->
                    PresetCard(preset, preset.id == settings.selectedPreset.id, running == null, { onSelect(preset.id) }, { onEdit(preset.id) })
                }
            }
        }
    }
}

@Composable
private fun PresetCard(preset: ScanPreset, selected: Boolean, enabled: Boolean, onSelect: () -> Unit, onEdit: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(
            if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                RadioButton(selected, onClick = null, enabled = enabled)
                Column {
                    Text(preset.name, style = MaterialTheme.typography.titleSmall)
                    Text(preset.summary(), style = MaterialTheme.typography.bodySmall)
                }
            }
            IconButton(onEdit, enabled = enabled, modifier = Modifier.padding(end = 4.dp)) { Icon(Icons.Default.Edit, "${preset.name} bearbeiten") }
        }
    }
}

@Composable
private fun Notice(title: String, text: String, action: String, onAction: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Card(colors = CardDefaults.cardColors(c.tertiaryContainer, c.onTertiaryContainer)) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 8.dp, bottom = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodyMedium)
            TextButton(
                onAction, Modifier.align(Alignment.End),
                colors = ButtonDefaults.textButtonColors(contentColor = c.onTertiaryContainer),
            ) { Text(action, fontWeight = FontWeight.SemiBold) }
        }
    }
}

@Composable
private fun StatusCard(state: JobState, preset: ScanPreset, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val (container, content) = when ((state as? JobState.Finished)?.outcome) {
        Outcome.WARNING -> c.tertiaryContainer to c.onTertiaryContainer
        Outcome.ERROR -> c.errorContainer to c.onErrorContainer
        else -> c.secondaryContainer to c.onSecondaryContainer
    }
    Card(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(container, content)) {
        AnimatedContent(state, contentKey = { it::class }) { s ->
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (s) {
                    JobState.Idle -> {
                        Text("Bereit", style = MaterialTheme.typography.headlineSmall)
                        Text("Papier einlegen und mit „${preset.name}“ scannen. Ablage in ${preset.folder}", style = MaterialTheme.typography.bodyMedium)
                    }
                    is JobState.Running -> RunningContent(s, content)
                    is JobState.Finished -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(if (s.outcome == Outcome.OK) Icons.Default.CheckCircle else Icons.Default.Warning, null, Modifier.padding(top = 3.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(s.title, style = MaterialTheme.typography.titleLarge)
                            Text(s.detail, style = MaterialTheme.typography.bodyMedium)
                        }
                        IconButton(onDismiss, Modifier.size(32.dp)) { Icon(Icons.Default.Close, "Meldung schließen") }
                    }
                }
            }
        }
    }
}

@Composable
private fun RunningContent(s: JobState.Running, color: Color) {
    val title = when (s.phase) {
        Phase.CONNECTING -> "Scanner startet …"
        Phase.BUSY -> "Scanner ist noch belegt, bitte warten …"
        Phase.SCANNING -> "Scannt …"
        Phase.BUILDING -> "Dokument wird erstellt …"
        Phase.UPLOADING -> "Wird übertragen …"
    }
    Text(title, style = MaterialTheme.typography.headlineSmall)
    if (s.pages > 0) {
        val mb = s.bytes / 100_000
        Text("${s.sheets} ${if (s.sheets == 1) "Blatt" else "Blätter"}, ${s.pages} ${if (s.pages == 1) "Seite" else "Seiten"}, ${mb / 10},${mb % 10} MB", style = MaterialTheme.typography.bodyLarge)
    }
    val bar = Modifier.fillMaxWidth().padding(top = 4.dp)
    val progress = s.progress
    if (s.phase == Phase.UPLOADING && progress != null) LinearProgressIndicator({ progress }, bar, color = color, trackColor = color.copy(alpha = 0.2f))
    else LinearProgressIndicator(bar, color = color, trackColor = color.copy(alpha = 0.2f))
}

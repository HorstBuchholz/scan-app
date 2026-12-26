package io.github.horstbuchholz.scanapp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.horstbuchholz.scanapp.core.Output
import io.github.horstbuchholz.scanapp.core.Paper
import io.github.horstbuchholz.scanapp.core.ScanPreset
import io.github.horstbuchholz.scanapp.core.Tone
import io.github.horstbuchholz.scanapp.core.ToneMethod
import io.github.horstbuchholz.scanapp.core.mmToUnits
import io.github.horstbuchholz.scanapp.core.unitsToMm
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

private val presetSaver = Saver<ScanPreset, String>(
    save = { Json.encodeToString(ScanPreset.serializer(), it) },
    restore = { Json.decodeFromString(ScanPreset.serializer(), it) },
)

/** Frame of the two form screens. Leaving with unsaved changes asks first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FormScreen(
    title: String,
    platform: Platform,
    changed: Boolean,
    canSave: Boolean,
    onSave: () -> Unit,
    onClose: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    val leave = { if (changed) asking = true else onClose() }
    platform.BackHandler(true, leave)
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Änderungen verwerfen?") },
        text = { Text("Die Änderungen sind noch nicht gespeichert.") },
        confirmButton = { TextButton(onClose) { Text("Verwerfen") } },
        dismissButton = { TextButton({ asking = false }) { Text("Weiter bearbeiten") } },
    )
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(leave) { Icon(Icons.Default.Close, "Schließen") } },
                actions = { Button(onSave, Modifier.padding(end = 12.dp), enabled = canSave) { Text("Speichern") } },
            )
        },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner).imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = content,
            )
        }
    }
}

@Composable
internal fun PresetScreen(
    initial: ScanPreset,
    isNew: Boolean,
    canDelete: Boolean,
    platform: Platform,
    onSave: (ScanPreset) -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
) {
    var p by rememberSaveable(stateSaver = presetSaver) { mutableStateOf(initial) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val pdf = p.output == Output.PDF
    val tonesValid = p.tone != Tone.CUSTOM || p.whitePoint > p.blackPoint

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("„${initial.name}“ löschen?") },
        confirmButton = { TextButton(onDelete) { Text("Löschen") } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("Behalten") } },
    )

    FormScreen(
        title = if (isNew) "Neues Preset" else "Preset",
        platform = platform,
        changed = p != initial,
        canSave = p.name.isNotBlank() && p.folder.isNotBlank() && tonesValid,
        onSave = { onSave(p.copy(name = p.name.trim(), folder = p.folder.trim())) },
        onClose = onClose,
    ) {
        Field("Name", p.name, hint = "Zum Beispiel Rechnung") { p = p.copy(name = it) }

        Section("Ausgabe") {
            Choice("Format", listOf(Output.PDF to "Ein PDF pro Stapel", Output.JPEG to "JPEG je Seite"), p.output) { p = p.copy(output = it) }
            Field("Ordner auf dem Server", p.folder, hint = "Fehlende Ordner werden angelegt", error = p.folder.isBlank()) { p = p.copy(folder = it) }
            Field("Dateiname beginnt mit", p.filePrefix, hint = "Danach folgen Datum und Uhrzeit") { p = p.copy(filePrefix = it) }
        }

        Section("Scan") {
            Choice("Auflösung (dpi)", listOf(150, 200, 300, 400, 600).map { it to "$it" }, p.dpi) { p = p.copy(dpi = it) }
            Choice("Papier", listOf(Paper.A4 to "A4", Paper.LETTER to "Letter", Paper.CUSTOM to "Eigenes"), p.paper) { p = p.copy(paper = it) }
            if (p.paper == Paper.CUSTOM) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NumberField("Breite in mm", unitsToMm(p.customWidth).roundToInt(), 50..215, Modifier.weight(1f)) { p = p.copy(customWidth = mmToUnits(it.toDouble())) }
                NumberField("Höhe in mm", unitsToMm(p.customHeight).roundToInt(), 50..355, Modifier.weight(1f)) { p = p.copy(customHeight = mmToUnits(it.toDouble())) }
            }
            ValueSlider("JPEG-Qualität", p.jpegQuality, 30..100, step = 5) { p = p.copy(jpegQuality = it) }
        }

        Section("Seiten") {
            Toggle("Rückseiten behalten", "Der Scanner erfasst immer beide Seiten", p.keepBack) { p = p.copy(keepBack = it) }
            if (p.keepBack) {
                ValueSlider("Leere Rückseiten weglassen unter", p.blankBackBelowKb, 0..500, " kB", step = 10) { p = p.copy(blankBackBelowKb = it) }
                Hint("0 kB behält alles. Den passenden Wert zeigt das Protokoll in den Einstellungen nach einem Test mit leeren Rückseiten.")
            }
            if (pdf) {
                val angles = listOf(0, 90, 180, 270).map { it to "$it°" }
                Choice("Vorderseite drehen", angles, p.rotateFront) { p = p.copy(rotateFront = it) }
                if (p.keepBack) Choice("Rückseite drehen", angles, p.rotateBack) { p = p.copy(rotateBack = it) }
            }
        }

        if (pdf) {
            Section("Bild") {
                Choice("Kontrast", Tone.entries.map { it to it.label() }, p.tone) { p = p.copy(tone = it) }
                Hint(
                    when (p.tone) {
                        Tone.OFF -> "Wie gescannt, Papier bleibt leicht grau."
                        Tone.SOFT -> "Weißes Papier, helles Grau und Bleistift bleiben sichtbar."
                        Tone.DOCUMENT -> "Kräftig: helles Grau wird weiß, dunkles Grau schwarz."
                        Tone.STRONG -> "Noch kräftiger, für dünnes Papier mit durchscheinender Rückseite."
                        Tone.CUSTOM -> "Dunkler als der Schwarzpunkt wird schwarz, heller als der Weißpunkt wird weiß."
                    },
                )
                if (p.tone == Tone.CUSTOM) {
                    ValueSlider("Schwarzpunkt", p.blackPoint, 0..254) { p = p.copy(blackPoint = it) }
                    ValueSlider("Weißpunkt", p.whitePoint, 1..255) { p = p.copy(whitePoint = it) }
                    if (!tonesValid) Text("Der Weißpunkt muss über dem Schwarzpunkt liegen.", color = androidx.compose.material3.MaterialTheme.colorScheme.error)
                }
                ValueSlider("Weißer Rand gegen Schatten", p.edgeFillMm.roundToInt(), 0..15, " mm") { p = p.copy(edgeFillMm = it.toDouble()) }
            }
            Section("Erweitert") {
                Choice(
                    "Kontrast im PDF",
                    listOf(ToneMethod.BLEND to "Mischung", ToneMethod.FUNCTION to "Farbraum", ToneMethod.DECODE to "Decode"), p.toneMethod,
                ) { p = p.copy(toneMethod = it) }
                Hint("Nur ändern, wenn ein PDF-Programm den Kontrast nicht anzeigt.")
                NumberField("Vorlauf (1/1200 Zoll)", p.scanLead, 0..2400, hint = "Bereich vor der Papierkante, der ausgeblendet wird. Normal: 780") { p = p.copy(scanLead = it) }
            }
        } else {
            Hint("Drehung, Kontrast und Rand gibt es nur im PDF. JPEG-Dateien bleiben genau so, wie der Scanner sie liefert, auch mit dem grauen Streifen am oberen Rand.")
        }

        if (canDelete) TextButton({ confirmDelete = true }, Modifier.align(Alignment.CenterHorizontally)) {
            Icon(Icons.Default.Delete, null)
            Text("Preset löschen", Modifier.padding(start = 8.dp))
        }
    }
}

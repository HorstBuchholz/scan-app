package io.github.horstbuchholz.scanapp.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The unit the scanner expects: 1/1200 inch. */
const val UNITS_PER_INCH = 1200
private const val MM_PER_INCH = 25.4

fun mmToUnits(mm: Double): Int = kotlin.math.round(mm / MM_PER_INCH * UNITS_PER_INCH).toInt()
fun unitsToMm(units: Int): Double = units * MM_PER_INCH / UNITS_PER_INCH

@Serializable
enum class Paper(val width: Int, val height: Int) {
    A4(9921, 14031),
    LETTER(10200, 13200),
    CUSTOM(0, 0),
}

/** Input values 0-255 that become black and white. Display only, the JPEG data stays as scanned. */
@Serializable
enum class Tone(val black: Int, val white: Int) {
    OFF(0, 255),
    SOFT(30, 215),
    DOCUMENT(90, 200),
    STRONG(110, 190),
    CUSTOM(0, 0),
}

/** How the tone is written into the PDF. Viewers differ in what they honour. */
@Serializable
enum class ToneMethod { BLEND, FUNCTION, DECODE }

@Serializable
enum class Output { PDF, JPEG }

/** Everything that describes one kind of scan. Contains no address and no password. */
@Serializable
data class ScanPreset(
    val id: String,
    val name: String,
    val dpi: Int = 300,
    val paper: Paper = Paper.A4,
    val customWidth: Int = Paper.A4.width,
    val customHeight: Int = Paper.A4.height,
    val jpegQuality: Int = 80,
    val keepBack: Boolean = true,
    /** Back sides smaller than this are dropped as blank, 0 = keep all. */
    val blankBackBelowKb: Int = 0,
    val rotateFront: Int = 0,
    val rotateBack: Int = 0,
    val tone: Tone = Tone.DOCUMENT,
    val blackPoint: Int = 90,
    val whitePoint: Int = 200,
    val toneMethod: ToneMethod = ToneMethod.BLEND,
    val edgeFillMm: Double = 2.0,
    /** The image starts about 16 mm before the paper; this much is scanned extra and hidden in the PDF. */
    val scanLead: Int = 780,
    val output: Output = Output.PDF,
    val folder: String = "/#scan_fb",
    val filePrefix: String = "scan_",
) {
    val width: Int get() = if (paper == Paper.CUSTOM) customWidth else paper.width
    val height: Int get() = if (paper == Paper.CUSTOM) customHeight else paper.height

    /** (black, white) or null when nothing has to be changed. */
    val levels: Pair<Int, Int>?
        get() = when (tone) {
            Tone.OFF -> null
            Tone.CUSTOM -> (blackPoint to whitePoint).takeIf { whitePoint > blackPoint }
            else -> tone.black to tone.white
        }
}

@Serializable
data class AppSettings(
    val scannerHost: String = "",
    val scannerPort: Int = 80,
    val ftpHost: String = "fritz.box",
    val ftpPort: Int = 21,
    val ftpUser: String = "",
    val presets: List<ScanPreset> = defaultPresets,
    val selectedPresetId: String = defaultPresets.first().id,
) {
    val selectedPreset: ScanPreset
        get() = presets.firstOrNull { it.id == selectedPresetId } ?: presets.first()
    val isComplete: Boolean
        get() = scannerHost.isNotBlank() && ftpHost.isNotBlank() && ftpUser.isNotBlank()

    companion object {
        val defaultPresets = listOf(
            ScanPreset(id = "document", name = "Dokument"),
            ScanPreset(id = "simplex", name = "Nur Vorderseiten", keepBack = false),
            ScanPreset(id = "thin", name = "Dünnes Papier", tone = Tone.STRONG),
            ScanPreset(id = "photo", name = "Original ohne Aufhellung", tone = Tone.OFF, edgeFillMm = 0.0),
        )
    }
}

/** Small persistent storage, implemented per platform. */
interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String?)
}

private const val KEY_SETTINGS = "settings"
private const val KEY_PASSWORD = "ftp_password"

/** Settings go into [plain] as JSON, the password into [secrets] (Keystore, later Keychain). */
class SettingsRepository(private val plain: KeyValueStore, private val secrets: KeyValueStore) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

    fun load(): AppSettings {
        val text = plain.get(KEY_SETTINGS) ?: return AppSettings()
        return try {
            json.decodeFromString<AppSettings>(text).let { if (it.presets.isEmpty()) it.copy(presets = AppSettings.defaultPresets) else it }
        } catch (e: IllegalArgumentException) {
            // Keep what could not be read instead of silently overwriting it.
            plain.put("$KEY_SETTINGS.unreadable", text)
            AppSettings()
        }
    }

    fun save(settings: AppSettings) = plain.put(KEY_SETTINGS, json.encodeToString(AppSettings.serializer(), settings))

    var password: String
        get() = secrets.get(KEY_PASSWORD).orEmpty()
        set(value) = secrets.put(KEY_PASSWORD, value.ifEmpty { null })
}

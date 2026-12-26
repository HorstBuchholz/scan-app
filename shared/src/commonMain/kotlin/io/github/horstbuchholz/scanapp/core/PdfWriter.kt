package io.github.horstbuchholz.scanapp.core

import kotlinx.io.Sink
import kotlin.math.abs
import kotlin.math.round

internal class JpegInfo(val width: Int, val height: Int, val components: Int)

/** Size and number of colour components from the header of a JPEG, or null. */
internal fun jpegInfo(b: ByteArray): JpegInfo? {
    fun u(i: Int) = b[i].toInt() and 0xFF
    if (b.size < 4 || u(0) != 0xFF || u(1) != 0xD8) return null
    var i = 2
    while (i + 9 < b.size) {
        if (u(i) != 0xFF) return null
        val m = u(i + 1)
        when {
            m == 0xFF -> i += 1 // fill byte
            m == 0x01 || m in 0xD0..0xD9 -> i += 2 // markers without a length
            m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC -> {
                val h = (u(i + 5) shl 8) or u(i + 6)
                val w = (u(i + 7) shl 8) or u(i + 8)
                // Height 0 means that it is defined later by a DNL marker.
                return if (w == 0 || h == 0) null else JpegInfo(w, h, u(i + 9))
            }
            else -> i += 2 + ((u(i + 2) shl 8) or u(i + 3))
        }
    }
    return null
}

/** Fixed number of decimals with a point, whatever the language of the phone. */
internal fun fixed(value: Double, digits: Int): String {
    var scale = 1L
    repeat(digits) { scale *= 10 }
    val n = round(abs(value) * scale).toLong()
    val sign = if (value < 0) "-" else ""
    return "$sign${n / scale}.${(n % scale).toString().padStart(digits, '0')}"
}

/** Settings of a page. They change how it is displayed, never the image data. */
internal class PageStyle(
    /** Visible size in points, null = the whole image. */
    val size: Pair<Double, Double>? = null,
    /** Points of the image hidden above the page (the scanner's lead-in). */
    val skipTop: Double = 0.0,
    val levels: Pair<Int, Int>? = null,
    val toneMethod: ToneMethod = ToneMethod.BLEND,
    /** Width in points of a white frame painted over the page edges. */
    val edgeFill: Double = 0.0,
)

/** Writes a multi-page PDF from JPEGs. The JPEG data is embedded unchanged. */
internal class PdfWriter(private val out: Sink) {
    private var pos = 0L
    private val offsets = mutableListOf(0L, 0L, 0L) // object 0 unused, 1 = catalog, 2 = page tree
    private val pages = mutableListOf<Int>()
    private val toneFunctions = mutableMapOf<Triple<Int, Int, Int>, Int>()

    init {
        write("%PDF-1.4\n%".encodeToByteArray() + byteArrayOf(0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), 0x0A))
    }

    private fun write(data: ByteArray) {
        out.write(data)
        pos += data.size
    }

    private fun alloc(): Int {
        offsets += 0L
        return offsets.lastIndex
    }

    private fun obj(num: Int, body: String) {
        offsets[num] = pos
        write("$num 0 obj\n$body\nendobj\n".encodeToByteArray())
    }

    fun addPage(jpeg: ByteArray, width: Int, height: Int, components: Int, dpi: Int, rotate: Int, style: PageStyle) {
        val levels = style.levels?.takeIf { it.second > it.first && (components == 1 || components == 3) }
        var colorSpace = when (components) {
            1 -> "/DeviceGray"
            4 -> "/DeviceCMYK"
            else -> "/DeviceRGB"
        }
        var decode = ""
        if (levels != null && style.toneMethod == ToneMethod.DECODE) {
            val (black, white) = levels
            val span = (white - black).toDouble()
            val pair = "${fixed(-black / span, 4)} ${fixed((255 - black) / span, 4)} "
            decode = "/Decode [ ${pair.repeat(components)}] "
        } else if (levels != null && style.toneMethod == ToneMethod.FUNCTION) {
            val fn = toneFunction(levels, components)
            colorSpace = if (components == 3) "[ /DeviceN [ /ScanR /ScanG /ScanB ] /DeviceRGB $fn 0 R ]"
            else "[ /Separation /ScanK /DeviceGray $fn 0 R ]"
        }
        val img = alloc()
        offsets[img] = pos
        write(
            ("$img 0 obj\n<< /Type /XObject /Subtype /Image /Width $width /Height $height " +
                "/ColorSpace $colorSpace /BitsPerComponent 8 $decode/Filter /DCTDecode /Length ${jpeg.size} >>\nstream\n").encodeToByteArray(),
        )
        write(jpeg)
        write("\nendstream\nendobj\n".encodeToByteArray())

        val wPt = width * 72.0 / dpi
        val hPt = height * 72.0 / dpi
        val (pw, ph) = style.size ?: (wPt to hPt)
        fun n(v: Double) = fixed(v, 2)
        val box = "0 0 ${n(pw)} ${n(ph)} re f"
        // The origin of the image is its lower left corner; its top edge sits skipTop above the page.
        var content = "q ${n(wPt)} 0 0 ${n(hPt)} 0 ${n(ph + style.skipTop - hPt)} cm /Im0 Do Q"
        var resources = "/XObject << /Im0 $img 0 R >>"
        if (levels != null && style.toneMethod == ToneMethod.BLEND) {
            // Two fills over the page: ColorBurn moves the black point, ColorDodge the white
            // point. White underneath keeps uncovered areas white.
            val (black, white) = levels
            content = "1 g $box $content"
            if (black > 0) content += " /TB gs ${fixed(1 - black / 255.0, 4)} g $box"
            if (white < 255) content += " /TD gs ${fixed((255.0 - white) / (255.0 - black), 4)} g $box"
            content += " /TN gs"
            resources += " /ExtGState << /TB << /BM /ColorBurn >> /TD << /BM /ColorDodge >> /TN << /BM /Normal >> >>"
        }
        val f = style.edgeFill
        if (f > 0) {
            content += " 1 g 0 0 ${n(pw)} ${n(f)} re 0 ${n(ph - f)} ${n(pw)} ${n(f)} re " +
                "0 0 ${n(f)} ${n(ph)} re ${n(pw - f)} 0 ${n(f)} ${n(ph)} re f"
        }
        val cont = alloc()
        obj(cont, "<< /Length ${content.length} >>\nstream\n$content\nendstream")
        val page = alloc()
        obj(
            page,
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${n(pw)} ${n(ph)}] /Rotate ${rotate.mod(360)} " +
                "/Resources << $resources >> /Contents $cont 0 R >>",
        )
        pages += page
    }

    /** A function out = (in - black) / (white - black), clipped to 0..1. Written once per setting. */
    private fun toneFunction(levels: Pair<Int, Int>, components: Int): Int =
        toneFunctions.getOrPut(Triple(levels.first, levels.second, components)) {
            val (black, white) = levels
            val step = "${fixed(black / 255.0, 5)} sub ${fixed(255.0 / (white - black), 5)} mul"
            val code = if (components == 3) "{ $step 3 1 roll $step 3 1 roll $step 3 1 roll }" else "{ $step }"
            val limits = if (components == 3) "[ 0 1 0 1 0 1 ]" else "[ 0 1 ]"
            val num = alloc()
            obj(num, "<< /FunctionType 4 /Domain $limits /Range $limits /Length ${code.length} >>\nstream\n$code\nendstream")
            num
        }

    /** Page tree, catalog, cross-reference table and trailer. The sink stays open. */
    fun finish() {
        obj(2, "<< /Type /Pages /Kids [${pages.joinToString(" ") { "$it 0 R" }}] /Count ${pages.size} >>")
        obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        val xref = pos
        val table = StringBuilder("xref\n0 ${offsets.size}\n0000000000 65535 f \n")
        for (i in 1..offsets.lastIndex) table.append(offsets[i].toString().padStart(10, '0')).append(" 00000 n \n")
        table.append("trailer\n<< /Size ${offsets.size} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        write(table.toString().encodeToByteArray())
    }
}

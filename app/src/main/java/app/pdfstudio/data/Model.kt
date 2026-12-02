package app.pdfstudio.data

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.hypot

/** All coordinates are normalized (0..1) in the displayed page space, origin top-left. */
sealed interface Ann {
    val page: Int
    val color: Int
}

data class HighlightAnn(override val page: Int, val l: Float, val t: Float, val r: Float, val b: Float, override val color: Int) : Ann
data class UnderlineAnn(override val page: Int, val l: Float, val t: Float, val r: Float, val b: Float, override val color: Int) : Ann
data class PenAnn(override val page: Int, val pts: List<Offset>, override val color: Int, val width: Float) : Ann
data class TextAnn(override val page: Int, val x: Float, val y: Float, val text: String, override val color: Int, val size: Float) : Ann
class StampAnn(override val page: Int, val x: Float, val y: Float, val w: Float, val bitmap: Bitmap) : Ann {
    override val color: Int get() = 0
}

enum class Tool { NONE, HIGHLIGHT, UNDERLINE, PEN, TEXT, ERASER }

enum class CompressLevel(val dpi: Int, val quality: Int) {
    HIGH(150, 80), MEDIUM(110, 60), LOW(72, 40)
}

data class PageEdit(val orig: Int, val rotation: Int)

/** aspect = page width / page height. */
fun Ann.hit(p: Offset, aspect: Float): Boolean {
    val pad = 0.012f
    return when (this) {
        is HighlightAnn -> p.x in (l - pad)..(r + pad) && p.y in (t - pad)..(b + pad)
        is UnderlineAnn -> p.x in (l - pad)..(r + pad) && p.y in (t - pad)..(b + pad)
        is PenAnn -> pts.any { hypot(it.x - p.x, (it.y - p.y) / aspect) < 0.025f + width }
        is TextAnn -> {
            val lines = text.split("\n")
            val w = (lines.maxOf { it.length } * size * 0.55f).coerceAtLeast(size)
            val h = lines.size * size * 1.3f / aspect
            p.x in (x - pad)..(x + w + pad) && p.y in (y - pad)..(y + h + pad)
        }
        is StampAnn -> abs(p.x - x) < w
    }
}

fun parseRanges(input: String, pageCount: Int): List<IntRange>? {
    val out = mutableListOf<IntRange>()
    for (part in input.split(",", "،").map { it.trim() }.filter { it.isNotEmpty() }) {
        val bits = part.split("-").map { it.trim() }
        val a = bits[0].toIntOrNull() ?: return null
        val b = if (bits.size == 1) a else (bits.getOrNull(1)?.toIntOrNull() ?: return null)
        if (bits.size > 2 || a < 1 || b < a || b > pageCount) return null
        out += (a - 1)..(b - 1)
    }
    return out.ifEmpty { null }
}

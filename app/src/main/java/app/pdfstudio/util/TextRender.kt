package app.pdfstudio.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.ceil

object TextRender {
    /** Renders text with Android's shaping engine, so Arabic (RTL) text works inside PDFs. */
    fun render(text: String, sizePx: Float, color: Int): Bitmap {
        val tp = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            textSize = sizePx.coerceAtLeast(4f)
            this.color = color
        }
        val widest = text.split("\n").maxOf { Layout.getDesiredWidth(it, tp) }
        val w = (ceil(widest).toInt() + 4).coerceIn(4, 3000)
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, w).build()
        val bmp = Bitmap.createBitmap(w, layout.height.coerceAtLeast(4), Bitmap.Config.ARGB_8888)
        layout.draw(Canvas(bmp))
        return bmp
    }
}

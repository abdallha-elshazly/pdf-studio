package app.pdfstudio.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import kotlin.math.roundToInt

class NeedPasswordException : Exception("password required")
class WrongPasswordException : Exception("wrong password")

class PdfSession(
    val file: File,
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) : Closeable {
    val pageCount: Int = renderer.pageCount
    private val mutex = Mutex()
    var sizes: List<Pair<Float, Float>> = emptyList()
        private set

    suspend fun loadSizes() = withContext(Dispatchers.IO) {
        mutex.withLock {
            sizes = (0 until pageCount).map { i ->
                renderer.openPage(i).use { it.width.toFloat() to it.height.toFloat() }
            }
        }
    }

    suspend fun render(index: Int, widthPx: Int): Bitmap = withContext(Dispatchers.IO) {
        mutex.withLock {
            renderer.openPage(index).use { p ->
                val h = (widthPx * p.height.toFloat() / p.width).roundToInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }
    }

    override fun close() {
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        runCatching { file.delete() }
    }
}

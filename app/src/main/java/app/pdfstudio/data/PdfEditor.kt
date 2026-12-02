package app.pdfstudio.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.pdfstudio.util.TextRender
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Singleton
class PdfEditor @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val storage: Storage,
) {
    private fun load(f: File, password: String? = null): PDDocument =
        PDDocument.load(f, password ?: "", MemoryUsageSetting.setupTempFileOnly())

    private inline fun <T> withDoc(uri: Uri, password: String? = null, block: (PDDocument) -> T): T {
        val f = storage.copyToCache(uri)
        try {
            return load(f, password).use { block(it) }
        } finally {
            f.delete()
        }
    }

    private fun displayName(uri: Uri) = storage.baseName(storage.name(uri))

    // ---------- Merge ----------
    suspend fun merge(uris: List<Uri>, progress: (Float) -> Unit): List<SavedFile> {
        require(uris.size >= 2) { "Choose at least 2 files" }
        val files = mutableListOf<File>()
        val sources = mutableListOf<PDDocument>()
        val dest = PDDocument(MemoryUsageSetting.setupTempFileOnly())
        try {
            uris.forEachIndexed { i, u ->
                val f = storage.copyToCache(u); files += f
                val src = load(f); sources += src
                for (p in src.pages) dest.importPage(p)
                progress((i + 1f) / uris.size)
            }
            val saved = storage.saveCopy(displayName(uris.first()), "_merged") { dest.save(it) }
            return listOf(saved)
        } finally {
            runCatching { dest.close() }
            sources.forEach { runCatching { it.close() } }
            files.forEach { it.delete() }
        }
    }

    // ---------- Split ----------
    suspend fun split(uri: Uri, ranges: List<IntRange>, progress: (Float) -> Unit): List<SavedFile> {
        val f = storage.copyToCache(uri)
        val src = load(f)
        val base = displayName(uri)
        try {
            val out = mutableListOf<SavedFile>()
            ranges.forEachIndexed { i, r ->
                val d = PDDocument(MemoryUsageSetting.setupTempFileOnly())
                try {
                    for (idx in r) d.importPage(src.getPage(idx))
                    val label = if (r.first == r.last) "p${r.first + 1}" else "p${r.first + 1}-${r.last + 1}"
                    out += storage.saveCopy(base, "_$label") { d.save(it) }
                } finally {
                    runCatching { d.close() }
                }
                progress((i + 1f) / ranges.size)
            }
            return out
        } finally {
            runCatching { src.close() }
            f.delete()
        }
    }

    // ---------- Delete / rotate / reorder ----------
    suspend fun editPages(uri: Uri, edits: List<PageEdit>, progress: (Float) -> Unit): List<SavedFile> {
        require(edits.isNotEmpty()) { "No pages left" }
        return withDoc(uri) { doc ->
            val pages = doc.pages.toList()
            val kept = edits.map { pages[it.orig] to it.rotation }
            for (i in doc.numberOfPages - 1 downTo 0) doc.removePage(i)
            kept.forEach { (p, r) ->
                p.rotation = (((p.rotation + r) % 360) + 360) % 360
                doc.addPage(p)
            }
            progress(0.8f)
            listOf(storage.saveCopy(displayName(uri), "_edited") { doc.save(it) })
        }
    }

    // ---------- Compress (rasterize pages as JPEG) ----------
    suspend fun compress(uri: Uri, level: CompressLevel, progress: (Float) -> Unit): List<SavedFile> {
        val f = storage.copyToCache(uri)
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        val out = PDDocument(MemoryUsageSetting.setupTempFileOnly())
        try {
            pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
            val r = try {
                PdfRenderer(pfd)
            } catch (e: SecurityException) {
                throw IllegalStateException("Remove the password first (Tools > Password)")
            }
            renderer = r
            val n = r.pageCount
            for (i in 0 until n) {
                r.openPage(i).use { p ->
                    val wPt = p.width.toFloat()
                    val hPt = p.height.toFloat()
                    val scale = min(level.dpi / 72f, 3000f / max(wPt, hPt))
                    val bw = (wPt * scale).roundToInt().coerceAtLeast(1)
                    val bh = (hPt * scale).roundToInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    val img = JPEGFactory.createFromImage(out, bmp, level.quality / 100f)
                    val page = PDPage(PDRectangle(wPt, hPt))
                    out.addPage(page)
                    PDPageContentStream(out, page).use { cs -> cs.drawImage(img, 0f, 0f, wPt, hPt) }
                    bmp.recycle()
                }
                progress((i + 1f) / n)
            }
            return listOf(storage.saveCopy(displayName(uri), "_compressed") { out.save(it) })
        } finally {
            runCatching { out.close() }
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            f.delete()
        }
    }

    // ---------- Security ----------
    suspend fun addPassword(uri: Uri, password: String, currentPassword: String?): List<SavedFile> {
        require(password.isNotEmpty()) { "Empty password" }
        return withDoc(uri, currentPassword) { doc ->
            val policy = StandardProtectionPolicy(password, password, AccessPermission())
            policy.encryptionKeyLength = 128
            policy.setPreferAES(true)
            doc.protect(policy)
            listOf(storage.saveCopy(displayName(uri), "_protected") { doc.save(it) })
        }
    }

    suspend fun removePassword(uri: Uri, password: String): List<SavedFile> =
        withDoc(uri, password) { doc ->
            doc.isAllSecurityToBeRemoved = true
            listOf(storage.saveCopy(displayName(uri), "_unlocked") { doc.save(it) })
        }

    // ---------- Annotations / signature (flattened into a new copy) ----------
    suspend fun applyAnnotations(src: File, baseName: String, anns: List<Ann>, suffix: String): SavedFile {
        val doc = load(src)
        try {
            for ((pi, list) in anns.groupBy { it.page }) {
                if (pi !in 0 until doc.numberOfPages) continue
                drawOnPage(doc, doc.getPage(pi), list)
            }
            return storage.saveCopy(baseName, suffix) { doc.save(it) }
        } finally {
            runCatching { doc.close() }
        }
    }

    private fun rotMatrix(rot: Int, w: Float, h: Float): Matrix = when (rot) {
        90 -> Matrix(0f, 1f, 1f, 0f, 0f, 0f)
        180 -> Matrix(-1f, 0f, 0f, 1f, w, 0f)
        270 -> Matrix(0f, -1f, -1f, 0f, w, h)
        else -> Matrix(1f, 0f, 0f, -1f, 0f, h)
    }

    private fun drawOnPage(doc: PDDocument, page: PDPage, list: List<Ann>) {
        val box = page.cropBox
        val rot = ((page.rotation % 360) + 360) % 360
        val bw = box.width
        val bh = box.height
        val dw = if (rot == 90 || rot == 270) bh else bw
        val dh = if (rot == 90 || rot == 270) bw else bh
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.transform(Matrix.getTranslateInstance(box.lowerLeftX, box.lowerLeftY))
            cs.transform(rotMatrix(rot, bw, bh))
            for (a in list) {
                val r = Color.red(a.color); val g = Color.green(a.color); val b = Color.blue(a.color)
                when (a) {
                    is HighlightAnn -> {
                        cs.saveGraphicsState()
                        val gs = PDExtendedGraphicsState()
                        gs.setNonStrokingAlphaConstant(0.35f)
                        gs.setBlendMode(BlendMode.MULTIPLY)
                        cs.setGraphicsStateParameters(gs)
                        cs.setNonStrokingColor(r, g, b)
                        cs.addRect(a.l * dw, a.t * dh, (a.r - a.l) * dw, (a.b - a.t) * dh)
                        cs.fill()
                        cs.restoreGraphicsState()
                    }
                    is UnderlineAnn -> {
                        cs.saveGraphicsState()
                        cs.setStrokingColor(r, g, b)
                        cs.setLineWidth(max(1f, 0.0025f * dw))
                        cs.moveTo(a.l * dw, a.b * dh)
                        cs.lineTo(a.r * dw, a.b * dh)
                        cs.stroke()
                        cs.restoreGraphicsState()
                    }
                    is PenAnn -> if (a.pts.isNotEmpty()) {
                        cs.saveGraphicsState()
                        cs.setStrokingColor(r, g, b)
                        cs.setLineWidth(max(0.5f, a.width * dw))
                        cs.setLineCapStyle(1)
                        cs.setLineJoinStyle(1)
                        val first = a.pts.first()
                        cs.moveTo(first.x * dw, first.y * dh)
                        if (a.pts.size == 1) cs.lineTo(first.x * dw + 0.01f, first.y * dh)
                        a.pts.drop(1).forEach { cs.lineTo(it.x * dw, it.y * dh) }
                        cs.stroke()
                        cs.restoreGraphicsState()
                    }
                    is TextAnn -> {
                        val ss = 4f
                        val bmp = TextRender.render(a.text, a.size * dw * ss, a.color)
                        val img = LosslessFactory.createFromImage(doc, bmp)
                        val w = bmp.width / ss
                        val h = bmp.height / ss
                        cs.drawImage(img, a.x * dw, a.y * dh + h, w, -h)
                        bmp.recycle()
                    }
                    is StampAnn -> {
                        val img = LosslessFactory.createFromImage(doc, a.bitmap)
                        val w = a.w * dw
                        val h = w * a.bitmap.height / a.bitmap.width
                        cs.drawImage(img, a.x * dw, a.y * dh + h, w, -h)
                    }
                }
            }
        }
    }
}

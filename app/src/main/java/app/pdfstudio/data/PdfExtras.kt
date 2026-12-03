package app.pdfstudio.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import app.pdfstudio.util.TextRender
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Extra in-viewer tools (milestone 2). Every result is a NEW file; the original is never changed. */
@Singleton
class PdfExtras @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val storage: Storage,
) {
    private inline fun <T> withDoc(uri: Uri, block: (PDDocument) -> T): T {
        val f = storage.copyToCache(uri)
        try {
            return PDDocument.load(f, "", MemoryUsageSetting.setupTempFileOnly()).use { block(it) }
        } finally {
            f.delete()
        }
    }

    private fun base(uri: Uri) = storage.baseName(storage.name(uri))

    /** Page size as displayed (after rotation) and the rotation. */
    private fun displaySize(page: PDPage): Triple<Float, Float, Int> {
        val box = page.cropBox
        val rot = ((page.rotation % 360) + 360) % 360
        val sw = if (rot == 90 || rot == 270) box.height else box.width
        val sh = if (rot == 90 || rot == 270) box.width else box.height
        return Triple(sw, sh, rot)
    }

    /** Maps displayed-page coordinates (origin bottom-left) into unrotated page space. */
    private fun displayToPage(rot: Int, bw: Float, bh: Float): Matrix = when (rot) {
        90 -> Matrix(0f, 1f, -1f, 0f, bw, 0f)
        180 -> Matrix(-1f, 0f, 0f, -1f, bw, bh)
        270 -> Matrix(0f, -1f, 1f, 0f, 0f, bh)
        else -> Matrix()
    }

    /** Draws text (shaped by Android, so Arabic works) centered at (cx, cy) in displayed space. */
    private fun drawStamp(
        doc: PDDocument, page: PDPage, text: String, sizePt: Float, color: Int, alpha: Float,
        cx: Float, cy: Float, angle: Float,
    ) {
        val box = page.cropBox
        val rot = ((page.rotation % 360) + 360) % 360
        val ss = 3f
        val bmp = TextRender.render(text, sizePt * ss, color)
        val img = LosslessFactory.createFromImage(doc, bmp)
        val w = bmp.width / ss
        val h = bmp.height / ss
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.saveGraphicsState()
            val gs = PDExtendedGraphicsState()
            gs.setNonStrokingAlphaConstant(alpha)
            cs.setGraphicsStateParameters(gs)
            cs.transform(Matrix.getTranslateInstance(box.lowerLeftX, box.lowerLeftY))
            cs.transform(displayToPage(rot, box.width, box.height))
            cs.transform(Matrix.getTranslateInstance(cx, cy))
            if (angle != 0f) cs.transform(Matrix.getRotateInstance(Math.toRadians(angle.toDouble()), 0f, 0f))
            cs.drawImage(img, -w / 2f, -h / 2f, w, h)
            cs.restoreGraphicsState()
        }
        bmp.recycle()
    }

    suspend fun watermark(uri: Uri, text: String, progress: (Float) -> Unit): SavedFile {
        require(text.isNotBlank()) { "Empty text" }
        return withDoc(uri) { doc ->
            val n = doc.numberOfPages
            doc.pages.forEachIndexed { i, page ->
                val (dw, dh, _) = displaySize(page)
                val size = min(dw, dh) / 7f
                drawStamp(doc, page, text.trim(), size, 0xFF808080.toInt(), 0.3f, dw / 2f, dh / 2f, 45f)
                progress((i + 1f) / n)
            }
            storage.saveCopy(base(uri), "_watermark") { doc.save(it) }
        }
    }

    suspend fun pageNumbers(uri: Uri, progress: (Float) -> Unit): SavedFile =
        withDoc(uri) { doc ->
            val n = doc.numberOfPages
            doc.pages.forEachIndexed { i, page ->
                val (dw, _, _) = displaySize(page)
                drawStamp(doc, page, "${i + 1} / $n", 11f, 0xFF000000.toInt(), 1f, dw / 2f, 18f, 0f)
                progress((i + 1f) / n)
            }
            storage.saveCopy(base(uri), "_numbered") { doc.save(it) }
        }

    suspend fun appendImages(uri: Uri, images: List<Uri>, progress: (Float) -> Unit): SavedFile =
        withDoc(uri) { doc ->
            images.forEachIndexed { i, u -> addImagePage(doc, u); progress((i + 1f) / images.size) }
            storage.saveCopy(base(uri), "_images") { doc.save(it) }
        }

    private fun addImagePage(doc: PDDocument, u: Uri) {
        val bmp = decode(u)
        addBitmapPage(doc, bmp)
    }

    private fun addBitmapPage(doc: PDDocument, bmp: Bitmap) {
        val img = JPEGFactory.createFromImage(doc, bmp, 0.85f)
        val a4 = PDRectangle.A4
        val landscape = bmp.width > bmp.height
        val pw = if (landscape) a4.height else a4.width
        val ph = if (landscape) a4.width else a4.height
        val s = min(pw / bmp.width, ph / bmp.height)
        val w = bmp.width * s
        val h = bmp.height * s
        val page = PDPage(PDRectangle(pw, ph))
        doc.addPage(page)
        PDPageContentStream(doc, page).use { it.drawImage(img, (pw - w) / 2f, (ph - h) / 2f, w, h) }
        bmp.recycle()
    }

    private fun decode(u: Uri): Bitmap {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(u)!!.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1
        while (max(opts.outWidth, opts.outHeight) / sample > 2600) sample *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
        return ctx.contentResolver.openInputStream(u)!!.use { BitmapFactory.decodeStream(it, null, o2) }
            ?: throw java.io.IOException("Cannot read image")
    }

    /** Saves every page as a JPEG into Downloads/ElshazlyPdf. Returns the file count. */
    suspend fun pagesToImages(uri: Uri, progress: (Float) -> Unit): Int {
        val f = storage.copyToCache(uri)
        var pfd: ParcelFileDescriptor? = null
        var r: PdfRenderer? = null
        try {
            pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
            r = PdfRenderer(pfd)
            val n = r.pageCount
            val name = base(uri)
            for (i in 0 until n) {
                r.openPage(i).use { p ->
                    val scale = min(2f, 2600f / max(p.width, p.height))
                    val bmp = Bitmap.createBitmap((p.width * scale).roundToInt(), (p.height * scale).roundToInt(), Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    saveFile("${name}_page${i + 1}.jpg", "image/jpeg") { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                    bmp.recycle()
                }
                progress((i + 1f) / n)
            }
            return n
        } finally {
            runCatching { r?.close() }
            runCatching { pfd?.close() }
            f.delete()
        }
    }

    /** Saves a text file; returns a shareable content Uri. */
    fun saveText(baseName: String, text: String): Uri =
        saveFile(storage.baseName(baseName) + ".txt", "text/plain") { it.write(text.toByteArray()) }

    private fun saveFile(fileName: String, mime: String, write: (OutputStream) -> Unit): Uri {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ElshazlyPdf")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                ?: throw java.io.IOException("Cannot create output file")
            try {
                ctx.contentResolver.openOutputStream(uri)!!.use(write)
            } catch (e: Throwable) {
                ctx.contentResolver.delete(uri, null, null); throw e
            }
            return uri
        }
        val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "ElshazlyPdf").apply { mkdirs() }
        val f = File(dir, fileName)
        f.outputStream().use(write)
        return androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
    }

    // ---------- Image extraction ----------
    class ImgRef(val page: Int, val name: String, val w: Int, val h: Int, val thumb: Bitmap?) {
        val key get() = "$page:$name"
    }

    private fun scaleDown(b: Bitmap, max: Int): Bitmap {
        val s = max.toFloat() / max(b.width, b.height)
        if (s >= 1f) return b
        return Bitmap.createScaledBitmap(b, (b.width * s).roundToInt().coerceAtLeast(1), (b.height * s).roundToInt().coerceAtLeast(1), true)
    }

    /** Lists embedded images (at least 48 px each side), up to [limit]. */
    suspend fun listImages(uri: Uri, limit: Int = 300, progress: (Float) -> Unit): List<ImgRef> =
        withDoc(uri) { doc ->
            val out = mutableListOf<ImgRef>()
            val n = doc.numberOfPages
            for ((i, page) in doc.pages.withIndex()) {
                val res = page.resources
                if (res != null) {
                    for (name in res.xObjectNames) {
                        if (out.size >= limit) break
                        val x = runCatching { res.getXObject(name) }.getOrNull()
                        if (x is PDImageXObject && x.width >= 48 && x.height >= 48) {
                            val thumb = runCatching { x.image?.let { scaleDown(it, 220) } }.getOrNull()
                            out += ImgRef(i, name.name, x.width, x.height, thumb)
                        }
                    }
                }
                progress((i + 1f) / n)
            }
            out
        }

    private fun <T> forSelected(doc: PDDocument, keys: List<String>, block: (Int, Bitmap) -> T): List<T> =
        keys.mapNotNull { key ->
            val pg = key.substringBefore(":").toInt()
            val name = key.substringAfter(":")
            val res = doc.getPage(pg).resources
            val x = res?.getXObject(com.tom_roush.pdfbox.cos.COSName.getPDFName(name)) as? PDImageXObject
            val bmp = x?.image
            if (bmp == null) null else block(pg, bmp)
        }

    /** Saves each selected image as its own PNG. Returns the count. */
    suspend fun saveImages(uri: Uri, keys: List<String>): Int = withDoc(uri) { doc ->
        val name = base(uri)
        var c = 0
        forSelected(doc, keys) { pg, bmp ->
            c++
            saveFile("${name}_p${pg + 1}_img$c.png", "image/png") { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        c
    }

    /** Collects the selected images (in selection order) into one new PDF, one image per page. */
    suspend fun imagesToNewPdf(uri: Uri, keys: List<String>): SavedFile {
        val name = base(uri)
        val src = storage.copyToCache(uri)
        val out = PDDocument(MemoryUsageSetting.setupTempFileOnly())
        try {
            PDDocument.load(src, "", MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                forSelected(doc, keys) { _, bmp -> addBitmapPage(out, bmp) }
            }
            require(out.numberOfPages > 0) { "No images" }
            return storage.saveCopy(name, "_images") { out.save(it) }
        } finally {
            runCatching { out.close() }
            src.delete()
        }
    }

    // ---------- Images inside a page: list / move / resize / remove / add ----------
    class PageImg(val n: Int, val name: String, val x: Float, val y: Float, val w: Float, val h: Float, val thumb: Bitmap?, val editable: Boolean)
    class ImgOp(val n: Int, val kind: Kind, val dx: Float = 0f, val dy: Float = 0f, val scale: Float = 1f) {
        enum class Kind { MOVE, SCALE, REMOVE }
    }

    private class Found(val doIdx: Int, val cmIdx: Int, val name: COSName)

    private fun scan(doc: PDDocument, page: PDPage): Pair<MutableList<Any>, List<Found>> {
        val tokens = PDFStreamParser(page).apply { parse() }.tokens.toMutableList<Any>()
        val res = page.resources
        val out = mutableListOf<Found>()
        val stack = ArrayDeque<Int>()
        var lastCm = -1
        for ((i, t) in tokens.withIndex()) {
            if (t !is Operator) continue
            when (t.name) {
                "q" -> { stack.addLast(lastCm); lastCm = -1 }
                "Q" -> { lastCm = if (stack.isEmpty()) -1 else stack.removeLast() }
                "cm" -> lastCm = i
                "Do" -> {
                    val nm = tokens.getOrNull(i - 1) as? COSName ?: continue
                    val x = runCatching { res?.getXObject(nm) }.getOrNull()
                    if (x is PDImageXObject) out += Found(i, lastCm, nm)
                }
            }
        }
        return tokens to out
    }

    private fun num(tokens: List<Any>, i: Int): Float = (tokens[i] as? COSNumber)?.floatValue() ?: 0f

    suspend fun listPageImages(uri: Uri, pageIdx: Int): List<PageImg> = withDoc(uri) { doc ->
        val page = doc.getPage(pageIdx)
        val (tokens, found) = scan(doc, page)
        found.mapIndexed { n, f ->
            val ok = f.cmIdx >= 6 && num(tokens, f.cmIdx - 6) != 0f && num(tokens, f.cmIdx - 5) == 0f && num(tokens, f.cmIdx - 4) == 0f
            val x = page.resources.getXObject(f.name) as PDImageXObject
            val thumb = runCatching { x.image?.let { scaleDown(it, 160) } }.getOrNull()
            if (ok) PageImg(n, f.name.name, num(tokens, f.cmIdx - 2), num(tokens, f.cmIdx - 1), num(tokens, f.cmIdx - 6), num(tokens, f.cmIdx - 3), thumb, true)
            else PageImg(n, f.name.name, 0f, 0f, 0f, 0f, thumb, false)
        }
    }

    suspend fun applyImageOps(uri: Uri, pageIdx: Int, ops: List<ImgOp>): SavedFile = withDoc(uri) { doc ->
        val page = doc.getPage(pageIdx)
        val (tokens, found) = scan(doc, page)
        val removeAt = mutableSetOf<Int>()
        for (op in ops) {
            val f = found.getOrNull(op.n) ?: continue
            when (op.kind) {
                ImgOp.Kind.REMOVE -> { removeAt += f.doIdx; removeAt += f.doIdx - 1 }
                else -> {
                    val c = f.cmIdx
                    if (c < 6) continue
                    // operands are tokens[c-6..c-1] = a b c d e f
                    val ia = c - 6; val id = c - 3; val ie = c - 2; val iff = c - 1
                    val A = num(tokens, ia); val D = num(tokens, id); val E = num(tokens, ie); val F = num(tokens, iff)
                    if (op.kind == ImgOp.Kind.MOVE) {
                        tokens[ie] = COSFloat(E + op.dx); tokens[iff] = COSFloat(F + op.dy)
                    } else {
                        val nw = A * op.scale; val nh = D * op.scale
                        tokens[ia] = COSFloat(nw); tokens[id] = COSFloat(nh)
                        tokens[ie] = COSFloat(E - (nw - A) / 2f); tokens[iff] = COSFloat(F - (nh - D) / 2f)
                    }
                }
            }
        }
        for (i in removeAt.sortedDescending()) tokens.removeAt(i)
        val stream = PDStream(doc)
        stream.createOutputStream(com.tom_roush.pdfbox.cos.COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(tokens) }
        page.setContents(stream)
        storage.saveCopy(base(uri), "_images_edited") { doc.save(it) }
    }

    /** Adds an image at the center of a page (about half the page width). Move/resize it afterwards with the image editor. */
    suspend fun addImageToPage(uri: Uri, pageIdx: Int, image: Uri): SavedFile = withDoc(uri) { doc ->
        val page = doc.getPage(pageIdx)
        val bmp = decode(image)
        val img = LosslessFactory.createFromImage(doc, bmp)
        val (dw, dh, _) = displaySize(page)
        val w = min(dw * 0.5f, dh * 0.5f * bmp.width / bmp.height)
        val h = w * bmp.height / bmp.width
        val box = page.cropBox
        val rot = ((page.rotation % 360) + 360) % 360
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.transform(Matrix.getTranslateInstance(box.lowerLeftX, box.lowerLeftY))
            cs.transform(displayToPage(rot, box.width, box.height))
            cs.drawImage(img, (dw - w) / 2f, (dh - h) / 2f, w, h)
        }
        bmp.recycle()
        storage.saveCopy(base(uri), "_image_added") { doc.save(it) }
    }

    // ---------- Form filling ----------
    class FormField(val name: String, val kind: String, val value: String, val options: List<String>)

    suspend fun listFields(uri: Uri): List<FormField> = withDoc(uri) { doc ->
        val form = doc.documentCatalog.acroForm ?: return@withDoc emptyList()
        val out = mutableListOf<FormField>()
        for (f in form.fieldTree) {
            when (f) {
                is PDTextField -> out += FormField(f.fullyQualifiedName, "text", f.value ?: "", emptyList())
                is PDCheckBox -> out += FormField(f.fullyQualifiedName, "check", if (f.isChecked) "1" else "0", emptyList())
                is PDRadioButton -> out += FormField(f.fullyQualifiedName, "choice", f.value ?: "", f.exportValues.toList())
                is PDChoice -> out += FormField(f.fullyQualifiedName, "choice", f.value.firstOrNull() ?: "", f.options.toList())
            }
        }
        out
    }

    suspend fun fillForm(uri: Uri, values: Map<String, String>): SavedFile = withDoc(uri) { doc ->
        val form = doc.documentCatalog.acroForm ?: throw IllegalStateException("No form")
        form.setNeedAppearances(true)
        for ((k, v) in values) {
            val f = form.getField(k) ?: continue
            when (f) {
                is PDCheckBox -> if (v == "1") f.check() else f.unCheck()
                is PDTextField -> f.value = v
                is PDRadioButton -> if (v.isNotEmpty()) f.value = v
                is PDChoice -> if (v.isNotEmpty()) f.setValue(v)
            }
        }
        storage.saveCopy(base(uri), "_filled") { doc.save(it) }
    }
}

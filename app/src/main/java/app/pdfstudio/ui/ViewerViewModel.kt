package app.pdfstudio.ui

import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pdfstudio.R
import app.pdfstudio.data.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface LoadState {
    data object Loading : LoadState
    data class NeedPassword(val wrong: Boolean) : LoadState
    data class Error(val msg: String) : LoadState
    data object Ready : LoadState
}

@HiltViewModel
class ViewerViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val repo: PdfRepository,
    private val storage: Storage,
    private val editor: PdfEditor,
    private val extras: PdfExtras,
    private val dao: FileDao,
    private val settings: SettingsRepository,
) : ViewModel() {
    val uriString: String = Routes.dec(savedState.get<String>("u") ?: "")
    private val uri: Uri = Uri.parse(uriString)

    var load by mutableStateOf<LoadState>(LoadState.Loading)
    var session: PdfSession? = null
    var displayName by mutableStateOf("")
    var initialPage = 0
    var night by mutableStateOf(settings.night)
    var message by mutableStateOf<Msg?>(null)
    var saving by mutableStateOf(false)

    // annotations
    var annotations by mutableStateOf<List<Ann>>(emptyList())
    private val undoStack = ArrayDeque<List<Ann>>()
    private val redoStack = ArrayDeque<List<Ann>>()
    var canUndo by mutableStateOf(false)
    var canRedo by mutableStateOf(false)
    var tool by mutableStateOf(Tool.NONE)
    var color by mutableStateOf(0xFFFFEB3B.toInt())
    var textRequest by mutableStateOf<Triple<Int, Float, Float>?>(null)
    private var eraseSnapshot = false

    // search
    var searching by mutableStateOf(false)
    var searchProgress by mutableStateOf(0f)
    var hits by mutableStateOf<List<SearchHit>?>(null)
    private var texts: List<String>? = null

    private val cache = object : LruCache<String, Bitmap>(96 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    init {
        open(null)
    }

    fun open(password: String?) {
        load = LoadState.Loading
        viewModelScope.launch {
            try {
                val s = repo.open(uri, password)
                session = s
                displayName = storage.name(uri)
                val rec = dao.getRecent(uriString)
                initialPage = (rec?.lastPage ?: 0).coerceIn(0, (s.pageCount - 1).coerceAtLeast(0))
                dao.upsertRecent(
                    RecentFile(uriString, displayName, initialPage, s.pageCount, System.currentTimeMillis(), storage.size(uri))
                )
                load = LoadState.Ready
            } catch (e: NeedPasswordException) {
                load = LoadState.NeedPassword(false)
            } catch (e: WrongPasswordException) {
                load = LoadState.NeedPassword(true)
            } catch (e: Throwable) {
                load = LoadState.Error(
                    if (e is java.io.IOException || e is SecurityException) "file_unavailable" else (e.message ?: "error")
                )
            }
        }
    }

    suspend fun page(index: Int, widthPx: Int): Bitmap? {
        val key = "$index@$widthPx"
        cache.get(key)?.let { return it }
        val s = session ?: return null
        return runCatching { s.render(index, widthPx) }.getOrNull()?.also { cache.put(key, it) }
    }

    fun savePage(index: Int) {
        val s = session ?: return
        viewModelScope.launch {
            dao.upsertRecent(
                RecentFile(uriString, displayName, index, s.pageCount, System.currentTimeMillis(), storage.size(uri))
            )
        }
    }

    fun toggleNight() {
        night = !night
        settings.night = night
    }

    // ----- annotation editing -----
    private fun commit(new: List<Ann>) {
        undoStack.addLast(annotations)
        redoStack.clear()
        annotations = new
        refreshUndo()
    }

    private fun refreshUndo() {
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
    }

    fun add(a: Ann) = commit(annotations + a)

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(annotations)
        annotations = prev
        refreshUndo()
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(annotations)
        annotations = next
        refreshUndo()
    }

    fun beginErase() {
        eraseSnapshot = false
    }

    fun eraseAt(page: Int, p: Offset, aspect: Float) {
        val keep = annotations.filterNot { it.page == page && it.hit(p, aspect) }
        if (keep.size != annotations.size) {
            if (!eraseSnapshot) {
                undoStack.addLast(annotations); redoStack.clear(); eraseSnapshot = true
            }
            annotations = keep
            refreshUndo()
        }
    }

    fun requestText(page: Int, x: Float, y: Float) {
        textRequest = Triple(page, x, y)
    }

    fun addText(text: String) {
        val r = textRequest ?: return
        textRequest = null
        if (text.isNotBlank()) add(TextAnn(r.first, r.second, r.third, text.trim(), color, 0.045f))
    }

    fun saveCopy() {
        val s = session ?: return
        if (annotations.isEmpty() || saving) return
        saving = true
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    editor.applyAnnotations(s.file, displayName, annotations, "_annotated")
                }
                message = Msg(R.string.saved_to, saved.name)
            } catch (e: Throwable) {
                message = Msg(R.string.error_generic, e.message ?: e.javaClass.simpleName)
            } finally {
                saving = false
            }
        }
    }

    // ----- search -----
    fun search(q: String) {
        val s = session ?: return
        if (searching) return
        viewModelScope.launch {
            searching = true
            try {
                if (texts == null) {
                    texts = repo.extractText(s) { searchProgress = it }
                }
                hits = repo.search(texts!!, q)
            } catch (e: Throwable) {
                message = Msg(R.string.error_generic, e.message ?: "")
            } finally {
                searching = false
            }
        }
    }


    // ----- in-viewer tools (milestone 2) -----
    var toolBusy by mutableStateOf(false)
    var toolProgress by mutableStateOf(0f)
    var shareText by mutableStateOf<Uri?>(null)
    val pages: Int get() = session?.pageCount ?: 0

    private fun runTool(block: suspend ((Float) -> Unit) -> String) {
        if (toolBusy) return
        viewModelScope.launch {
            toolBusy = true; toolProgress = 0f
            try {
                val name = withContext(Dispatchers.IO) { block { toolProgress = it } }
                message = Msg(R.string.saved_to, name)
            } catch (e: Throwable) {
                message = Msg(R.string.error_generic, e.message ?: e.javaClass.simpleName)
            } finally {
                toolBusy = false
            }
        }
    }

    fun deletePage(index: Int) = runTool { p ->
        val n = pages
        if (n < 2) throw IllegalStateException("Cannot delete the only page")
        editor.editPages(uri, (0 until n).filter { it != index }.map { PageEdit(it, 0) }, p).first().name
    }
    fun rotatePage(index: Int) = runTool { p ->
        editor.editPages(uri, (0 until pages).map { PageEdit(it, if (it == index) 90 else 0) }, p).first().name
    }
    fun extractRange(text: String) = runTool { p ->
        val r = parseRanges(text, pages) ?: throw IllegalArgumentException("Invalid range")
        editor.split(uri, r, p).joinToString { it.name }
    }
    fun appendPdf(other: Uri) = runTool { p -> editor.merge(listOf(uri, other), p).first().name }
    fun insertImages(list: List<Uri>) = runTool { p -> extras.appendImages(uri, list, p).name }
    fun watermark(text: String) = runTool { p -> extras.watermark(uri, text, p).name }
    fun pageNumbers() = runTool { p -> extras.pageNumbers(uri, p).name }
    fun compressDoc(level: CompressLevel) = runTool { p -> editor.compress(uri, level, p).first().name }
    fun protect(pw: String) = runTool { _ -> editor.addPassword(uri, pw, null).first().name }
    fun pagesToImages() = runTool { p -> "${extras.pagesToImages(uri, p)} JPG, Downloads/ElshazlyPdf" }
    fun exportText() {
        val s = session ?: return
        if (toolBusy) return
        viewModelScope.launch {
            toolBusy = true; toolProgress = 0f
            try {
                val pagesText = texts ?: repo.extractText(s) { toolProgress = it }.also { texts = it }
                val all = pagesText.joinToString("\n\n") { it.trim() }.trim()
                if (all.isBlank()) message = Msg(R.string.no_text)
                else {
                    val u = withContext(Dispatchers.IO) { extras.saveText(displayName, all) }
                    shareText = u
                    message = Msg(R.string.saved_to, "Downloads/ElshazlyPdf")
                }
            } catch (e: Throwable) {
                message = Msg(R.string.error_generic, e.message ?: "")
            } finally { toolBusy = false }
        }
    }

    // ----- image extraction -----
    var imgPicker by mutableStateOf(false)
    var imgList by mutableStateOf<List<PdfExtras.ImgRef>?>(null)
    var imgSelected by mutableStateOf<List<String>>(emptyList())
    fun openImagePicker() {
        imgPicker = true; imgSelected = emptyList()
        if (imgList != null || toolBusy) return
        viewModelScope.launch {
            toolBusy = true; toolProgress = 0f
            try { imgList = withContext(Dispatchers.IO) { extras.listImages(uri) { toolProgress = it } } }
            catch (e: Throwable) { message = Msg(R.string.error_generic, e.message ?: ""); imgPicker = false }
            finally { toolBusy = false }
        }
    }
    fun toggleImage(key: String) {
        imgSelected = if (key in imgSelected) imgSelected - key else imgSelected + key
    }
    fun saveSelectedImages() = runTool { _ -> "${extras.saveImages(uri, imgSelected)} PNG, Downloads/ElshazlyPdf" }
    fun selectedToPdf() = runTool { _ -> extras.imagesToNewPdf(uri, imgSelected).name }

    // ----- images inside a page -----
    var pageImgDialog by mutableStateOf<Int?>(null)
    var pageImgs by mutableStateOf<List<PdfExtras.PageImg>>(emptyList())
    var imgOps by mutableStateOf<List<PdfExtras.ImgOp>>(emptyList())
    var imgSel by mutableStateOf(0)
    fun openPageImages(page: Int) {
        if (toolBusy) return
        viewModelScope.launch {
            toolBusy = true; toolProgress = 0f
            try {
                pageImgs = withContext(Dispatchers.IO) { extras.listPageImages(uri, page) }
                imgOps = emptyList(); imgSel = 0
                if (pageImgs.isEmpty()) message = Msg(R.string.no_images) else pageImgDialog = page
            } catch (e: Throwable) { message = Msg(R.string.error_generic, e.message ?: "") }
            finally { toolBusy = false }
        }
    }
    fun queueOp(op: PdfExtras.ImgOp) { imgOps = imgOps + op }
    fun savePageImageEdits() {
        val pg = pageImgDialog ?: return
        val ops = imgOps
        pageImgDialog = null
        runTool { _ -> extras.applyImageOps(uri, pg, ops).name }
    }
    fun addImageOnPage(page: Int, img: Uri) = runTool { _ -> extras.addImageToPage(uri, page, img).name }

    // ----- form fill -----
    var formFields by mutableStateOf<List<PdfExtras.FormField>?>(null)
    var formValues by mutableStateOf<Map<String, String>>(emptyMap())
    fun openForm() {
        if (toolBusy) return
        viewModelScope.launch {
            toolBusy = true; toolProgress = 0f
            try {
                val l = withContext(Dispatchers.IO) { extras.listFields(uri) }
                if (l.isEmpty()) message = Msg(R.string.no_form) else { formValues = l.associate { it.name to it.value }; formFields = l }
            } catch (e: Throwable) { message = Msg(R.string.error_generic, e.message ?: "") }
            finally { toolBusy = false }
        }
    }
    fun setField(name: String, v: String) { formValues = formValues + (name to v) }
    fun saveForm() { formFields = null; val v = formValues; runTool { _ -> extras.fillForm(uri, v).name } }

    override fun onCleared() {
        session?.close()
        cache.evictAll()
    }
}

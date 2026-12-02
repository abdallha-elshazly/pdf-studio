package app.pdfstudio.ui

import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.getValue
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

    override fun onCleared() {
        session?.close()
        cache.evictAll()
    }
}

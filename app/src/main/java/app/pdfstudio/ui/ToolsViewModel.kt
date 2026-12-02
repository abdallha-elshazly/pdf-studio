package app.pdfstudio.ui

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pdfstudio.data.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** One instance per tool screen: holds progress, results and errors for that screen. */
@HiltViewModel
class ToolsViewModel @Inject constructor(
    val editor: PdfEditor,
    val repo: PdfRepository,
    val storage: Storage,
) : ViewModel() {
    var busy by mutableStateOf(false)
    var progress by mutableFloatStateOf(0f)
    var results by mutableStateOf<List<SavedFile>>(emptyList())
    var error by mutableStateOf<String?>(null)

    var pickedName by mutableStateOf<String?>(null)
    var pickedSize by mutableStateOf(0L)
    var pageCount by mutableStateOf(0)

    fun run(block: suspend ((Float) -> Unit) -> List<SavedFile>) {
        if (busy) return
        viewModelScope.launch {
            busy = true; error = null; results = emptyList(); progress = 0f
            try {
                results = withContext(Dispatchers.IO) { block { progress = it } }
            } catch (e: Throwable) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                busy = false
            }
        }
    }

    fun onPicked(uri: Uri) {
        pickedName = storage.name(uri)
        pickedSize = storage.size(uri)
        results = emptyList(); error = null
        viewModelScope.launch {
            pageCount = runCatching { repo.pageCount(uri) }.getOrDefault(0)
        }
    }
}


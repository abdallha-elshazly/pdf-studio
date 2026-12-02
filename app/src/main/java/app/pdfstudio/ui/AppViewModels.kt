package app.pdfstudio.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pdfstudio.data.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LibraryViewModel @Inject constructor(private val dao: FileDao) : ViewModel() {
    val recent: StateFlow<List<RecentFile>> =
        dao.recent().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val saved: StateFlow<List<SavedFile>> =
        dao.saved().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun removeRecent(uri: String) = viewModelScope.launch { dao.deleteRecent(uri) }
    fun clearRecent() = viewModelScope.launch { dao.clearRecent() }
    fun removeSaved(uri: String) = viewModelScope.launch { dao.deleteSaved(uri) }
}

@HiltViewModel
class SettingsViewModel @Inject constructor(val settings: SettingsRepository) : ViewModel()


package app.pdfstudio.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pdfstudio.R
import app.pdfstudio.data.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolScaffold(title: Int, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(title)) }, navigationIcon = { BackButton(onBack) }) }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
fun ToolStatus(vm: ToolsViewModel, openViewer: (String) -> Unit) {
    val ctx = LocalContext.current
    if (vm.busy) {
        Column {
            Text(stringResource(R.string.working))
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
        }
    }
    vm.error?.let { Text(stringResource(R.string.error_generic, it), color = MaterialTheme.colorScheme.error) }
    vm.results.forEach { f ->
        Card(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.saved_to, f.name), Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp))
            SavedRow(f, { openViewer(f.uri) }, { sharePdf(ctx, Uri.parse(f.uri)) })
        }
    }
}

@Composable
private fun PickedInfo(vm: ToolsViewModel) {
    Text(vm.pickedName ?: stringResource(R.string.no_file), style = MaterialTheme.typography.titleSmall)
    if (vm.pickedName != null) {
        Text(
            stringResource(R.string.file_size, formatSize(vm.pickedSize)) +
                if (vm.pageCount > 0) "  ·  " + stringResource(R.string.pages_count, vm.pageCount) else ""
        )
    }
}

// ---------------- Merge ----------------
@Composable
fun MergeScreen(onBack: () -> Unit, openViewer: (String) -> Unit, vm: ToolsViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    val files = remember { mutableStateListOf<Uri>() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { takePersistable(ctx, it); files += it }
    }
    ToolScaffold(R.string.tool_merge, onBack) {
        OutlinedButton(onClick = { picker.launch(arrayOf("application/pdf")) }) {
            Icon(Icons.Filled.Add, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.pick_files))
        }
        files.forEachIndexed { i, u ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}. " + vm.storage.name(u), Modifier.weight(1f), maxLines = 1)
                    IconButton(onClick = { if (i > 0) { files.add(i - 1, files.removeAt(i)) } }, enabled = i > 0) {
                        Icon(Icons.Filled.ArrowUpward, stringResource(R.string.move_up))
                    }
                    IconButton(onClick = { if (i < files.lastIndex) { files.add(i + 1, files.removeAt(i)) } }, enabled = i < files.lastIndex) {
                        Icon(Icons.Filled.ArrowDownward, stringResource(R.string.move_down))
                    }
                    IconButton(onClick = { files.removeAt(i) }) { Icon(Icons.Filled.Close, stringResource(R.string.remove)) }
                }
            }
        }
        Button(onClick = { val l = files.toList(); vm.run { p -> vm.editor.merge(l, p) } }, enabled = files.size >= 2 && !vm.busy) {
            Text(stringResource(R.string.merge_action))
        }
        ToolStatus(vm, openViewer)
    }
}

// ---------------- Split ----------------
@Composable
fun SplitScreen(onBack: () -> Unit, openViewer: (String) -> Unit, vm: ToolsViewModel = hiltViewModel()) {
    var uri by remember { mutableStateOf<Uri?>(null) }
    var ranges by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    val pick = rememberPdfPicker { uri = it; vm.onPicked(it) }
    ToolScaffold(R.string.tool_split, onBack) {
        OutlinedButton(onClick = pick) { Text(stringResource(R.string.pick_file)) }
        PickedInfo(vm)
        OutlinedTextField(
            ranges, { ranges = it; invalid = false }, modifier = Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(R.string.split_ranges_hint)) }, isError = invalid,
            supportingText = { if (invalid) Text(stringResource(R.string.invalid_range)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii)
        )
        Button(
            onClick = {
                val parsed = parseRanges(ranges, vm.pageCount)
                if (parsed == null) invalid = true else uri?.let { u -> vm.run { p -> vm.editor.split(u, parsed, p) } }
            },
            enabled = uri != null && vm.pageCount > 0 && ranges.isNotBlank() && !vm.busy
        ) { Text(stringResource(R.string.split_action)) }
        ToolStatus(vm, openViewer)
    }
}

// ---------------- Compress ----------------
@Composable
fun CompressScreen(onBack: () -> Unit, openViewer: (String) -> Unit, vm: ToolsViewModel = hiltViewModel()) {
    var uri by remember { mutableStateOf<Uri?>(null) }
    var level by remember { mutableStateOf(CompressLevel.MEDIUM) }
    val pick = rememberPdfPicker { uri = it; vm.onPicked(it) }
    ToolScaffold(R.string.tool_compress, onBack) {
        OutlinedButton(onClick = pick) { Text(stringResource(R.string.pick_file)) }
        PickedInfo(vm)
        listOf(
            CompressLevel.HIGH to R.string.level_high,
            CompressLevel.MEDIUM to R.string.level_medium,
            CompressLevel.LOW to R.string.level_low
        ).forEach { (l, label) ->
            Row(
                Modifier.fillMaxWidth().selectable(level == l, onClick = { level = l }, role = Role.RadioButton).padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) { RadioButton(level == l, null); Spacer(Modifier.width(12.dp)); Text(stringResource(label)) }
        }
        Text(stringResource(R.string.compress_note), style = MaterialTheme.typography.bodySmall)
        Button(onClick = { uri?.let { u -> vm.run { p -> vm.editor.compress(u, level, p) } } }, enabled = uri != null && !vm.busy) {
            Text(stringResource(R.string.compress_action))
        }
        vm.results.firstOrNull()?.let {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.size_before, formatSize(vm.pickedSize)))
                    Text(stringResource(R.string.size_after, formatSize(it.sizeBytes)))
                    if (vm.pickedSize > 0) {
                        val pct = 100 - (it.sizeBytes * 100 / vm.pickedSize)
                        Text("${if (pct >= 0) "-" else "+"}${kotlin.math.abs(pct)}%", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
        ToolStatus(vm, openViewer)
    }
}

// ---------------- Password ----------------
@Composable
fun PasswordScreen(onBack: () -> Unit, openViewer: (String) -> Unit, vm: ToolsViewModel = hiltViewModel()) {
    var uri by remember { mutableStateOf<Uri?>(null) }
    var pw by remember { mutableStateOf("") }
    var removeMode by remember { mutableStateOf(false) }
    val pick = rememberPdfPicker { uri = it; vm.onPicked(it) }
    ToolScaffold(R.string.tool_password, onBack) {
        OutlinedButton(onClick = pick) { Text(stringResource(R.string.pick_file)) }
        PickedInfo(vm)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!removeMode, { removeMode = false }, { Text(stringResource(R.string.password_add)) })
            FilterChip(removeMode, { removeMode = true }, { Text(stringResource(R.string.password_remove)) })
        }
        OutlinedTextField(
            pw, { pw = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.password)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
        )
        Button(
            onClick = {
                val u = uri ?: return@Button
                if (removeMode) vm.run { _ -> vm.editor.removePassword(u, pw) }
                else vm.run { _ -> vm.editor.addPassword(u, pw, null) }
            },
            enabled = uri != null && pw.isNotEmpty() && !vm.busy
        ) { Text(stringResource(if (removeMode) R.string.password_remove else R.string.password_add)) }
        ToolStatus(vm, openViewer)
    }
}

// ---------------- Organize pages ----------------
@HiltViewModel
class PagesViewModel @Inject constructor(
    private val repo: PdfRepository,
    private val editor: PdfEditor,
    private val storage: Storage,
) : ViewModel() {
    var uri by mutableStateOf<Uri?>(null)
    var name by mutableStateOf<String?>(null)
    var session by mutableStateOf<PdfSession?>(null)
    val pages = mutableStateListOf<PageEdit>()
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var result by mutableStateOf<SavedFile?>(null)

    fun load(u: Uri) {
        viewModelScope.launch {
            error = null; result = null
            runCatching { repo.open(u, null) }.onSuccess {
                session?.close()
                session = it; uri = u; name = storage.name(u)
                pages.clear(); pages.addAll((0 until it.pageCount).map { i -> PageEdit(i, 0) })
            }.onFailure { error = it.message ?: "error" }
        }
    }

    fun save() {
        val u = uri ?: return
        val list = pages.toList()
        viewModelScope.launch {
            busy = true; error = null
            try {
                result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { editor.editPages(u, list) { }.first() }
            } catch (e: Throwable) {
                error = e.message ?: e.javaClass.simpleName
            } finally { busy = false }
        }
    }

    suspend fun thumb(i: Int) = runCatching { session?.render(i, 260) }.getOrNull()
    override fun onCleared() { session?.close() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PagesScreen(onBack: () -> Unit, openViewer: (String) -> Unit, vm: PagesViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    val pick = rememberPdfPicker { vm.load(it) }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.tool_pages)) }, navigationIcon = { BackButton(onBack) })
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = pick) { Text(stringResource(R.string.pick_file)) }
                Button(onClick = { vm.save() }, enabled = vm.pages.isNotEmpty() && !vm.busy) { Text(stringResource(R.string.apply_save)) }
                if (vm.busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            vm.error?.let { Text(stringResource(R.string.error_generic, it), color = MaterialTheme.colorScheme.error) }
            vm.result?.let { f ->
                Card(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.saved_to, f.name), Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp))
                    SavedRow(f, { openViewer(f.uri) }, { sharePdf(ctx, Uri.parse(f.uri)) })
                }
            }
            LazyVerticalGrid(GridCells.Fixed(2), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(vm.pages, key = { _, e -> e.orig }) { idx, e ->
                    val bmp by produceState<android.graphics.Bitmap?>(null, e.orig, vm.session) { value = vm.thumb(e.orig) }
                    Card {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.fillMaxWidth().height(170.dp).padding(8.dp), Alignment.Center) {
                                bmp?.let {
                                    Image(it.asImageBitmap(), null, Modifier.fillMaxSize().rotate(e.rotation.toFloat()).border(1.dp, Color.LightGray), contentScale = ContentScale.Fit)
                                } ?: CircularProgressIndicator()
                            }
                            Text("${idx + 1}", style = MaterialTheme.typography.labelMedium)
                            Row {
                                IconButton(onClick = { if (idx > 0) vm.pages.add(idx - 1, vm.pages.removeAt(idx)) }, enabled = idx > 0) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.move_earlier))
                                }
                                IconButton(onClick = { vm.pages[idx] = e.copy(rotation = (e.rotation + 90) % 360) }) {
                                    Icon(Icons.Filled.RotateRight, stringResource(R.string.rotate))
                                }
                                IconButton(onClick = { vm.pages.removeAt(idx) }) { Icon(Icons.Filled.Delete, stringResource(R.string.delete)) }
                                IconButton(onClick = { if (idx < vm.pages.lastIndex) vm.pages.add(idx + 1, vm.pages.removeAt(idx)) }, enabled = idx < vm.pages.lastIndex) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.move_later))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

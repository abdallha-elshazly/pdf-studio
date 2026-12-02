package app.pdfstudio.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import app.pdfstudio.R
import app.pdfstudio.data.RecentFile
import app.pdfstudio.data.SavedFile
import app.pdfstudio.data.formatSize

@Composable
fun MainScreen(openViewer: (String) -> Unit, openTool: (String) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Filled.Home, null) }, label = { Text(stringResource(R.string.tab_home)) })
                NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Filled.Build, null) }, label = { Text(stringResource(R.string.tab_tools)) })
                NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Filled.Folder, null) }, label = { Text(stringResource(R.string.tab_files)) })
                NavigationBarItem(tab == 3, { tab = 3 }, { Icon(Icons.Filled.Settings, null) }, label = { Text(stringResource(R.string.tab_settings)) })
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> HomeTab(openViewer)
                1 -> ToolsTab(openTool)
                2 -> FilesTab(openViewer)
                else -> SettingsTab()
            }
        }
    }
}

@Composable
fun rememberPdfPicker(onPicked: (android.net.Uri) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            takePersistable(ctx, uri)
            onPicked(uri)
        }
    }
    return { launcher.launch(arrayOf("application/pdf")) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeTab(openViewer: (String) -> Unit, vm: LibraryViewModel = hiltViewModel()) {
    val recent by vm.recent.collectAsState()
    val pick = rememberPdfPicker { openViewer(it.toString()) }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(stringResource(R.string.app_name)) })
        Button(
            onClick = pick,
            modifier = Modifier.padding(16.dp).fillMaxWidth().height(56.dp)
        ) {
            Icon(Icons.Filled.PictureAsPdf, null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.open_pdf))
        }
        Text(
            stringResource(R.string.recent_files),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        if (recent.isEmpty()) {
            Text(stringResource(R.string.no_recent), modifier = Modifier.padding(16.dp))
        } else {
            LazyColumn {
                items(recent, key = { it.uri }) { r -> RecentRow(r, { openViewer(r.uri) }, { vm.removeRecent(r.uri) }) }
            }
        }
    }
}

@Composable
private fun RecentRow(r: RecentFile, onClick: () -> Unit, onRemove: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = { Icon(Icons.Filled.PictureAsPdf, null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text(r.name, maxLines = 1) },
        supportingContent = {
            Text(stringResource(R.string.page_x_of_y, r.lastPage + 1, r.pageCount.coerceAtLeast(1)) + "  ·  " + formatSize(r.sizeBytes))
        },
        trailingContent = {
            IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, stringResource(R.string.remove)) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsTab(openTool: (String) -> Unit) {
    val items = listOf(
        Triple(Routes.MERGE, Icons.Filled.CallMerge, R.string.tool_merge),
        Triple(Routes.SPLIT, Icons.Filled.CallSplit, R.string.tool_split),
        Triple(Routes.PAGES, Icons.Filled.ViewModule, R.string.tool_pages),
        Triple(Routes.COMPRESS, Icons.Filled.Compress, R.string.tool_compress),
        Triple(Routes.SIGN, Icons.Filled.Draw, R.string.tool_sign),
        Triple(Routes.PASSWORD, Icons.Filled.Lock, R.string.tool_password),
    )
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(stringResource(R.string.tab_tools)) })
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items) { (route, icon, label) ->
                ElevatedCard(Modifier.fillMaxWidth().clickable { openTool(route) }) {
                    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(16.dp))
                        Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesTab(openViewer: (String) -> Unit, vm: LibraryViewModel = hiltViewModel()) {
    val saved by vm.saved.collectAsState()
    val ctx = LocalContext.current
    val pick = rememberPdfPicker { openViewer(it.toString()) }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.files_saved)) },
            actions = { IconButton(onClick = pick) { Icon(Icons.Filled.FolderOpen, stringResource(R.string.open_pdf)) } }
        )
        if (saved.isEmpty()) {
            Text(stringResource(R.string.no_saved), modifier = Modifier.padding(16.dp))
        } else {
            LazyColumn {
                items(saved, key = { it.uri }) { f -> SavedRow(f, { openViewer(f.uri) }, { sharePdf(ctx, android.net.Uri.parse(f.uri)) }, { vm.removeSaved(f.uri) }) }
            }
        }
    }
}

@Composable
fun SavedRow(f: SavedFile, onOpen: () -> Unit, onShare: () -> Unit, onRemove: (() -> Unit)? = null) {
    ListItem(
        modifier = Modifier.clickable(onClick = onOpen),
        leadingContent = { Icon(Icons.Filled.PictureAsPdf, null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text(f.name, maxLines = 1) },
        supportingContent = { Text(formatSize(f.sizeBytes)) },
        trailingContent = {
            Row {
                IconButton(onClick = onShare) { Icon(Icons.Filled.Share, stringResource(R.string.share)) }
                if (onRemove != null) IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, stringResource(R.string.remove)) }
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsTab(vm: SettingsViewModel = hiltViewModel(), lib: LibraryViewModel = hiltViewModel()) {
    val theme by vm.settings.theme.collectAsState()
    var lang by remember { mutableStateOf(vm.settings.language()) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopAppBar(title = { Text(stringResource(R.string.tab_settings)) })
        SectionTitle(R.string.settings_theme)
        Column(Modifier.selectableGroup()) {
            RadioRow(R.string.theme_system, theme == 0) { vm.settings.setTheme(0) }
            RadioRow(R.string.theme_light, theme == 1) { vm.settings.setTheme(1) }
            RadioRow(R.string.theme_dark, theme == 2) { vm.settings.setTheme(2) }
        }
        SectionTitle(R.string.settings_language)
        Column(Modifier.selectableGroup()) {
            RadioRow(R.string.lang_system, lang == "") { lang = ""; vm.settings.setLanguage("") }
            RadioRow(R.string.lang_en, lang == "en") { lang = "en"; vm.settings.setLanguage("en") }
            RadioRow(R.string.lang_ar, lang == "ar") { lang = "ar"; vm.settings.setLanguage("ar") }
        }
        OutlinedButton(onClick = { lib.clearRecent() }, modifier = Modifier.padding(16.dp)) {
            Text(stringResource(R.string.settings_clear_recent))
        }
        Text(stringResource(R.string.settings_about), modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SectionTitle(id: Int) {
    Text(stringResource(id), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

@Composable
private fun RadioRow(label: Int, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, onClick = onClick, role = Role.RadioButton).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected, null)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(label))
    }
}

package app.pdfstudio.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import app.pdfstudio.data.PdfExtras
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.pdfstudio.R
import app.pdfstudio.data.CompressLevel

private enum class Ask { NONE, RANGE, WATERMARK, PASSWORD, COMPRESS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerToolsSheet(vm: ViewerViewModel, currentPage: Int, onDismiss: () -> Unit) {
    var ask by remember { mutableStateOf(Ask.NONE) }
    val appendPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) { takePersistable(LocalCtx.value, u); onDismiss(); vm.appendPdf(u) }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { l ->
        if (l.isNotEmpty()) { onDismiss(); vm.insertImages(l) }
    }
    val addPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { u ->
        if (u != null) { onDismiss(); vm.addImageOnPage(currentPage, u) }
    }
    val ctx = LocalContext.current
    LocalCtx.value = ctx

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Header(R.string.vt_pages)
            Item(R.string.delete_page) { onDismiss(); vm.deletePage(currentPage) }
            Item(R.string.rotate_page) { onDismiss(); vm.rotatePage(currentPage) }
            Item(R.string.extract_pages) { ask = Ask.RANGE }
            Item(R.string.insert_images) { imagePicker.launch("image/*") }
            Item(R.string.merge_append) { appendPicker.launch(arrayOf("application/pdf")) }
            Header(R.string.vt_edit)
            Item(R.string.edit_page_images) { onDismiss(); vm.openPageImages(currentPage) }
            Item(R.string.add_image_here) { addPicker.launch("image/*") }
            Item(R.string.fill_form) { onDismiss(); vm.openForm() }
            Item(R.string.watermark) { ask = Ask.WATERMARK }
            Item(R.string.page_numbers) { onDismiss(); vm.pageNumbers() }
            Header(R.string.vt_output)
            Item(R.string.compress_this) { ask = Ask.COMPRESS }
            Item(R.string.protect_this) { ask = Ask.PASSWORD }
            Item(R.string.export_text) { onDismiss(); vm.exportText() }
            Item(R.string.extract_images) { onDismiss(); vm.openImagePicker() }
            Item(R.string.pages_to_images) { onDismiss(); vm.pagesToImages() }
        }
    }

    when (ask) {
        Ask.RANGE -> TextAsk(R.string.extract_pages, R.string.split_ranges_hint, false, { ask = Ask.NONE }) { onDismiss(); vm.extractRange(it) }
        Ask.WATERMARK -> TextAsk(R.string.watermark, R.string.watermark_text, false, { ask = Ask.NONE }) { onDismiss(); vm.watermark(it) }
        Ask.PASSWORD -> TextAsk(R.string.protect_this, R.string.password, true, { ask = Ask.NONE }) { onDismiss(); vm.protect(it) }
        Ask.COMPRESS -> AlertDialog(
            onDismissRequest = { ask = Ask.NONE },
            title = { Text(stringResource(R.string.compress_this)) },
            text = {
                Column {
                    listOf(CompressLevel.HIGH to R.string.level_high, CompressLevel.MEDIUM to R.string.level_medium, CompressLevel.LOW to R.string.level_low)
                        .forEach { (lv, label) ->
                            Text(stringResource(label), Modifier.fillMaxWidth().clickable { onDismiss(); vm.compressDoc(lv) }.padding(vertical = 14.dp))
                        }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton({ ask = Ask.NONE }) { Text(stringResource(R.string.cancel)) } }
        )
        Ask.NONE -> {}
    }

    val share = vm.shareText
    if (share != null) {
        LaunchedEffect(share) {
            vm.shareText = null
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_STREAM, share)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(i, null))
        }
    }
}

private object LocalCtx { var value: android.content.Context? = null }
private fun takePersistable(c: android.content.Context?, u: android.net.Uri) { if (c != null) app.pdfstudio.ui.takePersistable(c, u) }

@Composable
private fun Header(id: Int) {
    Text(stringResource(id), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
}

@Composable
private fun Item(id: Int, onClick: () -> Unit) {
    Text(stringResource(id), Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp))
}

@Composable
private fun TextAsk(title: Int, hint: Int, secret: Boolean, onCancel: () -> Unit, onOk: (String) -> Unit) {
    var t by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(title)) },
        text = {
            OutlinedTextField(
                t, { t = it }, singleLine = true, label = { Text(stringResource(hint)) },
                visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text),
            )
        },
        confirmButton = { TextButton({ onOk(t) }, enabled = t.isNotBlank()) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
fun BusyDialog(progress: Float) {
    AlertDialog(
        onDismissRequest = {},
        confirmButton = {},
        title = { Text(stringResource(R.string.working)) },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (progress > 0f) LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImagePickerDialog(vm: ViewerViewModel) {
    val list = vm.imgList ?: return
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { vm.imgPicker = false },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = { Text(stringResource(R.string.extract_images)) },
                    navigationIcon = { TextButton({ vm.imgPicker = false }) { Text(stringResource(R.string.cancel)) } },
                    actions = { Text(stringResource(R.string.selected_n, vm.imgSelected.size), Modifier.padding(end = 16.dp)) }
                )
                if (list.isEmpty()) {
                    Text(stringResource(R.string.no_images), Modifier.padding(24.dp))
                } else androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                    androidx.compose.foundation.lazy.grid.GridCells.Adaptive(110.dp),
                    Modifier.weight(1f), contentPadding = PaddingValues(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(list.size, key = { list[it].key }) { i ->
                        val im = list[i]
                        val idx = vm.imgSelected.indexOf(im.key)
                        Box(
                            Modifier.aspectRatio(1f).clickable { vm.toggleImage(im.key) }
                                .then(if (idx >= 0) Modifier.border(3.dp, MaterialTheme.colorScheme.primary) else Modifier),
                        ) {
                            im.thumb?.let {
                                androidx.compose.foundation.Image(
                                    it.asImageBitmap(), null, Modifier.fillMaxSize(),
                                    contentScale = androidx.compose.ui.layout.ContentScale.Fit
                                )
                            }
                            Text("p${im.page + 1}", Modifier.align(Alignment.BottomStart).background(Color(0x99000000)).padding(horizontal = 4.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
                            if (idx >= 0) Text("${idx + 1}", Modifier.align(Alignment.TopEnd).background(MaterialTheme.colorScheme.primary).padding(horizontal = 6.dp), color = MaterialTheme.colorScheme.onPrimary)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ vm.imgPicker = false; vm.selectedToPdf() }, Modifier.weight(1f), enabled = vm.imgSelected.isNotEmpty()) { Text(stringResource(R.string.images_to_pdf)) }
                    OutlinedButton({ vm.imgPicker = false; vm.saveSelectedImages() }, Modifier.weight(1f), enabled = vm.imgSelected.isNotEmpty()) { Text(stringResource(R.string.save_separately)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageImagesDialog(vm: ViewerViewModel) {
    val list = vm.pageImgs
    val sel = list.getOrNull(vm.imgSel)
    val step = 15f
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { vm.pageImgDialog = null },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                TopAppBar(
                    title = { Text(stringResource(R.string.edit_page_images)) },
                    navigationIcon = { TextButton({ vm.pageImgDialog = null }) { Text(stringResource(R.string.cancel)) } },
                    actions = { Text(stringResource(R.string.pending_n, vm.imgOps.size), Modifier.padding(end = 16.dp)) }
                )
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    list.forEachIndexed { i, im ->
                        Box(
                            Modifier.size(110.dp).clickable { vm.imgSel = i }
                                .then(if (i == vm.imgSel) Modifier.border(3.dp, MaterialTheme.colorScheme.primary) else Modifier)
                        ) {
                            im.thumb?.let { androidx.compose.foundation.Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
                            Text("${i + 1}", Modifier.align(Alignment.TopEnd).background(Color(0x99000000)).padding(horizontal = 6.dp), color = Color.White)
                        }
                    }
                }
                if (sel != null && !sel.editable) Text(stringResource(R.string.img_not_editable), Modifier.padding(16.dp))
                if (sel != null && sel.editable) {
                    Text(stringResource(R.string.move_hint), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                        OutlinedButton({ vm.queueOp(PdfExtras.ImgOp(sel.n, PdfExtras.ImgOp.Kind.MOVE, dx = -step)) }) { Text("←") }
                        OutlinedButton({ vm.queueOp(PdfExtras.ImgOp(sel.n, PdfExtras.ImgOp.Kind.MOVE, dy = step)) }) { Text("↑") }
                        OutlinedButton({ vm.queueOp(PdfExtras.ImgOp(sel.n, PdfExtras.ImgOp.Kind.MOVE, dy = -step)) }) { Text("↓") }
                        OutlinedButton({ vm.queueOp(PdfExtras.ImgOp(sel.n, PdfExtras.ImgOp.Kind.MOVE, dx = step)) }) { Text("→") }
                    }
                    Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                        OutlinedButton({ vm.queueOp(PdfExtras.ImgOp(sel.n, PdfExtras.ImgOp.Kind.SCALE, scale = 0.9f)) }) { Text("−") }
                        OutlinedButton({ vm.queueOp(PdfExtras.ImgOp(sel.n, PdfExtras.ImgOp.Kind.SCALE, scale = 1.1f)) }) { Text("+") }
                    }
                }
                if (sel != null) OutlinedButton(
                    { vm.queueOp(PdfExtras.ImgOp(sel.n, PdfExtras.ImgOp.Kind.REMOVE)) },
                    Modifier.padding(horizontal = 16.dp)
                ) { Text(stringResource(R.string.remove_image)) }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ vm.imgOps = emptyList() }, Modifier.weight(1f), enabled = vm.imgOps.isNotEmpty()) { Text(stringResource(R.string.undo)) }
                    Button({ vm.savePageImageEdits() }, Modifier.weight(1f), enabled = vm.imgOps.isNotEmpty()) { Text(stringResource(R.string.save_copy)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FormDialog(vm: ViewerViewModel) {
    val fields = vm.formFields ?: return
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { vm.formFields = null },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = { Text(stringResource(R.string.fill_form)) },
                    navigationIcon = { TextButton({ vm.formFields = null }) { Text(stringResource(R.string.cancel)) } },
                    actions = { TextButton({ vm.saveForm() }) { Text(stringResource(R.string.save_copy)) } }
                )
                androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(fields.size) { i ->
                        val f = fields[i]
                        val v = vm.formValues[f.name] ?: ""
                        when (f.kind) {
                            "check" -> Row(Modifier.fillMaxWidth().clickable { vm.setField(f.name, if (v == "1") "0" else "1") }, verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(v == "1", { vm.setField(f.name, if (it) "1" else "0") }); Text(f.name)
                            }
                            "choice" -> {
                                var open by remember { mutableStateOf(false) }
                                Column {
                                    Text(f.name, style = MaterialTheme.typography.labelMedium)
                                    OutlinedButton({ open = true }) { Text(v.ifBlank { "—" }) }
                                    DropdownMenu(open, { open = false }) {
                                        f.options.forEach { o -> DropdownMenuItem(text = { Text(o) }, onClick = { vm.setField(f.name, o); open = false }) }
                                    }
                                }
                            }
                            else -> OutlinedTextField(v, { vm.setField(f.name, it) }, label = { Text(f.name) }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}

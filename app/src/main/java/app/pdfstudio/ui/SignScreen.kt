package app.pdfstudio.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Image as ImageIcon
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pdfstudio.R
import app.pdfstudio.data.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.min

@HiltViewModel
class SignViewModel @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val repo: PdfRepository,
    private val editor: PdfEditor,
    private val storage: Storage,
) : ViewModel() {
    private val dir get() = File(ctx.filesDir, "signatures").apply { mkdirs() }
    var session by mutableStateOf<PdfSession?>(null)
    var uri by mutableStateOf<Uri?>(null)
    var name by mutableStateOf("")
    var page by mutableIntStateOf(0)
    var pageBmp by mutableStateOf<Bitmap?>(null)
    var signatures by mutableStateOf<List<File>>(emptyList())
    var selected by mutableStateOf<Bitmap?>(null)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var result by mutableStateOf<SavedFile?>(null)

    // placement (normalized)
    var px by mutableFloatStateOf(0.3f)
    var py by mutableFloatStateOf(0.7f)
    var pw by mutableFloatStateOf(0.35f)

    init { refreshSignatures() }

    fun refreshSignatures() {
        signatures = dir.listFiles { f -> f.extension == "png" }?.sortedByDescending { it.lastModified() } ?: emptyList()
    }

    fun openPdf(u: Uri) {
        viewModelScope.launch {
            error = null; result = null
            runCatching { repo.open(u, null) }.onSuccess {
                session?.close(); session = it; uri = u; name = storage.name(u); page = 0; loadPage()
            }.onFailure { error = it.message ?: "error" }
        }
    }

    fun loadPage() {
        val s = session ?: return
        viewModelScope.launch { pageBmp = runCatching { s.render(page, 1000) }.getOrNull() }
    }

    fun goto(p: Int) {
        val s = session ?: return
        page = p.coerceIn(0, s.pageCount - 1); loadPage()
    }

    fun select(f: File) { selected = BitmapFactory.decodeFile(f.absolutePath); resetPlacement() }

    private fun resetPlacement() { px = 0.3f; py = 0.7f; pw = 0.35f }

    fun saveSignature(bmp: Bitmap) {
        val scaled = if (bmp.width > 900) Bitmap.createScaledBitmap(bmp, 900, bmp.height * 900 / bmp.width, true) else bmp
        File(dir, "sig_${System.currentTimeMillis()}.png").outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
        refreshSignatures()
        selected = scaled; resetPlacement()
    }

    fun importImage(u: Uri, removeWhite: Boolean) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    ctx.contentResolver.openInputStream(u)!!.use { BitmapFactory.decodeStream(it, null, opts) }
                    var sample = 1
                    while (opts.outWidth / sample > 1400) sample *= 2
                    val o2 = BitmapFactory.Options().apply { inSampleSize = sample; inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
                    val bmp = ctx.contentResolver.openInputStream(u)!!.use { BitmapFactory.decodeStream(it, null, o2)!! }
                    if (removeWhite) {
                        val px = IntArray(bmp.width * bmp.height)
                        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                        for (i in px.indices) {
                            val c = px[i]
                            val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
                            val m = min(r, min(g, b))
                            if (m > 225) px[i] = 0
                            else if (m > 170) px[i] = (c and 0x00FFFFFF) or (((225 - m) * 255 / 55).coerceIn(0, 255) shl 24)
                        }
                        bmp.setPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                    }
                    bmp
                }
            }.onSuccess { saveSignature(it) }.onFailure { error = it.message ?: "error" }
        }
    }

    fun apply() {
        val s = session ?: return
        val sig = selected ?: return
        busy = true; error = null
        viewModelScope.launch {
            try {
                val ann = StampAnn(page, px, py, pw, sig)
                result = withContext(Dispatchers.IO) { editor.applyAnnotations(s.file, name, listOf(ann), "_signed") }
            } catch (e: Throwable) {
                error = e.message ?: e.javaClass.simpleName
            } finally { busy = false }
        }
    }

    override fun onCleared() { session?.close() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignScreen(onBack: () -> Unit, openViewer: (String) -> Unit, vm: SignViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    val pick = rememberPdfPicker { vm.openPdf(it) }
    var showDraw by remember { mutableStateOf(false) }
    var removeBg by remember { mutableStateOf(true) }
    val imgPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { u -> if (u != null) vm.importImage(u, removeBg) }

    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.tool_sign)) }, navigationIcon = { BackButton(onBack) }) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = pick) { Text(stringResource(R.string.pick_file)) }
            if (vm.name.isNotEmpty()) Text(vm.name, style = MaterialTheme.typography.titleSmall)

            Text(stringResource(R.string.sign_choose), style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { showDraw = true }) { Icon(Icons.Filled.Draw, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.sign_draw)) }
                OutlinedButton(onClick = { imgPicker.launch("image/*") }) { Icon(Icons.Filled.ImageIcon, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.sign_import)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(removeBg, { removeBg = it }); Text(stringResource(R.string.sign_remove_bg))
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(vm.signatures, key = { it.name }) { f ->
                    val bmp = remember(f.name) { BitmapFactory.decodeFile(f.absolutePath) }
                    Box(Modifier.size(110.dp, 60.dp).background(Color.White).border(1.dp, Color.Gray).clickable { vm.select(f) }, Alignment.Center) {
                        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().padding(4.dp)) }
                    }
                }
            }

            val pageBmp = vm.pageBmp
            val sig = vm.selected
            if (pageBmp != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(onClick = { vm.goto(vm.page - 1) }, enabled = vm.page > 0) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null) }
                    Text(stringResource(R.string.page_x_of_y, vm.page + 1, vm.session?.pageCount ?: 1))
                    IconButton(onClick = { vm.goto(vm.page + 1) }, enabled = vm.page < (vm.session?.pageCount ?: 1) - 1) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) }
                }
                if (sig != null) Text(stringResource(R.string.sign_place), style = MaterialTheme.typography.bodySmall)
                var boxW by remember { mutableIntStateOf(1) }
                var boxH by remember { mutableIntStateOf(1) }
                val density = LocalDensity.current
                Box(
                    Modifier.fillMaxWidth().aspectRatio(pageBmp.width.toFloat() / pageBmp.height)
                        .border(1.dp, Color.Gray)
                        .onSizeChanged { boxW = it.width.coerceAtLeast(1); boxH = it.height.coerceAtLeast(1) }
                ) {
                    Image(pageBmp.asImageBitmap(), null, Modifier.fillMaxSize())
                    if (sig != null) {
                        val wDp = with(density) { (vm.pw * boxW).toDp() }
                        val hDp = wDp * sig.height / sig.width
                        Image(
                            sig.asImageBitmap(), null,
                            Modifier
                                .offset(with(density) { (vm.px * boxW).toDp() }, with(density) { (vm.py * boxH).toDp() })
                                .size(wDp, hDp)
                                .border(1.dp, MaterialTheme.colorScheme.primary)
                                .pointerInput(boxW, boxH) {
                                    detectTransformGestures { _, pan, zoom, _ ->
                                        vm.px = (vm.px + pan.x / boxW).coerceIn(0f, 1f - 0.05f)
                                        vm.py = (vm.py + pan.y / boxH).coerceIn(0f, 1f - 0.03f)
                                        vm.pw = (vm.pw * zoom).coerceIn(0.05f, 0.95f)
                                    }
                                }
                        )
                    }
                }
                Button(onClick = { vm.apply() }, enabled = sig != null && !vm.busy) { Text(stringResource(R.string.sign_apply)) }
            }
            if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            vm.error?.let { Text(stringResource(R.string.error_generic, it), color = MaterialTheme.colorScheme.error) }
            vm.result?.let { f ->
                Card(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.saved_to, f.name), Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp))
                    SavedRow(f, { openViewer(f.uri) }, { sharePdf(ctx, Uri.parse(f.uri)) })
                }
            }
        }
    }
    if (showDraw) DrawDialog({ showDraw = false }) { vm.saveSignature(it); showDraw = false }
}

@Composable
private fun DrawDialog(onDismiss: () -> Unit, onUse: (Bitmap) -> Unit) {
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sign_draw)) },
        text = {
            Canvas(
                Modifier.fillMaxWidth().height(180.dp).background(Color.White).border(1.dp, Color.Gray)
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { current = listOf(it) },
                            onDrag = { c, _ -> current = current + c.position },
                            onDragEnd = { strokes += listOf(current); current = emptyList() }
                        )
                    }
            ) {
                (strokes.toList() + listOf(current)).forEach { s ->
                    if (s.size > 1) {
                        val path = Path()
                        s.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
                        drawPath(path, Color(0xFF1A237E), style = Stroke(6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { toBitmap(strokes.toList())?.let(onUse) }, enabled = strokes.isNotEmpty()) { Text(stringResource(R.string.sign_use)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { strokes.clear(); current = emptyList() }) { Text(stringResource(R.string.sign_clear)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        }
    )
}

private fun toBitmap(strokes: List<List<Offset>>): Bitmap? {
    val all = strokes.flatten()
    if (all.isEmpty()) return null
    val pad = 10f
    val minX = all.minOf { it.x } - pad; val minY = all.minOf { it.y } - pad
    val w = (all.maxOf { it.x } + pad - minX).toInt().coerceAtLeast(20)
    val h = (all.maxOf { it.y } + pad - minY).toInt().coerceAtLeast(20)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1A237E.toInt(); style = Paint.Style.STROKE; strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    strokes.forEach { s ->
        val p = android.graphics.Path()
        s.forEachIndexed { i, o -> if (i == 0) p.moveTo(o.x - minX, o.y - minY) else p.lineTo(o.x - minX, o.y - minY) }
        c.drawPath(p, paint)
    }
    return bmp
}

package app.pdfstudio.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import app.pdfstudio.R
import app.pdfstudio.data.*
import app.pdfstudio.util.TextRender
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val invertFilter = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        )
    )
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(onBack: () -> Unit, vm: ViewerViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm.message) {
        vm.message?.let {
            snack.showSnackbar(ctx.getString(it.id, it.arg))
            vm.message = null
        }
    }
    when (val s = vm.load) {
        LoadState.Loading -> Scaffold { Box(Modifier.padding(it).fillMaxSize(), Alignment.Center) { CircularProgressIndicator() } }
        is LoadState.Error -> Scaffold(topBar = { TopAppBar(title = {}, navigationIcon = { BackButton(onBack) }) }) {
            val text = if (s.msg == "file_unavailable") stringResource(R.string.file_unavailable) else stringResource(R.string.error_generic, s.msg)
            Box(Modifier.padding(it).fillMaxSize().padding(24.dp), Alignment.Center) { Text(text) }
        }
        is LoadState.NeedPassword -> PasswordPrompt(s.wrong, onBack) { vm.open(it) }
        LoadState.Ready -> ViewerContent(vm, onBack, snack)
    }
}

@Composable
fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PasswordPrompt(wrong: Boolean, onBack: () -> Unit, onSubmit: (String) -> Unit) {
    var pw by remember { mutableStateOf("") }
    Scaffold(topBar = { TopAppBar(title = {}, navigationIcon = { BackButton(onBack) }) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text(stringResource(R.string.enter_password), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                pw, { pw = it }, singleLine = true, label = { Text(stringResource(R.string.password)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                isError = wrong,
                supportingText = { if (wrong) Text(stringResource(R.string.wrong_password)) },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = { onSubmit(pw) }, enabled = pw.isNotEmpty()) { Text(stringResource(R.string.ok)) }
        }
    }
}

private val palette = listOf(0xFFFFEB3B, 0xFF4CAF50, 0xFFFF4081, 0xFF2196F3, 0xFFF44336, 0xFF000000).map { it.toInt() }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ViewerContent(vm: ViewerViewModel, onBack: () -> Unit, snack: SnackbarHostState) {
    val session = vm.session!!
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState(vm.initialPage)
    var scale by remember { mutableFloatStateOf(1f) }
    var offX by remember { mutableFloatStateOf(0f) }
    var boxW by remember { mutableFloatStateOf(1f) }
    var annotating by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var showJump by remember { mutableStateOf(false) }
    var showThumbs by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var showTools by remember { mutableStateOf(false) }
    val current by remember { derivedStateOf { listState.firstVisibleItemIndex } }
    val widthPx = remember { (ctx.resources.displayMetrics.widthPixels * 1.6f).toInt() }

    LaunchedEffect(current) {
        delay(500)
        vm.savePage(current)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                navigationIcon = { BackButton(onBack) },
                title = {
                    Column {
                        Text(vm.displayName, maxLines = 1, style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.page_x_of_y, current + 1, session.pageCount),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showSearch = true }) { Icon(Icons.Filled.Search, stringResource(R.string.search)) }
                    IconButton(onClick = {
                        annotating = !annotating
                        if (!annotating) vm.tool = Tool.NONE
                    }) {
                        Icon(Icons.Filled.Edit, stringResource(R.string.annotate),
                            tint = if (annotating) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.go_to_page)) }, onClick = { menu = false; showJump = true })
                            DropdownMenuItem(text = { Text(stringResource(R.string.thumbnails)) }, onClick = { menu = false; showThumbs = true })
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.night_mode)) },
                                trailingIcon = { Checkbox(vm.night, null) },
                                onClick = { vm.toggleNight() }
                            )
                            DropdownMenuItem(text = { Text(stringResource(R.string.vtools)) }, onClick = { menu = false; showTools = true })
                            DropdownMenuItem(text = { Text(stringResource(R.string.reset_zoom)) }, onClick = { menu = false; scale = 1f; offX = 0f })
                        }
                    }
                }
            )
        },
        bottomBar = { if (annotating) AnnotationBar(vm) }
    ) { pad ->
        Box(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .background(if (vm.night) Color.Black else Color(0xFF9E9E9E))
                .onSizeChanged { boxW = it.width.toFloat().coerceAtLeast(1f) }
                .zoomPan(
                    scale = { scale },
                    allowSingle = { vm.tool == Tool.NONE },
                    onTransform = { zoom, pan ->
                        scale = (scale * zoom).coerceIn(1f, 5f)
                        val maxX = boxW * (scale - 1f) / 2f
                        offX = if (scale <= 1f) 0f else (offX + pan.x).coerceIn(-maxX, maxX)
                        listState.dispatchRawDelta(-pan.y / scale)
                    }
                )
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale; scaleY = scale; translationX = offX
                    },
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                items(session.pageCount, key = { it }) { i ->
                    val (w, h) = session.sizes.getOrElse(i) { 595f to 842f }
                    PageItem(vm, i, w / h, widthPx)
                }
            }
        }
    }

    if (showTools) ViewerToolsSheet(vm, current) { showTools = false }
    if (vm.toolBusy) BusyDialog(vm.toolProgress)
    if (vm.imgPicker && vm.imgList != null) ImagePickerDialog(vm)
    if (vm.pageImgDialog != null) PageImagesDialog(vm)
    if (vm.formFields != null) FormDialog(vm)
    if (showJump) JumpDialog(session.pageCount, { showJump = false }) { p ->
        showJump = false
        scope.launch { listState.scrollToItem(p - 1) }
    }
    if (showThumbs) ModalBottomSheet(onDismissRequest = { showThumbs = false }) {
        LazyRow(contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(session.pageCount) { i ->
                val bmp by produceState<Bitmap?>(null, i) { value = vm.page(i, 240) }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clickable { showThumbs = false; scope.launch { listState.scrollToItem(i) } }
                ) {
                    Box(Modifier.width(110.dp).height(150.dp).background(Color.White).border(1.dp, Color.Gray), Alignment.Center) {
                        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), colorFilter = if (vm.night) invertFilter else null) }
                    }
                    Text("${i + 1}", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    if (showSearch) SearchSheet(vm, { showSearch = false }) { p ->
        showSearch = false
        scope.launch { listState.scrollToItem(p) }
    }
    vm.textRequest?.let { TextDialog({ vm.textRequest = null }) { vm.addText(it) } }
}

@Composable
private fun JumpDialog(count: Int, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var t by remember { mutableStateOf("") }
    val n = t.toIntOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.go_to_page)) },
        text = {
            OutlinedTextField(
                t, { t = it.filter(Char::isDigit) }, singleLine = true,
                label = { Text(stringResource(R.string.page_number) + " (1-$count)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
        },
        confirmButton = { TextButton(onClick = { n?.let { onGo(it.coerceIn(1, count)) } }, enabled = n != null) { Text(stringResource(R.string.go)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
private fun TextDialog(onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var t by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.enter_text)) },
        text = { OutlinedTextField(t, { t = it }, modifier = Modifier.fillMaxWidth(), minLines = 2) },
        confirmButton = { TextButton(onClick = { onOk(t) }) { Text(stringResource(R.string.add)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchSheet(vm: ViewerViewModel, onDismiss: () -> Unit, onJump: (Int) -> Unit) {
    var q by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).heightIn(min = 300.dp)) {
            OutlinedTextField(
                q, { q = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.search_hint)) },
                trailingIcon = { IconButton(onClick = { vm.search(q) }) { Icon(Icons.Filled.Search, null) } },
                keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { vm.search(q) })
            )
            if (vm.searching) LinearProgressIndicator(progress = { vm.searchProgress }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            val hits = vm.hits
            if (hits != null && !vm.searching) {
                if (hits.isEmpty()) Text(stringResource(R.string.no_results), Modifier.padding(16.dp))
                LazyColumn {
                    items(hits) { h ->
                        ListItem(
                            modifier = Modifier.clickable { onJump(h.page) },
                            headlineContent = { Text(stringResource(R.string.page_short, h.page + 1)) },
                            supportingContent = { Text(h.snippet, maxLines = 2) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AnnotationBar(vm: ViewerViewModel) {
    Surface(tonalElevation = 3.dp) {
        Column {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ToolButton(Icons.Filled.BorderColor, R.string.tool_highlight, vm.tool == Tool.HIGHLIGHT) { vm.tool = Tool.HIGHLIGHT }
                ToolButton(Icons.Filled.FormatUnderlined, R.string.tool_underline, vm.tool == Tool.UNDERLINE) { vm.tool = Tool.UNDERLINE }
                ToolButton(Icons.Filled.Brush, R.string.tool_pen, vm.tool == Tool.PEN) { vm.tool = Tool.PEN }
                ToolButton(Icons.Filled.TextFields, R.string.tool_text, vm.tool == Tool.TEXT) { vm.tool = Tool.TEXT }
                ToolButton(Icons.Filled.AutoFixNormal, R.string.tool_eraser, vm.tool == Tool.ERASER) { vm.tool = Tool.ERASER }
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = { vm.undo() }, enabled = vm.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.undo)) }
                IconButton(onClick = { vm.redo() }, enabled = vm.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, stringResource(R.string.redo)) }
                IconButton(onClick = { vm.saveCopy() }, enabled = vm.annotations.isNotEmpty() && !vm.saving) {
                    if (vm.saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Filled.Save, stringResource(R.string.save_copy))
                }
            }
            Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                palette.forEach { c ->
                    Box(
                        Modifier.size(28.dp).clip(CircleShape).background(Color(c))
                            .border(if (vm.color == c) 3.dp else 1.dp, if (vm.color == c) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape)
                            .clickable { vm.color = c }
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, selected: Boolean, onClick: () -> Unit) {
    FilledIconToggleButton(checked = selected, onCheckedChange = { onClick() }) { Icon(icon, stringResource(label)) }
}

@Composable
private fun PageItem(vm: ViewerViewModel, index: Int, aspect: Float, widthPx: Int) {
    val bmp by produceState<Bitmap?>(null, index) { value = vm.page(index, widthPx) }
    Box(Modifier.fillMaxWidth().aspectRatio(aspect).background(Color.White)) {
        bmp?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), colorFilter = if (vm.night) invertFilter else null)
        } ?: Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        AnnotationLayer(vm, index, aspect)
    }
}

@Composable
private fun AnnotationLayer(vm: ViewerViewModel, page: Int, aspect: Float) {
    val anns = vm.annotations.filter { it.page == page }
    var cur by remember { mutableStateOf<Ann?>(null) }
    var wPx by remember { mutableIntStateOf(0) }
    val texts = anns.filterIsInstance<TextAnn>()
    val textBitmaps = remember(texts, wPx) {
        if (wPx == 0) emptyMap() else texts.associateWith { TextRender.render(it.text, it.size * wPx, it.color).asImageBitmap() }
    }
    val tool = vm.tool
    val mod = Modifier.fillMaxSize().onSizeChanged { wPx = it.width }.let { m ->
        when (tool) {
            Tool.NONE -> m
            Tool.TEXT -> m.pointerInput(tool) {
                detectTapGestures { vm.requestText(page, it.x / size.width, it.y / size.height) }
            }
            Tool.ERASER -> m.pointerInput(tool) {
                detectTapGestures {
                    vm.beginErase(); vm.eraseAt(page, Offset(it.x / size.width, it.y / size.height), aspect)
                }
            }.pointerInput(tool) {
                detectDragGestures(
                    onDragStart = { vm.beginErase() },
                    onDrag = { c, _ -> vm.eraseAt(page, Offset(c.position.x / size.width, c.position.y / size.height), aspect) }
                )
            }
            Tool.HIGHLIGHT, Tool.UNDERLINE -> m.pointerInput(tool, vm.color) {
                var start = Offset.Zero
                var end = Offset.Zero
                fun rect(): Ann {
                    val l = min(start.x, end.x) / size.width; val r = max(start.x, end.x) / size.width
                    val t = min(start.y, end.y) / size.height; val b = max(start.y, end.y) / size.height
                    return if (tool == Tool.HIGHLIGHT) HighlightAnn(page, l, t, r, b, vm.color)
                    else UnderlineAnn(page, l, t, r, b, vm.color)
                }
                detectDragGestures(
                    onDragStart = { start = it; end = it; cur = rect() },
                    onDrag = { c, _ -> end = c.position; cur = rect() },
                    onDragEnd = {
                        val a = cur
                        cur = null
                        if (a != null && abs(end.x - start.x) + abs(end.y - start.y) > 12f) vm.add(a)
                    },
                    onDragCancel = { cur = null }
                )
            }
            Tool.PEN -> m.pointerInput(tool, vm.color) {
                val pts = mutableListOf<Offset>()
                fun norm(o: Offset) = Offset(o.x / size.width, o.y / size.height)
                detectDragGestures(
                    onDragStart = { pts.clear(); pts += norm(it); cur = PenAnn(page, pts.toList(), vm.color, 0.004f) },
                    onDrag = { c, _ -> pts += norm(c.position); cur = PenAnn(page, pts.toList(), vm.color, 0.004f) },
                    onDragEnd = { val a = cur; cur = null; if (a != null) vm.add(a) },
                    onDragCancel = { cur = null }
                )
            }
        }
    }
    Canvas(mod) {
        val w = size.width
        val h = size.height
        fun draw(a: Ann) {
            when (a) {
                is HighlightAnn -> drawRect(Color(a.color).copy(alpha = 0.35f), Offset(a.l * w, a.t * h), Size((a.r - a.l) * w, (a.b - a.t) * h))
                is UnderlineAnn -> drawLine(Color(a.color), Offset(a.l * w, a.b * h), Offset(a.r * w, a.b * h), strokeWidth = max(2f, 0.0025f * w))
                is PenAnn -> {
                    if (a.pts.size == 1) drawCircle(Color(a.color), a.width * w / 2f, Offset(a.pts[0].x * w, a.pts[0].y * h))
                    else {
                        val path = Path()
                        a.pts.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x * w, p.y * h) else path.lineTo(p.x * w, p.y * h) }
                        drawPath(path, Color(a.color), style = Stroke(width = a.width * w, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
                is TextAnn -> textBitmaps[a]?.let { drawImage(it, Offset(a.x * w, a.y * h)) }
                is StampAnn -> {}
            }
        }
        anns.forEach { draw(it) }
        cur?.let { draw(it) }
    }
}

private fun Modifier.zoomPan(
    scale: () -> Float,
    allowSingle: () -> Boolean,
    onTransform: (Float, Offset) -> Unit,
): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        do {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            val multi = ev.changes.count { it.pressed } > 1
            if (multi || (scale() > 1f && allowSingle())) {
                onTransform(ev.calculateZoom(), ev.calculatePan())
                ev.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        } while (ev.changes.any { it.pressed })
    }
}

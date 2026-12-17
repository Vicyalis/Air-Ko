package me.rerere.rikkahub.ui.pages.virtualscreen

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.agentcontrol.AgentPointer
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.virtualscreen.VirtualDisplayManager
import me.rerere.rikkahub.virtualscreen.VirtualDisplayPhase

private data class LaunchableApp(val label: String, val packageName: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VirtualScreenPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by VirtualDisplayManager.state.collectAsStateWithLifecycle()
    val frames by VirtualDisplayManager.frames.collectAsStateWithLifecycle()
    val pointer by AgentPointer.state.collectAsStateWithLifecycle()

    var apps by remember { mutableStateOf<List<LaunchableApp>>(emptyList()) }
    var filter by remember { mutableStateOf("") }
    var showPicker by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        VirtualDisplayManager.init(context)
        // 提前绑定 Shizuku UserService；用户挑应用时冷启动已基本完成。
        VirtualDisplayManager.prewarm(context)
        apps = withContext(Dispatchers.IO) { loadLaunchableApps(context) }
        if (state.phase == VirtualDisplayPhase.IDLE) showPicker = true
    }
    LaunchedEffect(state.phase) {
        if (state.phase == VirtualDisplayPhase.RUNNING) showPicker = false
        if (state.phase == VirtualDisplayPhase.ERROR) error = state.error
    }
    // 预览页在前台时用高帧率；离开后回到低功耗，不耽误后台 AI 操作。离开时隐藏主屏悬浮指针。
    DisposableEffect(Unit) {
        VirtualDisplayManager.setPreviewActive(true)
        onDispose {
            VirtualDisplayManager.setPreviewActive(false)
            AgentPointer.hide()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.appLabel ?: "AI 虚拟屏") },
                navigationIcon = { BackButton() },
                actions = {
                    if (state.phase == VirtualDisplayPhase.RUNNING) {
                        TextButton(onClick = { showPicker = !showPicker }) { Text("换应用") }
                        TextButton(onClick = { scope.launch { busy = true; VirtualDisplayManager.stop(); busy = false; showPicker = true } }) { Text("停止") }
                    }
                },
                colors = CustomColors.topBarColors,
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            error?.let { message ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
                        Text(message, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
                        TextButton(onClick = { error = null }) { Text("知道了") }
                    }
                }
            }

            if (showPicker && state.phase != VirtualDisplayPhase.PREPARING && state.phase != VirtualDisplayPhase.STARTING) {
                AppPicker(
                    apps = apps,
                    filter = filter,
                    onFilter = { filter = it },
                    busy = busy,
                    onPick = { app ->
                        error = null
                        scope.launch {
                            busy = true
                            val result = VirtualDisplayManager.openApp(app.packageName, app.label)
                            busy = false
                            result.exceptionOrNull()?.let { error = it.message ?: "启动失败" }
                        }
                    },
                )
            } else if (state.phase == VirtualDisplayPhase.PREPARING || state.phase == VirtualDisplayPhase.STARTING) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator()
                        Text(if (state.phase == VirtualDisplayPhase.PREPARING) "正在连接虚拟屏…" else "正在启动应用…")
                    }
                }
            } else if (state.phase == VirtualDisplayPhase.RUNNING && frames == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator()
                        Text("正在等待应用画面…")
                    }
                }
            } else if (state.phase == VirtualDisplayPhase.RUNNING && frames != null) {
                val bitmap = frames!!
                val pointerVisible = pointer.visible && pointer.target == "virtual"
                BoxWithConstraints(
                    modifier = Modifier.fillMaxSize().background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    val viewW = constraints.maxWidth
                    val viewH = constraints.maxHeight
                    var viewSize by remember { mutableStateOf(IntSize.Zero) }

                    fun map(pos: Offset): Offset? {
                        val m = VirtualDisplayManager.mapPreviewTouch(bitmap.width, bitmap.height, viewSize.width, viewSize.height, pos.x, pos.y) ?: return null
                        return Offset(m.first, m.second)
                    }
                    fun injectAt(pos: Offset, action: Int, downTime: Long = 0L) {
                        VirtualDisplayManager.injectTouch(pos.x, pos.y, action, downTime = downTime)
                    }

                    Image(
                        bitmap = remember(bitmap) { bitmap.asImageBitmap() },
                        contentDescription = "虚拟屏实时画面",
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.High,
                        modifier = Modifier
                            .fillMaxSize()
                            .onSizeChanged { viewSize = it }
                            .pointerInput(bitmap, state.displayId) {
                                // 直接把每个指针事件转发到虚拟屏：DOWN 在按下瞬间转发（不等点击识别/
                                // 滑动阈值），MOVE 实时转发，UP 立即结束——这是直接触摸跟手的关键。
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val downPos = map(down.position) ?: return@awaitEachGesture
                                    val downTime = System.nanoTime() / 1_000_000
                                    var lastPos = downPos
                                    injectAt(downPos, MotionEvent.ACTION_DOWN, downTime)
                                    down.consume()
                                    try {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                            val current = map(change.position)
                                            if (change.pressed) {
                                                if (current != null) {
                                                    lastPos = current
                                                    injectAt(current, MotionEvent.ACTION_MOVE, downTime)
                                                }
                                                change.consume()
                                            } else {
                                                injectAt(current ?: lastPos, MotionEvent.ACTION_UP, downTime)
                                                change.consume()
                                                break
                                            }
                                        }
                                    } catch (e: CancellationException) {
                                        injectAt(lastPos, MotionEvent.ACTION_CANCEL, downTime)
                                        throw e
                                    }
                                }
                            },
                    )

                    if (pointerVisible) {
                        val m = state.metrics
                        if (m != null) {
                            val scale = minOf(viewW.toFloat() / bitmap.width, viewH.toFloat() / bitmap.height)
                            val shownW = bitmap.width * scale
                            val shownH = bitmap.height * scale
                            val dx = (viewW - shownW) / 2f
                            val dy = (viewH - shownH) / 2f
                            val px = dx + pointer.x * shownW
                            val py = dy + pointer.y * shownH
                            PointerGlyph(x = px, y = py, label = pointer.label, modifier = Modifier.fillMaxSize())
                        }
                    }

                }
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("虚拟屏会话已停止")
                        Button(onClick = { showPicker = true }) { Text("选择应用") }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppPicker(
    apps: List<LaunchableApp>,
    filter: String,
    onFilter: (String) -> Unit,
    busy: Boolean,
    onPick: (LaunchableApp) -> Unit,
) {
    val shown = remember(apps, filter) {
        if (filter.isBlank()) apps else apps.filter {
            it.label.contains(filter, ignoreCase = true) || it.packageName.contains(filter, ignoreCase = true)
        }
    }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Text(
                "虚拟屏会在后台运行选中的应用，不占用主屏。需要 Shizuku/Sui 正在运行并授权；部分应用（相机、支付、DRM 等）可能拒绝在虚拟屏显示。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = filter,
            onValueChange = onFilter,
            label = { Text("搜索应用") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        if (busy) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("正在准备虚拟屏…")
            }
        }
        LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(shown, key = { it.packageName }) { app ->
                Surface(
                    onClick = { if (!busy) onPick(app) },
                    enabled = !busy,
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(app.label, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(app.packageName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text("→", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun PointerGlyph(x: Float, y: Float, label: String?, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 18f, y + 13f)
            lineTo(x + 10f, y + 15f)
            lineTo(x + 15f, y + 26f)
            lineTo(x + 10f, y + 28f)
            lineTo(x + 5f, y + 17f)
            lineTo(x, y + 25f)
            close()
        }
        drawPath(path, Color.White)
        drawPath(path, Color.Black, style = Stroke(width = 2.2f))
        if (label != null) {
            drawContext.canvas.nativeCanvas.drawText(
                label,
                x + 24f,
                y + 34f,
                android.graphics.Paint().apply {
                    color = android.graphics.Color.WHITE
                    textSize = 28f
                    isAntiAlias = true
                    setShadowLayer(4f, 0f, 0f, android.graphics.Color.BLACK)
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                },
            )
        }
    }
}

private fun loadLaunchableApps(context: Context): List<LaunchableApp> {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(intent, 0)
        .mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == context.packageName) return@mapNotNull null
            LaunchableApp(info.loadLabel(pm).toString(), pkg)
        }
        .distinctBy { it.packageName }
        .sortedBy { it.label.lowercase() }
}

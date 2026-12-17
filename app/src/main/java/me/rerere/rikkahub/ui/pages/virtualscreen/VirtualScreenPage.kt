package me.rerere.rikkahub.ui.pages.virtualscreen

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.rikkahub.agentcontrol.AgentPointer
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.virtualscreen.VirtualDisplayManager
import me.rerere.rikkahub.virtualscreen.VirtualDisplayPhase
import me.rerere.rikkahub.virtualscreen.VirtualScreenSession

private data class LaunchableApp(val label: String, val packageName: String)

/** 无活跃会话时给 collectAsStateWithLifecycle 用的空帧流。 */
private val EmptyFrames = MutableStateFlow<Bitmap?>(null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VirtualScreenPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by VirtualDisplayManager.state.collectAsStateWithLifecycle()
    val pointer by AgentPointer.state.collectAsStateWithLifecycle()

    val sessions = state.sessions
    val activeSession = sessions.firstOrNull { it.displayId == state.displayId } ?: sessions.maxByOrNull { it.createdAt }
    // 只收集当前会话自己的帧流；切换标签时 collectAsStateWithLifecycle 会换到新 flow 的当前值。
    val activeFrames by (activeSession?.frames ?: EmptyFrames).collectAsStateWithLifecycle()

    var apps by remember { mutableStateOf<List<LaunchableApp>>(emptyList()) }
    var filter by remember { mutableStateOf("") }
    var pickerOpen by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        VirtualDisplayManager.init(context)
        VirtualDisplayManager.refreshSettings()
        // 提前绑定 Shizuku UserService；用户挑应用时冷启动已基本完成。
        VirtualDisplayManager.prewarm(context)
        val current = VirtualDisplayManager.state.value
        pickerOpen = current.sessions.isEmpty() && current.pendingOpens == 0
        apps = withContext(Dispatchers.IO) { loadLaunchableApps(context) }
    }
    LaunchedEffect(state.error) {
        // 管理器在每次发起新会话时清空 error；这里跟随它，避免旧错误条一直挂着。
        error = state.error?.takeIf { it.isNotBlank() }
    }
    // picker 打开时若会话列表发生变化（例如 AI 新建了屏，或自己的新建已完成），回到预览。
    LaunchedEffect(sessions.size) {
        if (sessions.isNotEmpty() && !busy && state.pendingOpens == 0) pickerOpen = false
    }
    // 预览页在前台时当前屏用高帧率；离开后所有屏回到低功耗，不耽误后台 AI 操作。离开时隐藏主屏悬浮指针。
    DisposableEffect(Unit) {
        VirtualDisplayManager.setPreviewActive(true)
        onDispose {
            VirtualDisplayManager.setPreviewActive(false)
            AgentPointer.hide()
        }
    }

    fun stopCurrentAndMaybePick() {
        if (busy) return
        scope.launch {
            busy = true
            try {
                VirtualDisplayManager.stopCurrent()
            } finally {
                busy = false
            }
            val cur = VirtualDisplayManager.state.value
            if (cur.sessions.isEmpty() && cur.pendingOpens == 0) pickerOpen = true
        }
    }

    fun stopAllAndPick() {
        if (busy) return
        scope.launch {
            busy = true
            try {
                VirtualDisplayManager.stopAll()
            } finally {
                busy = false
            }
            pickerOpen = true
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = activeSession?.appLabel ?: activeSession?.packageName ?: "AI 虚拟屏",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { BackButton() },
                actions = {
                    if (sessions.isNotEmpty()) {
                        TextButton(onClick = { stopCurrentAndMaybePick() }, enabled = !busy) { Text("停止当前") }
                        TextButton(onClick = { stopAllAndPick() }, enabled = !busy) { Text("全部停止") }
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
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
                        Text(
                            message,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            error = null
                            VirtualDisplayManager.clearError()
                        }) { Text("知道了") }
                    }
                }
            }

            if (sessions.isNotEmpty() || state.pendingOpens > 0) {
                SessionStrip(
                    sessions = sessions,
                    activeId = state.displayId,
                    pendingOpens = state.pendingOpens,
                    maxSessions = state.maxSessions,
                    busy = busy,
                    onSelect = { id -> if (!busy) VirtualDisplayManager.selectSession(id) },
                    onNew = { if (!busy) pickerOpen = true },
                )
            }

            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    pickerOpen -> AppPicker(
                        apps = apps,
                        filter = filter,
                        onFilter = { filter = it },
                        busy = busy,
                        onPick = { app ->
                            if (!busy) {
                                error = null
                                scope.launch {
                                    busy = true
                                    try {
                                        val result = VirtualDisplayManager.openScreen(app.packageName, app.label)
                                        result.exceptionOrNull()?.let { error = it.message ?: "启动失败" }
                                        if (result.isSuccess) pickerOpen = false
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        },
                        onCancel = if (sessions.isNotEmpty()) ({ if (!busy) pickerOpen = false }) else null,
                    )
                    activeSession != null -> {
                        val frame = activeFrames
                        if (frame == null) {
                            LoadingState("正在等待应用画面…")
                        } else {
                            // 以 displayId 为 key：切屏时旧手势协程随旧子树取消，其 rememberUpdatedState
                            // 仍指向旧屏，finally 里的 CANCEL 自然发回旧屏；新屏拥有全新的状态与手势。
                            key(activeSession.displayId) {
                                VirtualScreenPreview(session = activeSession, frame = frame, pointer = pointer)
                            }
                        }
                    }
                    state.pendingOpens > 0 -> LoadingState("正在准备虚拟屏…")
                    else -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("暂无运行中的虚拟屏")
                                Button(onClick = { pickerOpen = true }) { Text("选择应用") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionStrip(
    sessions: List<VirtualScreenSession>,
    activeId: Int,
    pendingOpens: Int,
    maxSessions: Int,
    busy: Boolean,
    onSelect: (Int) -> Unit,
    onNew: () -> Unit,
) {
    val canAdd = sessions.size + pendingOpens < maxSessions
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        sessions.forEachIndexed { index, session ->
            FilterChip(
                selected = session.displayId == activeId,
                onClick = { onSelect(session.displayId) },
                enabled = !busy,
                label = {
                    Text(
                        text = session.appLabel ?: session.packageName ?: "虚拟屏 ${index + 1}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 180.dp),
                    )
                },
            )
        }
        if (pendingOpens > 0) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(
                    "正在新建…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        FilterChip(
            selected = false,
            onClick = onNew,
            enabled = !busy && canAdd,
            leadingIcon = { Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(16.dp)) },
            label = { Text(if (canAdd) "新建" else "已达上限 $maxSessions") },
        )
    }
}

@Composable
private fun LoadingState(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator()
            Text(text)
        }
    }
}

/**
 * 预览 + 直接触摸转发。
 *
 * 触摸修复要点：
 * - `pointerInput` 的 key 只包含会话 displayId 与虚拟屏宽高（会话生命周期内不变），**绝不包含
 *   每帧变化的 Bitmap**。旧实现 key 含 bitmap，30fps 下按住手指每 32ms 就会重启手势协程并发出
 *   ACTION_CANCEL；只有鼠标/触控板在帧间隔内完成的快击才侥幸成功。
 * - 坐标映射/注入闭包通过 `rememberUpdatedState` 在每次重组时更新，但手势协程只读取最新的 State，
 *   既不会拿到旧帧宽高，也不会因帧更新而重启。
 * - DOWN 按下立即转发、MOVE 实时转发、UP 立即转发；仅在异常中断（切屏/退出/指针丢失）时发 CANCEL。
 * - 所有事件时间戳来自 `SystemClock.uptimeMillis()`（与 MotionEvent 的 uptime 时间基一致）。
 */
@Composable
private fun VirtualScreenPreview(
    session: VirtualScreenSession,
    frame: Bitmap,
    pointer: AgentPointer.State,
) {
    val pointerVisible = pointer.visible && pointer.target == "virtual"
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        val viewW = constraints.maxWidth
        val viewH = constraints.maxHeight
        val mapTouch = rememberUpdatedState<(Offset) -> Offset?> { pos ->
            VirtualDisplayManager.mapPreviewTouch(
                bitmapWidth = frame.width,
                bitmapHeight = frame.height,
                viewWidth = viewW,
                viewHeight = viewH,
                x = pos.x,
                y = pos.y,
                screenId = session.displayId,
            )?.let { (px, py) -> Offset(px, py) }
        }
        val injectAt = rememberUpdatedState<(Offset, Int, Long) -> Boolean> { pos, action, downTime ->
            VirtualDisplayManager.injectTouch(
                x = pos.x,
                y = pos.y,
                action = action,
                downTime = downTime,
                screenId = session.displayId,
            )
        }
        Image(
            bitmap = remember(frame) { frame.asImageBitmap() },
            contentDescription = "虚拟屏实时画面",
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.High,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(session.displayId, session.metrics.width, session.metrics.height) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val downPos = mapTouch.value(down.position) ?: return@awaitEachGesture
                        val downTime = SystemClock.uptimeMillis()
                        var lastPos = downPos
                        var finished = false
                        injectAt.value(downPos, MotionEvent.ACTION_DOWN, downTime)
                        down.consume()
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.pressed) {
                                    val current = mapTouch.value(change.position)
                                    if (current != null) {
                                        lastPos = current
                                        injectAt.value(current, MotionEvent.ACTION_MOVE, downTime)
                                    }
                                    change.consume()
                                } else {
                                    injectAt.value(mapTouch.value(change.position) ?: lastPos, MotionEvent.ACTION_UP, downTime)
                                    change.consume()
                                    finished = true
                                    break
                                }
                            }
                        } finally {
                            // 非正常抬手才补 CANCEL：切屏/离开页面导致协程取消，或指针丢失。
                            if (!finished) injectAt.value(lastPos, MotionEvent.ACTION_CANCEL, downTime)
                        }
                    }
                },
        )

        if (pointerVisible) {
            val scale = minOf(viewW.toFloat() / frame.width, viewH.toFloat() / frame.height)
            val shownW = frame.width * scale
            val shownH = frame.height * scale
            val dx = (viewW - shownW) / 2f
            val dy = (viewH - shownH) / 2f
            val px = dx + pointer.x * shownW
            val py = dy + pointer.y * shownH
            PointerGlyph(x = px, y = py, label = pointer.label, modifier = Modifier.fillMaxSize())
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
    onCancel: (() -> Unit)?,
) {
    val shown = remember(apps, filter) {
        if (filter.isBlank()) apps else apps.filter {
            it.label.contains(filter, ignoreCase = true) || it.packageName.contains(filter, ignoreCase = true)
        }
    }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Text(
                "在后台运行所选应用，不占用主屏；新会话会成为当前屏。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = filter,
                onValueChange = onFilter,
                label = { Text("搜索应用") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            if (onCancel != null) {
                TextButton(onClick = onCancel, enabled = !busy) { Text("返回画面") }
            }
        }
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

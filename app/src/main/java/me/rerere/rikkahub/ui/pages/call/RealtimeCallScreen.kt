package me.rerere.rikkahub.ui.pages.call

import android.view.TextureView
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AlertCircle
import me.rerere.hugeicons.stroke.CallEnd01
import me.rerere.hugeicons.stroke.Camera01
import me.rerere.hugeicons.stroke.CameraOff01
import me.rerere.hugeicons.stroke.Mic01
import me.rerere.hugeicons.stroke.MicOff01
import me.rerere.hugeicons.stroke.SwitchCamera
import kotlin.math.PI
import kotlin.math.sin

private val CallBackground = Color(0xFF060A12)
private val CallListeningAccent = Color(0xFF6EE7B7)
private val CallDanger = Color(0xFFE5484D)

@Composable
private fun callAccentFor(phase: RealtimeCallPhase): Color = when (phase) {
    RealtimeCallPhase.Listening -> CallListeningAccent
    RealtimeCallPhase.Transcribing, RealtimeCallPhase.Connecting -> Color(0xFFF5B94A)
    RealtimeCallPhase.Thinking, RealtimeCallPhase.Speaking -> MaterialTheme.colorScheme.primary
    RealtimeCallPhase.Muted, RealtimeCallPhase.Error -> CallDanger
    RealtimeCallPhase.Ended -> Color.White.copy(alpha = 0.6f)
}

/**
 * Full-screen dark call UI for both voice-only and video calls.
 *
 * Video mode layers the local camera preview behind the content and adds camera switch / camera
 * on-off controls; voice mode shows a pulsing avatar and an amplitude waveform instead.
 */
@Composable
fun RealtimeCallScreen(
    state: RealtimeCallState,
    video: Boolean,
    camera: RealtimeCallCamera?,
    cameraState: RealtimeCameraState,
    onToggleMute: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleCamera: () -> Unit,
    onRetry: () -> Unit,
    onHangUp: () -> Unit,
) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.startedAtMillis) {
        while (true) {
            now = System.currentTimeMillis()
            delay(500L)
        }
    }
    val elapsed = if (state.startedAtMillis > 0L) {
        (now - state.startedAtMillis).coerceAtLeast(0L)
    } else {
        0L
    }

    Box(Modifier.fillMaxSize().background(CallBackground)) {
        if (video) {
            CameraStage(camera = camera, cameraState = cameraState)
            Box(
                modifier = Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.64f),
                        0.24f to Color.Black.copy(alpha = 0.12f),
                        0.54f to Color.Transparent,
                        0.72f to Color.Black.copy(alpha = 0.46f),
                        1f to Color.Black.copy(alpha = 0.94f),
                    )
                )
            )
        } else {
            VoiceStage()
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            val compact = maxHeight < 520.dp
            val listening = state.phase == RealtimeCallPhase.Listening
            val speaking = state.phase == RealtimeCallPhase.Speaking
            val heroActive = listening || speaking || state.phase == RealtimeCallPhase.Transcribing

            Column(Modifier.fillMaxSize()) {
                CallHeader(state = state, video = video, elapsedMillis = elapsed, compact = compact)
                Spacer(Modifier.height(if (compact) 8.dp else 14.dp))
                StatusPill(
                    phase = state.phase,
                    amplitudes = state.amplitudes,
                    streaming = state.streamingReply.isNotBlank(),
                    compact = compact,
                )
                if (!video && !compact) {
                    // The orb takes whatever vertical room the captions leave, so long replies can
                    // never push the hang-up controls off a small screen.
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            VoiceOrb(
                                initial = state.assistantName.trim().take(1).ifBlank { "A" },
                                active = heroActive,
                                speaking = speaking,
                                modifier = Modifier.size(196.dp),
                            )
                            Spacer(Modifier.height(14.dp))
                            CallWaveform(
                                amplitudes = state.amplitudes,
                                active = listening || speaking,
                                modifier = Modifier.width(240.dp).height(40.dp),
                            )
                        }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }
                Captions(state = state, video = video, compact = compact)
                Spacer(Modifier.height(if (compact) 10.dp else 18.dp))
                CallControls(
                    state = state,
                    video = video,
                    cameraState = cameraState,
                    compact = compact,
                    onToggleMute = onToggleMute,
                    onSwitchCamera = onSwitchCamera,
                    onToggleCamera = onToggleCamera,
                    onHangUp = onHangUp,
                )
            }

            if (state.phase == RealtimeCallPhase.Error) {
                CallErrorOverlay(
                    message = state.error ?: "通话出现错误，请重试。",
                    onRetry = onRetry,
                    onHangUp = onHangUp,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
private fun CallHeader(
    state: RealtimeCallState,
    video: Boolean,
    elapsedMillis: Long,
    compact: Boolean,
) {
    val accent = callAccentFor(state.phase)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
                Text(
                    text = if (video) "实时视频通话 · 实验" else "实时语音通话 · 实验",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = state.assistantName.ifBlank { "实时通话" },
                style = if (compact) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.headlineSmallEmphasized,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Surface(shape = CircleShape, color = Color.White.copy(alpha = 0.12f)) {
            Row(
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(CallDanger))
                Text(
                    text = formatCallDuration(elapsedMillis),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White.copy(alpha = 0.94f),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun StatusPill(
    phase: RealtimeCallPhase,
    amplitudes: List<Float>,
    streaming: Boolean,
    compact: Boolean,
) {
    val active = phase == RealtimeCallPhase.Listening || phase == RealtimeCallPhase.Speaking
    val transition = rememberInfiniteTransition(label = "call-status")
    val dotAlpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "call-status-dot",
    )
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.11f))
            .padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(
                    if (active) CallListeningAccent.copy(alpha = dotAlpha) else callAccentFor(phase).copy(alpha = 0.75f)
                )
        )
        Text(
            text = realtimeCallStatusText(phase, streaming),
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = Color.White.copy(alpha = 0.94f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (phase != RealtimeCallPhase.Connecting && phase != RealtimeCallPhase.Error && phase != RealtimeCallPhase.Ended) {
            CallWaveform(
                amplitudes = amplitudes,
                active = active,
                modifier = Modifier
                    .width(if (compact) 52.dp else 72.dp)
                    .height(18.dp),
                tint = Color.White.copy(alpha = 0.86f),
            )
        }
    }
}

@Composable
private fun Captions(state: RealtimeCallState, video: Boolean, compact: Boolean) {
    val userText = state.liveTranscript.ifBlank { state.lastUserText }
    val assistantText = state.streamingReply.ifBlank { state.lastAssistantText }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
    ) {
        if (assistantText.isNotBlank()) {
            CaptionBubble(
                label = state.assistantName.ifBlank { "助手" },
                text = assistantText,
                alignEnd = false,
                maxLines = if (compact) 1 else 4,
            )
        }
        if (userText.isNotBlank()) {
            CaptionBubble(
                label = if (state.liveTranscript.isNotBlank()) "正在说…" else "你",
                text = userText,
                alignEnd = true,
                maxLines = if (compact) 1 else 3,
            )
        }
        if (userText.isBlank() && assistantText.isBlank()) {
            Text(
                text = if (video) "说出你的问题，回复会在这里显示并朗读；每次发言会自动附上当前摄像头画面。"
                else "说出你的问题，回复会在这里显示并朗读。",
                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.58f),
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun CaptionBubble(label: String, text: String, alignEnd: Boolean, maxLines: Int) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.62f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(if (alignEnd) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.46f))
                .padding(horizontal = 16.dp, vertical = 11.dp)
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.96f),
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CallControls(
    state: RealtimeCallState,
    video: Boolean,
    cameraState: RealtimeCameraState,
    compact: Boolean,
    onToggleMute: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleCamera: () -> Unit,
    onHangUp: () -> Unit,
) {
    val normalSize = if (compact) 52.dp else 62.dp
    val hangUpSize = if (compact) 60.dp else 72.dp
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CallControlButton(
            icon = if (state.muted) HugeIcons.MicOff01 else HugeIcons.Mic01,
            label = if (state.muted) "取消静音" else "静音",
            contentDescription = if (state.muted) "取消静音" else "静音",
            active = state.muted,
            size = normalSize,
            onClick = onToggleMute,
        )
        if (video) {
            CallControlButton(
                icon = HugeIcons.SwitchCamera,
                label = "切换摄像头",
                contentDescription = "切换摄像头",
                active = false,
                enabled = cameraState.enabled && cameraState.ready && cameraState.canSwitch,
                size = normalSize,
                onClick = onSwitchCamera,
            )
            CallControlButton(
                icon = if (cameraState.enabled) HugeIcons.CameraOff01 else HugeIcons.Camera01,
                label = if (cameraState.enabled) "关闭摄像头" else "开启摄像头",
                contentDescription = if (cameraState.enabled) "关闭摄像头" else "开启摄像头",
                active = !cameraState.enabled,
                size = normalSize,
                onClick = onToggleCamera,
            )
        }
        CallControlButton(
            icon = HugeIcons.CallEnd01,
            label = "挂断",
            contentDescription = "挂断",
            active = false,
            danger = true,
            size = hangUpSize,
            onClick = onHangUp,
        )
    }
}

@Composable
private fun CallControlButton(
    icon: ImageVector,
    label: String,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
    size: Dp,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val container = when {
        danger -> CallDanger
        active -> Color.White
        else -> Color.White.copy(alpha = 0.16f)
    }
    val tint = when {
        danger -> Color.White
        active -> Color(0xFF0B1020)
        else -> Color.White.copy(alpha = 0.94f)
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .alpha(if (enabled) 1f else 0.4f)
                .clip(CircleShape)
                .background(container)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics { this.contentDescription = contentDescription },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(size * 0.42f),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = if (enabled) 0.82f else 0.42f),
            maxLines = 1,
        )
    }
}

@Composable
private fun VoiceStage() {
    val accent = MaterialTheme.colorScheme.primary
    val transition = rememberInfiniteTransition(label = "call-stage")
    val drift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 9000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "call-stage-drift",
    )
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0A1322), CallBackground)))
    ) {
        val center1 = Offset(size.width * 0.24f, size.height * 0.34f)
        val radius1 = size.minDimension * (0.72f + 0.10f * drift)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = 0.30f), Color.Transparent),
                center = center1,
                radius = radius1,
            ),
            radius = radius1,
            center = center1,
        )
        val center2 = Offset(size.width * 0.84f, size.height * 0.62f)
        val radius2 = size.minDimension * (0.66f + 0.10f * (1f - drift))
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF2B6CB0).copy(alpha = 0.28f), Color.Transparent),
                center = center2,
                radius = radius2,
            ),
            radius = radius2,
            center = center2,
        )
    }
}

@Composable
private fun VoiceOrb(
    initial: String,
    active: Boolean,
    speaking: Boolean,
    modifier: Modifier = Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    val transition = rememberInfiniteTransition(label = "call-orb")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (speaking) 1400 else 2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "call-orb-pulse",
    )
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val base = size.minDimension * 0.30f
            if (active) {
                val spread = base * 0.62f
                val radiusA = base + spread * pulse
                drawCircle(
                    color = accent.copy(alpha = (1f - pulse) * 0.30f),
                    radius = radiusA,
                    center = center,
                )
                val pulseB = (pulse + 0.5f) % 1f
                val radiusB = base + spread * pulseB
                drawCircle(
                    color = accent.copy(alpha = (1f - pulseB) * 0.24f),
                    radius = radiusB,
                    center = center,
                )
            }
            drawCircle(color = Color.White.copy(alpha = 0.08f), radius = base * 1.10f, center = center)
            drawCircle(color = accent.copy(alpha = 0.92f), radius = base, center = center)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.34f), Color.Transparent),
                    center = Offset(center.x - base * 0.32f, center.y - base * 0.36f),
                    radius = base * 1.15f,
                ),
                radius = base,
                center = center,
            )
        }
        Text(
            text = initial,
            style = MaterialTheme.typography.headlineMediumEmphasized,
            color = Color.White,
            fontSize = 44.sp,
        )
    }
}

@Composable
private fun CallWaveform(
    amplitudes: List<Float>,
    active: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = Color.White.copy(alpha = 0.9f),
) {
    val phase by rememberInfiniteTransition(label = "call-waveform").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1300, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "call-waveform-phase",
    )
    val bars = 28
    val samples = remember(amplitudes, active, phase) {
        when {
            amplitudes.isNotEmpty() -> {
                val tail = amplitudes.takeLast(bars)
                FloatArray(bars) { index ->
                    tail.getOrElse(index - (bars - tail.size)) { 0f }.coerceIn(0f, 1f)
                }
            }

            active -> FloatArray(bars) { index ->
                (0.10f + 0.14f * sin((phase * 2.0 + index * 0.42) * PI)).toFloat().coerceIn(0.05f, 0.3f)
            }

            else -> FloatArray(bars) { 0.05f }
        }
    }
    Canvas(modifier) {
        val gapRatio = 0.42f
        val barWidth = size.width / (bars * (1f + gapRatio) - gapRatio)
        val step = barWidth * (1f + gapRatio)
        val corner = CornerRadius(barWidth / 2f, barWidth / 2f)
        val lit = active || amplitudes.isNotEmpty()
        samples.forEachIndexed { index, value ->
            val barHeight = (size.height * value + barWidth).coerceIn(barWidth, size.height)
            drawRoundRect(
                color = tint.copy(alpha = if (lit) 0.92f else 0.38f),
                topLeft = Offset(index * step, (size.height - barHeight) / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = corner,
            )
        }
    }
}

@Composable
private fun CameraStage(camera: RealtimeCallCamera?, cameraState: RealtimeCameraState) {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        if (camera != null) {
            BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
                val aspect = cameraState.previewAspectRatio.coerceIn(0.4f, 2.5f)
                val stageWidth: Dp
                val stageHeight: Dp
                if (maxWidth / maxHeight > aspect) {
                    stageHeight = maxHeight
                    stageWidth = maxHeight * aspect
                } else {
                    stageWidth = maxWidth
                    stageHeight = maxWidth / aspect
                }
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).also { view -> camera.attach(view) }
                    },
                    modifier = Modifier
                        .size(width = stageWidth, height = stageHeight)
                        .align(Alignment.Center),
                )
            }
        }
        when {
            cameraState.error != null -> CameraPlaceholder(
                title = "摄像头不可用",
                detail = cameraState.error,
                hint = "语音通话不受影响，仍可继续说话。",
            )

            !cameraState.enabled -> CameraPlaceholder(
                title = "摄像头已关闭",
                detail = "当前不会发送画面。",
                hint = "说话时仅发送语音转写文字。",
            )

            !cameraState.ready -> CameraPlaceholder(
                title = if (cameraState.lens == RealtimeCameraLens.Front) "正在打开前置摄像头…" else "正在打开后置摄像头…",
                detail = null,
                hint = null,
            )
        }
    }
}

@Composable
private fun CameraPlaceholder(title: String, detail: String?, hint: String?) {
    Column(
        modifier = Modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = HugeIcons.CameraOff01,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.size(44.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMediumEmphasized,
            color = Color.White.copy(alpha = 0.88f),
            textAlign = TextAlign.Center,
        )
        if (detail != null) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.72f),
                textAlign = TextAlign.Center,
            )
        }
        if (hint != null) {
            Text(
                text = hint,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.55f),
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun CallErrorOverlay(
    message: String,
    onRetry: () -> Unit,
    onHangUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.background(Color.Black.copy(alpha = 0.82f)).padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier.size(64.dp).clip(CircleShape).background(CallDanger.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.AlertCircle,
                    contentDescription = null,
                    tint = Color(0xFFFF8A8D),
                    modifier = Modifier.size(32.dp),
                )
            }
            Text(
                text = "通话遇到问题",
                style = MaterialTheme.typography.headlineSmallEmphasized,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.82f),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onRetry,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White,
                    contentColor = Color(0xFF0B1020),
                ),
            ) {
                Text(
                    text = "再试一次",
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                )
            }
            TextButton(onClick = onHangUp) {
                Text("挂断并返回聊天", color = Color.White.copy(alpha = 0.8f))
            }
        }
    }
}

/** Shown when the microphone (and, for video calls, camera) runtime permission was denied. */
@Composable
fun RealtimeCallPermissionScreen(
    video: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    onHangUp: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CallBackground)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier.size(72.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.10f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (video) HugeIcons.Camera01 else HugeIcons.Mic01,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(34.dp),
                )
            }
            Text(
                text = if (video) "视频通话需要麦克风和摄像头权限" else "语音通话需要麦克风权限",
                style = MaterialTheme.typography.headlineSmallEmphasized,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            Text(
                text = if (video) {
                    "麦克风用于实时语音识别，摄像头用于在每次发言时附上当前画面。识别与生成都使用你已配置的服务。"
                } else {
                    "麦克风用于实时语音识别。识别与生成都使用你已配置的服务。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.7f),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = onRequest,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White,
                    contentColor = Color(0xFF0B1020),
                ),
            ) {
                Text(
                    text = "授权并继续",
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            TextButton(onClick = onOpenSettings) {
                Text("打开系统设置", color = Color.White.copy(alpha = 0.82f))
            }
            TextButton(onClick = onHangUp) {
                Text("取消", color = Color.White.copy(alpha = 0.6f))
            }
        }
    }
}

/** Shown while the permission request is in flight or the call is being assembled. */
@Composable
fun RealtimeCallPreparingScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CallBackground)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 3.dp,
                modifier = Modifier.size(32.dp),
            )
            Text(
                text = "正在准备通话…",
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = Color.White.copy(alpha = 0.86f),
            )
        }
    }
}

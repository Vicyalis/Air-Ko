package me.rerere.rikkahub.ui.pages.call

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.utils.extractQuotedContentAsText
import me.rerere.rikkahub.utils.removeBracketedContent
import me.rerere.rikkahub.utils.stripMarkdown
import java.util.Locale
import kotlin.uuid.Uuid

/** Lifecycle of one realtime call screen (independent from the chat page's voice mode). */
enum class RealtimeCallPhase {
    Connecting,
    Listening,
    Transcribing,
    Thinking,
    Speaking,
    Muted,
    Error,
    Ended,
}

data class RealtimeCallState(
    val phase: RealtimeCallPhase = RealtimeCallPhase.Connecting,
    /** Partial transcript of the utterance currently being captured. */
    val liveTranscript: String = "",
    val lastUserText: String = "",
    val lastAssistantText: String = "",
    /** Text of the assistant reply that is still being generated / streamed. */
    val streamingReply: String = "",
    val error: String? = null,
    val muted: Boolean = false,
    val amplitudes: List<Float> = emptyList(),
    val assistantName: String = "",
    val startedAtMillis: Long = 0L,
)

/**
 * Process-wide marker for an active realtime call screen.
 *
 * The chat page can read [isActive] to suppress its generic "autoplay TTS after generation"
 * collector while a call owns playback.
 */
object RealtimeCallRuntime {
    @Volatile
    var activeConversationId: Uuid? = null
        private set

    val isActive: Boolean get() = activeConversationId != null

    internal fun markStarted(conversationId: Uuid) {
        activeConversationId = conversationId
    }

    internal fun markEnded(conversationId: Uuid) {
        if (activeConversationId == conversationId) activeConversationId = null
    }
}

const val VIDEO_CALL_FRAME_PROMPT_PREFIX = "（来自实时视频通话，随附当前摄像头画面）"
const val VIDEO_CALL_NO_FRAME_PROMPT_PREFIX = "（来自实时视频通话，摄像头画面暂不可用）"

/**
 * Builds the user message for one spoken turn.
 *
 * Video calls attach the latest camera frame (a `data:image/jpeg;base64,...` URL) to the very
 * same user message and explain in the text that the utterance comes from a video call. When the
 * camera was explicitly turned off, or no frame could be read, the turn falls back to text only.
 */
fun buildRealtimeUserParts(
    transcript: String,
    video: Boolean,
    videoFrameDataUrl: String? = null,
): List<UIMessagePart> = buildList {
    val text = when {
        !video -> transcript
        videoFrameDataUrl != null -> "$VIDEO_CALL_FRAME_PROMPT_PREFIX$transcript"
        else -> "$VIDEO_CALL_NO_FRAME_PROMPT_PREFIX$transcript"
    }
    add(UIMessagePart.Text(text))
    if (video && videoFrameDataUrl != null) {
        add(UIMessagePart.Image(videoFrameDataUrl))
    }
}

/** Messages added to the conversation since the snapshot taken before sending. */
fun List<UIMessage>.newMessagesSince(previousIds: Set<Uuid>): List<UIMessage> =
    filter { it.id !in previousIds }

/**
 * Mirrors `ChatService.enqueueVoiceMessage`'s reply extraction: the text of every assistant
 * message that was added by the current turn, in order.
 */
fun List<UIMessage>.assistantReplyText(previousIds: Set<Uuid>): String =
    newMessagesSince(previousIds)
        .filter { it.role == MessageRole.ASSISTANT }
        .joinToString("\n") { it.toText() }

/** Applies the same read-aloud filters as the existing voice mode and strips Markdown. */
fun extractSpeechText(
    reply: String,
    onlyQuoted: Boolean,
    onlyOutsideBrackets: Boolean,
): String {
    var text = reply
    if (onlyQuoted) text = text.extractQuotedContentAsText() ?: text
    if (onlyOutsideBrackets) text = text.removeBracketedContent() ?: text
    return text.stripMarkdown()
}

sealed interface RealtimeReplyOutcome {
    data class Reply(val text: String) : RealtimeReplyOutcome
    data class Failure(val message: String) : RealtimeReplyOutcome
}

/** Decides what a finished (or interrupted) generation means for the call loop. */
fun resolveRealtimeReply(
    replyText: String,
    pendingTools: Boolean,
    queuePaused: Boolean,
    errorMessage: String?,
): RealtimeReplyOutcome = when {
    pendingTools -> RealtimeReplyOutcome.Failure(
        "助手需要调用工具并等待确认，请先在聊天页处理后再继续通话。"
    )

    queuePaused -> RealtimeReplyOutcome.Failure(
        errorMessage?.takeIf { it.isNotBlank() }?.let { "回复失败：$it" }
            ?: "回复生成已停止或失败，请重试。"
    )

    replyText.isNotBlank() -> RealtimeReplyOutcome.Reply(replyText)
    else -> RealtimeReplyOutcome.Failure("助手没有返回文本回复，请重试。")
}

fun realtimeCallStatusText(phase: RealtimeCallPhase, streaming: Boolean): String = when (phase) {
    RealtimeCallPhase.Connecting -> "正在连接…"
    RealtimeCallPhase.Listening -> "正在聆听…"
    RealtimeCallPhase.Transcribing -> "正在识别…"
    RealtimeCallPhase.Thinking -> if (streaming) "正在回复…" else "正在思考…"
    RealtimeCallPhase.Speaking -> "正在回答…"
    RealtimeCallPhase.Muted -> "已静音，点击麦克风继续"
    RealtimeCallPhase.Error -> "通话中断"
    RealtimeCallPhase.Ended -> "通话已结束"
}

fun formatCallDuration(elapsedMillis: Long): String {
    val totalSeconds = (elapsedMillis / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

/**
 * Splits streamed assistant text into speakable segments so TTS can start before the whole reply
 * has finished.
 *
 * Complete sentences are emitted as soon as their terminal punctuation (or a newline) arrives.
 * Very long runs without punctuation are cut at a soft break (comma/space) or at
 * [maxSegmentLength]. Calling [feed] with `final = true` flushes the remaining tail. Markdown is
 * stripped from each emitted segment; markdown spanning a cut is limited to that segment.
 */
/**
 * Clockwise preview rotation for Camera1. Front previews are mirrored by the framework before
 * rotation, hence the `(360 - result) % 360` compensation from the Android docs.
 */
internal fun previewDisplayOrientation(front: Boolean, sensorOrientation: Int, rotationDegrees: Int): Int {
    val result = if (front) {
        (sensorOrientation + rotationDegrees) % 360
    } else {
        (sensorOrientation - rotationDegrees + 360) % 360
    }
    return if (front) (360 - result) % 360 else result
}

/** Rotation to apply to the raw NV21 frame so the JPEG sent to the model is upright. */
internal fun captureRotation(front: Boolean, sensorOrientation: Int, rotationDegrees: Int): Int =
    if (front) {
        (sensorOrientation + rotationDegrees) % 360
    } else {
        (sensorOrientation - rotationDegrees + 360) % 360
    }

/** Portrait width / height of the preview after applying [displayOrientation]. */
internal fun previewAspect(displayOrientation: Int, width: Int, height: Int): Float {
    if (width <= 0 || height <= 0) return 0.75f
    val rotated = displayOrientation == 90 || displayOrientation == 270
    val uprightWidth = if (rotated) height else width
    val uprightHeight = if (rotated) width else height
    return uprightWidth.toFloat() / uprightHeight
}

class SpeechSegmentBuffer(private val maxSegmentLength: Int = 80) {
    private val pending = StringBuilder()

    fun reset() {
        pending.clear()
    }

    fun feed(delta: String, final: Boolean = false): List<String> {
        if (delta.isNotEmpty()) pending.append(delta)
        val segments = mutableListOf<String>()
        while (pending.isNotEmpty()) {
            val text = pending.toString()
            if (text.isBlank()) {
                pending.clear()
                break
            }
            val cut = findCut(text, final)
            if (cut <= 0) break
            val raw = text.substring(0, cut)
            pending.delete(0, cut)
            val cleaned = raw.stripMarkdown().trim()
            if (cleaned.isNotBlank()) segments.add(cleaned)
        }
        if (final) pending.clear()
        return segments
    }

    private fun findCut(text: String, final: Boolean): Int {
        var lastEnd = -1
        for (index in text.indices) {
            if (text[index] in SENTENCE_END) lastEnd = index
        }
        if (lastEnd >= 0) {
            var end = lastEnd + 1
            while (end < text.length && text[end] in TRAILING) end++
            return end
        }
        if (text.length >= maxSegmentLength) {
            var soft = -1
            for (index in text.length - 1 downTo 1) {
                if (text[index] in SOFT_BREAK) {
                    soft = index + 1
                    break
                }
            }
            return if (soft > 0) soft else maxSegmentLength
        }
        return if (final) text.length else -1
    }

    private companion object {
        val SENTENCE_END = setOf('。', '！', '？', '!', '?', '…', '\n')
        val TRAILING = setOf('”', '’', '」', '』', '）', ')', '】', ']', '"', '\'')
        val SOFT_BREAK = setOf('，', ',', '、', '；', ';', '：', ':', ' ')
    }
}

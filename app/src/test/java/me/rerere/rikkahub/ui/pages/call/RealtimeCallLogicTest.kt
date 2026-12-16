package me.rerere.rikkahub.ui.pages.call

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeCallLogicTest {
    // ---- user message parts ----

    @Test
    fun `voice turn is a single text part with the raw transcript`() {
        val parts = buildRealtimeUserParts("你好，帮我看看这道题", video = false)
        assertEquals(1, parts.size)
        val text = parts.single() as UIMessagePart.Text
        assertEquals("你好，帮我看看这道题", text.text)
        assertFalse(text.text.contains("视频通话"))
    }

    @Test
    fun `video turn carries the transcript and the latest frame in the same message`() {
        val frame = "data:image/jpeg;base64,AAAA"
        val parts = buildRealtimeUserParts("你看到了什么", video = true, videoFrameDataUrl = frame)
        assertEquals(2, parts.size)
        val text = parts[0] as UIMessagePart.Text
        assertTrue(text.text.contains("实时视频通话"))
        assertTrue(text.text.endsWith("你看到了什么"))
        val image = parts[1] as UIMessagePart.Image
        assertEquals(frame, image.url)
    }

    @Test
    fun `video turn without a frame degrades to text only and says so`() {
        val parts = buildRealtimeUserParts("你看到了什么", video = true, videoFrameDataUrl = null)
        assertEquals(1, parts.size)
        val text = parts.single() as UIMessagePart.Text
        assertTrue(text.text.contains("实时视频通话"))
        assertTrue(text.text.endsWith("你看到了什么"))
    }

    // ---- reply extraction ----

    @Test
    fun `assistant reply text only joins new assistant messages`() {
        val oldUser = UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("旧问题")))
        val oldAssistant = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("旧回复")))
        val newUser = UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("新问题")))
        val first = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("第一段")))
        val second = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("第二段")))
        val messages = listOf(oldUser, oldAssistant, newUser, first, second)
        val previousIds = setOf(oldUser.id, oldAssistant.id)

        assertEquals(3, messages.newMessagesSince(previousIds).size)
        assertEquals("第一段\n第二段", messages.assistantReplyText(previousIds))
        assertEquals("", messages.assistantReplyText(messages.map { it.id }.toSet()))
    }

    @Test
    fun `assistant reply ignores non text parts`() {
        val imageOnly = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Image("data:image/png;base64,AAAA")),
        )
        assertEquals("", listOf(imageOnly).assistantReplyText(emptySet()))
    }

    // ---- read-aloud filtering ----

    @Test
    fun `speech text strips markdown and code blocks`() {
        val reply = "**你好**，这是回答。\n\n```kotlin\nval a = 1\n```"
        assertEquals("你好，这是回答。", extractSpeechText(reply, onlyQuoted = false, onlyOutsideBrackets = false))
    }

    @Test
    fun `speech text honours quoted-only and outside-brackets settings`() {
        assertEquals(
            "引用一\n引用二",
            extractSpeechText("\"引用一\" 和 \"引用二\"", onlyQuoted = true, onlyOutsideBrackets = false),
        )
        assertEquals(
            "你好世界",
            extractSpeechText("你好（笑）世界", onlyQuoted = false, onlyOutsideBrackets = true),
        )
    }

    @Test
    fun `speech text falls back to the whole reply when filters remove nothing`() {
        assertEquals("没有引号的回复", extractSpeechText("没有引号的回复", onlyQuoted = true, onlyOutsideBrackets = false))
        assertEquals("没有括号的回复", extractSpeechText("没有括号的回复", onlyQuoted = false, onlyOutsideBrackets = true))
    }

    // ---- reply outcome ----

    @Test
    fun `a finished reply becomes speakable text`() {
        val outcome = resolveRealtimeReply("你好。", pendingTools = false, queuePaused = false, errorMessage = null)
        assertTrue(outcome is RealtimeReplyOutcome.Reply)
        assertEquals("你好。", (outcome as RealtimeReplyOutcome.Reply).text)
    }

    @Test
    fun `pending tools turn the reply into a failure`() {
        val outcome = resolveRealtimeReply("我先查一下。", pendingTools = true, queuePaused = false, errorMessage = null)
        assertTrue(outcome is RealtimeReplyOutcome.Failure)
        assertTrue((outcome as RealtimeReplyOutcome.Failure).message.contains("工具"))
    }

    @Test
    fun `paused queue reports the chat error even with partial text`() {
        val outcome = resolveRealtimeReply(
            replyText = "半截回复",
            pendingTools = false,
            queuePaused = true,
            errorMessage = "网络错误",
        )
        assertTrue(outcome is RealtimeReplyOutcome.Failure)
        val message = (outcome as RealtimeReplyOutcome.Failure).message
        assertTrue(message.contains("回复失败"))
        assertTrue(message.contains("网络错误"))
    }

    @Test
    fun `paused queue without a chat error still reports a failure`() {
        val outcome = resolveRealtimeReply("", pendingTools = false, queuePaused = true, errorMessage = null)
        assertTrue(outcome is RealtimeReplyOutcome.Failure)
    }

    @Test
    fun `an empty reply is a failure`() {
        val outcome = resolveRealtimeReply("   ", pendingTools = false, queuePaused = false, errorMessage = null)
        assertTrue(outcome is RealtimeReplyOutcome.Failure)
    }

    // ---- streaming sentence segmentation ----

    @Test
    fun `segment buffer waits for sentence punctuation and flushes the tail at the end`() {
        val buffer = SpeechSegmentBuffer()
        assertEquals(listOf("你好。"), buffer.feed("你好。"))
        assertEquals(emptyList<String>(), buffer.feed("今天天气"))
        assertEquals(listOf("今天天气不错！"), buffer.feed("不错！明天呢"))
        assertEquals(listOf("明天呢"), buffer.feed("", final = true))
    }

    @Test
    fun `segment buffer keeps a closing quote with its sentence`() {
        val buffer = SpeechSegmentBuffer()
        assertEquals(listOf("他说：“你好。”"), buffer.feed("他说：“你好。”"))
    }

    @Test
    fun `segment buffer emits all complete sentences and keeps the remainder`() {
        val buffer = SpeechSegmentBuffer()
        assertEquals(listOf("第一句。第二句！"), buffer.feed("第一句。第二句！第三"))
        assertEquals(listOf("第三"), buffer.feed("", final = true))
    }

    @Test
    fun `segment buffer cuts long punctuation-free text`() {
        val buffer = SpeechSegmentBuffer(maxSegmentLength = 10)
        assertEquals(listOf("abcdefghij"), buffer.feed("abcdefghijklmnop"))
        assertEquals(listOf("klmnop"), buffer.feed("", final = true))
    }

    @Test
    fun `segment buffer soft cuts at a comma`() {
        val buffer = SpeechSegmentBuffer(maxSegmentLength = 10)
        assertEquals(listOf("abc，"), buffer.feed("abc，defghijkl"))
        assertEquals(listOf("defghijkl"), buffer.feed("", final = true))
    }

    @Test
    fun `segment buffer strips markdown and drops empty segments`() {
        val buffer = SpeechSegmentBuffer()
        assertEquals(listOf("加粗。"), buffer.feed("**加粗**。"))
        // A fenced code block is stripped to nothing, so it must not reach TTS.
        assertEquals(emptyList<String>(), buffer.feed("```\ncode\n```\n"))
        assertEquals(emptyList<String>(), buffer.feed("", final = true))
    }

    @Test
    fun `segment buffer reset drops a pending partial sentence`() {
        val buffer = SpeechSegmentBuffer()
        assertEquals(emptyList<String>(), buffer.feed("被改写的半句"))
        buffer.reset()
        assertEquals(listOf("新的句子。"), buffer.feed("新的句子。"))
    }

    // ---- formatting / labels ----

    @Test
    fun `duration formatting`() {
        assertEquals("00:00", formatCallDuration(0))
        assertEquals("00:00", formatCallDuration(-1000))
        assertEquals("01:05", formatCallDuration(65_000))
        assertEquals("59:59", formatCallDuration(3_599_000))
        assertEquals("1:01:01", formatCallDuration(3_661_000))
    }

    @Test
    fun `status labels reflect streaming and mute`() {
        assertEquals("正在回复…", realtimeCallStatusText(RealtimeCallPhase.Thinking, streaming = true))
        assertEquals("正在思考…", realtimeCallStatusText(RealtimeCallPhase.Thinking, streaming = false))
        assertTrue(realtimeCallStatusText(RealtimeCallPhase.Muted, streaming = false).contains("已静音"))
        assertEquals("正在聆听…", realtimeCallStatusText(RealtimeCallPhase.Listening, streaming = false))
    }

    // ---- camera orientation math ----

    @Test
    fun `camera preview orientation matches the Camera1 documentation formula`() {
        assertEquals(90, previewDisplayOrientation(front = true, sensorOrientation = 270, rotationDegrees = 0))
        assertEquals(90, previewDisplayOrientation(front = false, sensorOrientation = 90, rotationDegrees = 0))
        // front: (360 - ((270 + 90) % 360)) % 360 == 0
        assertEquals(0, previewDisplayOrientation(front = true, sensorOrientation = 270, rotationDegrees = 90))
        assertEquals(0, previewDisplayOrientation(front = false, sensorOrientation = 90, rotationDegrees = 90))
    }

    @Test
    fun `capture rotation makes portrait frames upright`() {
        assertEquals(270, captureRotation(front = true, sensorOrientation = 270, rotationDegrees = 0))
        assertEquals(90, captureRotation(front = false, sensorOrientation = 90, rotationDegrees = 0))
        assertEquals(0, captureRotation(front = true, sensorOrientation = 270, rotationDegrees = 90))
        assertEquals(0, captureRotation(front = false, sensorOrientation = 90, rotationDegrees = 90))
    }

    @Test
    fun `preview aspect swaps width and height when rotated`() {
        assertEquals(0.75f, previewAspect(90, 640, 480), 0.0001f)
        assertEquals(640f / 480f, previewAspect(0, 640, 480), 0.0001f)
        assertEquals(0.75f, previewAspect(90, 0, 0), 0.0001f)
    }
}

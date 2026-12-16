package me.rerere.rikkahub.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProactiveSettingsCheckTest {
    @Test
    fun `quiet hours handle normal and wrap-around ranges`() {
        assertTrue(ProactiveSettingsCheck.isQuietHour(23, 23, 7))
        assertTrue(ProactiveSettingsCheck.isQuietHour(2, 23, 7))
        assertFalse(ProactiveSettingsCheck.isQuietHour(7, 23, 7))
        assertTrue(ProactiveSettingsCheck.isQuietHour(13, 12, 14))
        assertFalse(ProactiveSettingsCheck.isQuietHour(14, 12, 14))
        assertFalse(ProactiveSettingsCheck.isQuietHour(12, 12, 12))
    }

    @Test
    fun `parseDecision accepts strict and fenced json`() {
        assertEquals(ProactiveDecision(true, "该喝水了"), ProactiveSettingsCheck.parseDecision("""{"act":true,"message":"该喝水了"}"""))
        assertEquals(ProactiveDecision(false, null), ProactiveSettingsCheck.parseDecision("""{"act":false}"""))
        assertEquals(ProactiveDecision(true, "发现一条招聘消息"), ProactiveSettingsCheck.parseDecision("```json\n{\"act\":true,\"message\":\"发现一条招聘消息\"}\n```"))
    }

    @Test
    fun `parseDecision rejects malformed or empty actions`() {
        assertNull(ProactiveSettingsCheck.parseDecision("no json here"))
        assertNull(ProactiveSettingsCheck.parseDecision("""{"act":true,"message":"   "}"""))
        assertNull(ProactiveSettingsCheck.parseDecision("""{"act":"maybe","message":"x"}"""))
    }

    @Test
    fun `prompt includes observation context and strict json instruction`() {
        val prompt = ProactiveSettingsCheck.buildPrompt(
            nowText = "2026-12-16 13:00",
            notifications = listOf(ProactiveNotificationItem("com.tencent.mm", "张三", "明天开会别忘了", 123L)),
            screen = "Calendar\nMeeting at 15:00",
            interests = "AI 工具、摄影",
            recentProactive = listOf("早安"),
            cooldownMinutes = 30,
        )
        assertTrue(prompt.contains("2026-12-16 13:00"))
        assertTrue(prompt.contains("明天开会别忘了"))
        assertTrue(prompt.contains("Meeting at 15:00"))
        assertTrue(prompt.contains("AI 工具、摄影"))
        assertTrue(prompt.contains("\"act\": true"))
        assertTrue(prompt.contains("do not repeat") || prompt.contains("do not repeat".uppercase()) || prompt.contains("do not repeat"))
        assertTrue(prompt.contains("早安"))
    }
}

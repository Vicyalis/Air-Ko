package me.rerere.rikkahub.data.sync.terminal

import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 旧备份/旧 marker 的兼容性: 已删除字段 (desktopCustomCommand/Port、已移除的 desktop/distro)
 * 不能让恢复流程解码失败, 旧值要安全回退。
 */
class TerminalBackupCompatTest {
    @Test
    fun `legacy workspace info with custom desktop fields still decodes`() {
        val json = """
            {
              "id": "w1",
              "name": "old workspace",
              "root": "w1",
              "desktop": "custom",
              "desktopCustomCommand": "python3 -m http.server 9000",
              "desktopCustomPort": 9000,
              "shellCompatibilityMode": true,
              "distroId": "alpine"
            }
        """.trimIndent()

        val info = JsonInstant.decodeFromString<TerminalWorkspaceInfo>(json)

        assertEquals("w1", info.id)
        assertEquals("old workspace", info.name)
        assertEquals(true, info.shellCompatibilityMode)
        // 旧的 custom 方案在恢复时回退为不启用桌面
        assertEquals("none", info.normalized().desktop)
        // 已移除发行版找不到 → null → 恢复时走默认 Ubuntu
        assertNull(info.normalized().distroId)
    }

    @Test
    fun `current supported desktop and distro survive normalization`() {
        val info = TerminalWorkspaceInfo(
            id = "w2",
            name = "workspace",
            root = "w2",
            desktop = "code-server",
            distroId = "debian",
            shellCompatibilityMode = false,
        ).normalized()

        assertEquals("code-server", info.desktop)
        assertEquals("debian", info.distroId)

        val legacyDesktop = TerminalWorkspaceInfo(
            id = "w3",
            name = "workspace",
            root = "w3",
            desktop = "gnome",
            distroId = "debian",
        ).normalized()
        assertEquals("none", legacyDesktop.desktop)
    }

    @Test
    fun `invalid id is still rejected`() {
        val info = TerminalWorkspaceInfo(id = "..", name = "bad", root = "bad")
        val error = runCatching { info.normalized() }.exceptionOrNull()
        assertEquals(IllegalArgumentException::class.java, error?.javaClass)
    }
}

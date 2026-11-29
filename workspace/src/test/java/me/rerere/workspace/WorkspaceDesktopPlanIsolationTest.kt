package me.rerere.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceDesktopPlanIsolationTest {
    private fun vncPlan(): WorkspaceDesktopPlan = WorkspaceDesktopPlan(
        desktop = WorkspaceDesktop.NOVNC,
        packageManager = WorkspacePackageManager.APK,
        installScript = null,
        probeScript = "{ test -f /usr/share/novnc/vnc.html; }",
        startScript = """
            pkill -f -- 'airko-ws.py.*:6080' >/dev/null 2>&1 || true
            export DISPLAY=:99
            export XDG_RUNTIME_DIR=/run
            rm -f /tmp/.X11-unix/X99 /tmp/.X99-lock
            rm -f runtime/wayland-* /tmp/.X11-unix/X* /tmp/.X*-lock
            nohup Xvfb :99 -screen 0 1280x800x24 -nolisten tcp &
            nohup x11vnc -display :99 -forever -rfbport 5900 -localhost &
            nohup vncbin :1 -geometry 1280x800 -depth 24 -rfbport 5900 &
            nohup python3 airko-ws.py 127.0.0.1:6080 127.0.0.1:5900 &
        """.trimIndent(),
        stopScript = "pkill -f -- 'airko-ws.py.*:6080' || true",
        port = WorkspaceDesktopCatalog.PORT_NOVNC,
        url = "http://127.0.0.1:6080/vnc_lite.html",
        sizeHintBytes = null,
        installMinutes = null,
    )

    @Test
    fun `vnc plans get isolated ports display and runtime dir`() {
        val plan = WorkspaceDesktopCatalog.planForWorkspace(vncPlan(), "094e7fbb-dfb3-43a0-b5c9-1b7d44396642")
        assertTrue(plan.port in 6100..6698)
        assertEquals(0, plan.port % 2)
        assertTrue(plan.url!!.contains(":" + plan.port + "/vnc_lite.html"))
        assertFalse(plan.startScript!!.contains("127.0.0.1:6080"))
        assertFalse(plan.startScript!!.contains(":99"))
        assertTrue(plan.startScript!!.contains("XDG_RUNTIME_DIR=/run/airko-"))
        // /tmp 下所有 X socket 的全局删除必须去掉（运行时目录已隔离）
        assertFalse(plan.startScript!!.contains("/tmp/.X11-unix/X*"))
        assertFalse(plan.stopScript!!.contains("airko-ws.py.*:6080"))
        // 原始脚本里引用的 5900 RFB 口也要被替换
        assertFalse(plan.startScript!!.contains("5900"))
    }

    @Test
    fun `different workspaces get different resources`() {
        val a = WorkspaceDesktopCatalog.planForWorkspace(vncPlan(), "workspace-a")
        val b = WorkspaceDesktopCatalog.planForWorkspace(vncPlan(), "workspace-b")
        assertNotEquals(a.port, b.port)
        assertNotEquals(a.startScript, b.startScript)
    }

    @Test
    fun `non vnc plans are untouched`() {
        val plan = WorkspaceDesktopCatalog.planForWorkspace(
            vncPlan().copy(port = WorkspaceDesktopCatalog.PORT_CODE_SERVER, url = "http://127.0.0.1:8081/"),
            "any",
        )
        assertEquals(WorkspaceDesktopCatalog.PORT_CODE_SERVER, plan.port)
        assertEquals("http://127.0.0.1:8081/", plan.url)
    }

    @Test
    fun `gnome scripts stop by pidfile instead of global pkill`() {
        val plan = WorkspaceDesktopCatalog.plan(WorkspaceDesktop.GNOME, WorkspacePackageManager.APT)!!
        val start = plan.startScript!!
        val stop = plan.stopScript!!
        assertTrue(start.contains("/tmp/airko-ws.pid"))
        assertTrue(start.contains("/tmp/airko-xvnc.pid"))
        assertTrue(start.contains("/tmp/airko-gnome-shell.pid"))
        assertTrue(start.contains("/tmp/airko-sysbus.pid"))
        // 旧进程 SIGTERM 后要等待并 SIGKILL 兜底，避免新 Xvfb 撞 "Server is already active"
        assertTrue(start.contains("pkill -9 -f"))
        assertTrue(start.contains("pgrep -f --"))
        assertTrue(stop.contains("/tmp/airko-gnome-shell.pid"))
        assertFalse("stop 脚本不得全局杀 gnome-shell", stop.contains("pkill -f -- 'gnome-shell'"))
        assertFalse("stop 脚本不得全局杀 dbus-daemon", stop.contains("dbus-daemon --syslog"))
        // 端口占位符会在 planForWorkspace 里替换成本工作区端口
        val iso = WorkspaceDesktopCatalog.planForWorkspace(plan, "ws")
        assertFalse(iso.stopScript!!.contains("airko-ws.py.*:6080"))
        assertFalse(iso.stopScript!!.contains("-rfbport 5900"))
    }
}

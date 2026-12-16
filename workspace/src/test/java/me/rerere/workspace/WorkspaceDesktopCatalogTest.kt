package me.rerere.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 桌面方案脚本生成的纯逻辑测试: 不发任何网络请求, 也不起 proot。
 *
 * W0 后只保留 code-server 与不启用桌面。
 */
class WorkspaceDesktopCatalogTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ---------------------------------------------------------------- 标识解析

    @Test
    fun `fromId falls back to none`() {
        assertEquals(WorkspaceDesktop.CODE_SERVER, WorkspaceDesktop.fromId("code-server"))
        assertEquals(WorkspaceDesktop.NONE, WorkspaceDesktop.fromId("none"))
        // 旧版本落库的已移除方案/脏数据一律回退为不启用桌面
        listOf("novnc", "jupyter", "gnome", "niri", "kde", "cinnamon", "hyprland", "custom").forEach {
            assertEquals("$it 应回退为 none", WorkspaceDesktop.NONE, WorkspaceDesktop.fromId(it))
        }
        assertEquals(WorkspaceDesktop.NONE, WorkspaceDesktop.fromId("CODE_SERVER"))
        assertEquals(WorkspaceDesktop.NONE, WorkspaceDesktop.fromId(null))
        assertEquals(WorkspaceDesktop.NONE, WorkspaceDesktop.fromId(""))
    }

    @Test
    fun `desktop ids are the values stored in the database`() {
        // 这些字符串会原样落进 Room 的 workspaces.desktop 列, 改名等于破坏已存库的数据
        assertEquals("none", WorkspaceDesktop.NONE.id)
        assertEquals("code-server", WorkspaceDesktop.CODE_SERVER.id)
        assertEquals(listOf("none", "code-server"), WorkspaceDesktop.entries.map { it.id })
        assertEquals(WorkspaceDesktop.entries.size, WorkspaceDesktop.entries.map { it.id }.toSet().size)
    }

    @Test
    fun `fromDistro maps only supported distros`() {
        assertEquals(
            WorkspacePackageManager.APT,
            WorkspacePackageManager.fromDistro(RootfsDistroCatalog.ID_UBUNTU),
        )
        assertEquals(
            WorkspacePackageManager.APT,
            WorkspacePackageManager.fromDistro(RootfsDistroCatalog.ID_DEBIAN),
        )
        assertEquals(WorkspacePackageManager.UNKNOWN, WorkspacePackageManager.fromDistro("gentoo"))
        assertEquals(WorkspacePackageManager.UNKNOWN, WorkspacePackageManager.fromDistro(null))
    }

    @Test
    fun `detectPackageManager reads real binaries from the rootfs`() {
        val apkRootfs = tmp.newFolder("apk-rootfs")
        File(apkRootfs, "sbin").mkdirs()
        File(apkRootfs, "sbin/apk").writeText("")
        assertEquals(WorkspacePackageManager.APK, WorkspaceDesktopCatalog.detectPackageManager(apkRootfs))

        val ubuntu = tmp.newFolder("ubuntu")
        File(ubuntu, "usr/bin").mkdirs()
        File(ubuntu, "usr/bin/apt-get").writeText("")
        assertEquals(WorkspacePackageManager.APT, WorkspaceDesktopCatalog.detectPackageManager(ubuntu))

        val pacmanRootfs = tmp.newFolder("pacman-rootfs")
        File(pacmanRootfs, "usr/bin").mkdirs()
        File(pacmanRootfs, "usr/bin/pacman").writeText("")
        assertEquals(WorkspacePackageManager.PACMAN, WorkspaceDesktopCatalog.detectPackageManager(pacmanRootfs))

        val dnfRootfs = tmp.newFolder("dnf-rootfs")
        File(dnfRootfs, "usr/bin").mkdirs()
        File(dnfRootfs, "usr/bin/dnf").writeText("")
        assertEquals(WorkspacePackageManager.DNF, WorkspaceDesktopCatalog.detectPackageManager(dnfRootfs))

        // 目录存在但没有包管理器 (老 rootfs / 手工粘贴的镜像)
        assertEquals(
            WorkspacePackageManager.UNKNOWN,
            WorkspaceDesktopCatalog.detectPackageManager(tmp.newFolder("bare")),
        )
        // 目录根本不存在
        assertEquals(
            WorkspacePackageManager.UNKNOWN,
            WorkspaceDesktopCatalog.detectPackageManager(File(tmp.root, "nope")),
        )
    }

    // ---------------------------------------------------------------- 端口与地址

    @Test
    fun `plans never use the port of the app web server`() {
        WorkspaceDesktop.entries.forEach { desktop ->
            val plan = WorkspaceDesktopCatalog.plan(desktop, WorkspacePackageManager.APT)
            assertTrue(
                "$desktop must not bind 8080",
                plan == null || plan.port != 8080,
            )
        }
        assertEquals(8081, WorkspaceDesktopCatalog.PORT_CODE_SERVER)
    }

    @Test
    fun `urlFor only accepts valid ports`() {
        assertEquals("http://127.0.0.1:8081/", WorkspaceDesktopCatalog.urlFor(8081))
        assertNull(WorkspaceDesktopCatalog.urlFor(0))
        assertNull(WorkspaceDesktopCatalog.urlFor(-1))
        assertNull(WorkspaceDesktopCatalog.urlFor(65536))
        assertTrue(WorkspaceDesktopCatalog.isValidPort(65535))
        assertFalse(WorkspaceDesktopCatalog.isValidPort(0))
    }

    @Test
    fun `isLocalUrl only trusts loopback hosts`() {
        assertTrue(WorkspaceDesktopCatalog.isLocalUrl("http://127.0.0.1:8081/"))
        assertTrue(WorkspaceDesktopCatalog.isLocalUrl("http://localhost:3000/"))
        assertTrue(WorkspaceDesktopCatalog.isLocalUrl("http://[::1]:8080/"))
        assertFalse(WorkspaceDesktopCatalog.isLocalUrl("http://192.168.1.5:8081/"))
        assertFalse(WorkspaceDesktopCatalog.isLocalUrl("https://example.com/"))
        // 127.0.0.1 后面跟别的数字不是回环地址
        assertFalse(WorkspaceDesktopCatalog.isLocalUrl("http://127.0.0.10:8081/"))
        assertFalse(WorkspaceDesktopCatalog.isLocalUrl(null))
        assertFalse(WorkspaceDesktopCatalog.isLocalUrl(""))
        assertFalse(WorkspaceDesktopCatalog.isLocalUrl("not a url"))
    }

    // ---------------------------------------------------------------- 状态推导

    @Test
    fun `statusOf walks from not configured to running`() {
        val desktop = WorkspaceDesktop.CODE_SERVER
        assertEquals(
            WorkspaceDesktopStatus.NOT_CONFIGURED,
            WorkspaceDesktopCatalog.statusOf(WorkspaceDesktop.NONE, true, true, true),
        )
        assertEquals(
            WorkspaceDesktopStatus.ROOTFS_MISSING,
            WorkspaceDesktopCatalog.statusOf(desktop, rootfsReady = false, installed = false, running = false),
        )
        assertEquals(
            WorkspaceDesktopStatus.NOT_INSTALLED,
            WorkspaceDesktopCatalog.statusOf(desktop, rootfsReady = true, installed = false, running = false),
        )
        assertEquals(
            WorkspaceDesktopStatus.INSTALLED,
            WorkspaceDesktopCatalog.statusOf(desktop, rootfsReady = true, installed = true, running = false),
        )
        assertEquals(
            WorkspaceDesktopStatus.RUNNING,
            WorkspaceDesktopCatalog.statusOf(desktop, rootfsReady = true, installed = true, running = true),
        )
    }

    @Test
    fun `statusOf treats missing probe as installed`() {
        // 没有可探测的安装结果 (installed == null) 不该显示成「未安装」
        assertEquals(
            WorkspaceDesktopStatus.INSTALLED,
            WorkspaceDesktopCatalog.statusOf(
                WorkspaceDesktop.CODE_SERVER,
                rootfsReady = true,
                installed = null,
                running = false,
            ),
        )
        // 正在运行时, 即使探测说没装 (例如用户自己起的服务), 也以运行状态为准
        assertEquals(
            WorkspaceDesktopStatus.RUNNING,
            WorkspaceDesktopCatalog.statusOf(
                WorkspaceDesktop.CODE_SERVER,
                rootfsReady = true,
                installed = false,
                running = true,
            ),
        )
    }

    // ---------------------------------------------------------------- 方案生成

    @Test
    fun `none has no plan`() {
        assertNull(WorkspaceDesktopCatalog.plan(WorkspaceDesktop.NONE, WorkspacePackageManager.APK))
        assertEquals(
            WorkspaceDesktopStatus.NOT_CONFIGURED,
            WorkspaceDesktopCatalog.statusOf(WorkspaceDesktop.NONE, false, null, false),
        )
    }

    @Test
    fun `code-server plan downloads the official tarball inside the rootfs`() {
        val plan = WorkspaceDesktopCatalog.plan(
            WorkspaceDesktop.CODE_SERVER,
            WorkspacePackageManager.APT,
        )!!
        assertNotNull(plan.installScript)
        assertEquals(8081, plan.port)
        assertEquals("http://127.0.0.1:8081/", plan.url)
        assertNotNull(plan.sizeHintBytes)
        assertNotNull(plan.installMinutes)
        // 由宿主侧 stat 即可判断安装结果, 省掉一次 proot 探测
        assertEquals("root/.airko/code-server/bin/code-server", plan.hostProbePath)

        val install = plan.installScript!!
        assertTrue(install.contains("api.github.com/repos/coder/code-server/releases/latest"))
        assertTrue(install.contains("code-server-\$version-linux-\$asset.tar.gz"))
        assertTrue(install.contains("AIRKO_DESKTOP_DOWNLOAD_MIRROR"))
        assertTrue(install.contains("AIRKO_DESKTOP_VERSION"))
        // 架构按 uname 选择, 不是按 App 的 ABI 猜
        assertTrue(install.contains("uname -m"))
        // musl rootfs 需要兼容层
        assertTrue(install.contains("gcompat"))
        // 装完的落点在 rootfs 的 $HOME 下
        assertTrue(install.contains("\$HOME/.airko/code-server"))
        assertTrue(install.contains("ln -sf"))

        // 启动: 只绑回环 + 无认证 + 关遥测; 日志重定向到固定路径
        val start = plan.startScript!!
        assertTrue(start.contains("nohup"))
        assertTrue(start.contains("--bind-addr 127.0.0.1:8081"))
        assertTrue(start.contains("--auth none"))
        assertTrue(start.contains(WorkspaceDesktopCatalog.LOG_PATH))
        assertFalse(start.contains("0.0.0.0"))
        assertFalse(start.contains("8080"))

        val stop = plan.stopScript!!
        assertTrue(stop.contains("pkill -f"))
        assertTrue(stop.contains("code-server"))

        val probe = plan.probeScript!!
        assertTrue(probe.contains("code-server --version"))
    }

    @Test
    fun `code-server plan is independent of the detected package manager`() {
        val apt = WorkspaceDesktopCatalog.plan(WorkspaceDesktop.CODE_SERVER, WorkspacePackageManager.APT)!!
        val unknown = WorkspaceDesktopCatalog.plan(WorkspaceDesktop.CODE_SERVER, WorkspacePackageManager.UNKNOWN)!!
        assertEquals(apt.installScript, unknown.installScript)
        assertEquals(apt.startScript, unknown.startScript)
        assertEquals(apt.port, unknown.port)
    }

    @Test
    fun `log paths stay inside the rootfs tmp`() {
        assertEquals("/tmp/airko-desktop.log", WorkspaceDesktopCatalog.LOG_PATH)
        assertEquals("/tmp/airko-desktop-install.log", WorkspaceDesktopCatalog.INSTALL_LOG_PATH)
        assertTrue(WorkspaceDesktopCatalog.LOG_TAIL_BYTES > 0)
    }

    @Test
    fun `each workspace gets an isolated loopback code-server port`() {
        val ports = (1..20).map { WorkspaceDesktopCatalog.codeServerPortForWorkspace("workspace-$it") }
        ports.forEach { port ->
            assertTrue("port $port should be in the dedicated range", port in 18081..18180)
        }
        assertTrue("distinct workspace ids should map to multiple ports", ports.distinct().size > 10)
        assertNotEquals(8081, WorkspaceDesktopCatalog.codeServerPortForWorkspace("workspace-1"))

        val port = 18091
        val plan = WorkspaceDesktopCatalog.plan(
            WorkspaceDesktop.CODE_SERVER,
            WorkspacePackageManager.APT,
            codeServerPort = port,
        )!!
        assertEquals(port, plan.port)
        assertEquals("http://127.0.0.1:$port/", plan.url)
        assertTrue(plan.startScript!!.contains("--bind-addr 127.0.0.1:$port"))
        assertTrue(plan.startScript!!.contains("code-server"))
        assertTrue(plan.stopScript!!.contains("code-server.*--bind-addr 127.0.0.1:$port"))
        // Stop script must never use the old global pattern that would kill other workspaces.
        assertFalse(plan.stopScript!!.contains("pkill -f -- \"\$HOME/.airko/code-server\""))
    }
}

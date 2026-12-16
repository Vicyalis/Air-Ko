package me.rerere.workspace

import java.io.File
import java.net.URI

/**
 * 工作区桌面方案。
 *
 * 只支持 code-server 与不启用桌面。 [id] 直接落进 Room 的 `workspaces.desktop` 列,
 * 是稳定标识, 不要改名。
 */
enum class WorkspaceDesktop(val id: String) {
    NONE("none"),
    CODE_SERVER("code-server"),
    ;

    companion object {
        /** 反序列化: 数据库里可能是旧值或脏数据, 一律退回 [NONE] */
        fun fromId(id: String?): WorkspaceDesktop = entries.firstOrNull { it.id == id } ?: NONE
    }
}

/**
 * rootfs 内可用的包管理器, 决定安装脚本用哪套命令。
 *
 * 不看发行版名字: 用户可能自己粘贴任意 rootfs 地址, 只能按真实二进制探测。
 */
enum class WorkspacePackageManager {
    APK,
    APT,
    PACMAN,
    DNF,
    UNKNOWN,
    ;

    companion object {
        /** 按 [RootfsDistroCatalog] 里已收录的发行版 id 映射 (列表页/测试用) */
        fun fromDistro(distroId: String?): WorkspacePackageManager = when (distroId) {
            RootfsDistroCatalog.ID_UBUNTU, RootfsDistroCatalog.ID_DEBIAN -> APT
            else -> UNKNOWN
        }
    }
}

/**
 * 桌面方案在「已装 rootfs 的工作区」上的完整执行计划。
 *
 * 所有脚本都在 rootfs 内 (proot) 执行 —— App 自身不下载任何二进制, 这是产品硬约束。
 *
 * @param installScript 安装脚本; null 表示该方案没有安装动作 (不使用桌面)
 * @param probeScript 安装结果探测脚本, 退出码 0 才算装好; null 表示没有可探测的安装结果
 * @param hostProbePath 可选的「相对 rootfs 根」的文件路径。命中即可判定为已安装，
 *   不必为此起一个 proot（code-server 的探测原本要 2.5~5 秒）
 * @param startScript 启动脚本, 内部自己 nohup 并重定向到 [WorkspaceDesktopCatalog.LOG_PATH]
 * @param stopScript 停止脚本, 只负责发信号; 是否真的停了由 App 侧端口探测确认
 * @param port 监听端口; 0 表示未知
 * @param url App 内打开桌面用的地址; 端口未知时为 null
 * @param sizeHintBytes 下载体积估计, 用于让用户在选择方案时就看到代价
 * @param installMinutes 安装耗时估计 (分钟)
 */
data class WorkspaceDesktopPlan(
    val desktop: WorkspaceDesktop,
    val packageManager: WorkspacePackageManager,
    val installScript: String?,
    val probeScript: String?,
    val startScript: String?,
    val stopScript: String?,
    val port: Int,
    val url: String?,
    val sizeHintBytes: Long?,
    val installMinutes: Int?,
    val hostProbePath: String? = null,
)

/** 桌面在 UI 上的状态, 由 [WorkspaceDesktopCatalog.statusOf] 从探测结果推导 */
enum class WorkspaceDesktopStatus {
    /** 工作区没有配置桌面方案 */
    NOT_CONFIGURED,

    /** 配了方案, 但 rootfs 还没装 */
    ROOTFS_MISSING,

    /** rootfs 装好了, 桌面还没装 */
    NOT_INSTALLED,

    /** 装好了, 端口没有在监听 */
    INSTALLED,

    /** 端口能响应 HTTP, 认为正在运行 */
    RUNNING,
}

/**
 * 桌面方案脚本生成器 (纯逻辑, 不发任何网络请求)。
 *
 * 约定:
 * - 端口只绑 127.0.0.1。App 自己的 WebServer 占用 8080, 任何方案都不许用 8080。
 * - 所有下载都在 rootfs 内进行 (curl/wget/包管理器), App 只负责投递脚本、读日志、探测端口。
 * - 日志固定写到 [LOG_PATH] / [INSTALL_LOG_PATH], App 从 rootfs 的 /tmp 里原样读出来给用户看。
 */
object WorkspaceDesktopCatalog {
    const val PORT_CODE_SERVER = 8081

    /**
     * W3（第 4 条，底层连接优化）：多工作区各自使用 18081..18180 的独立回环端口，
     * 不再共用 8081。停止/探测只针对自己的端口，避免第二个工作区抢端口或把第一个的进程杀掉。
     * 旧默认 8081 保留给测试与旧路径默认值；仓库的 desktopPlan 会传入按 workspace id 派生的端口。
     */
    const val CODE_SERVER_PORT_RANGE_START = 18081
    const val CODE_SERVER_PORT_RANGE_SIZE = 100

    fun codeServerPortForWorkspace(workspaceId: String): Int =
        CODE_SERVER_PORT_RANGE_START + (workspaceId.hashCode() and 0x7fffffff) % CODE_SERVER_PORT_RANGE_SIZE

    /** api.github.com 不可达时回退的 code-server 版本（可在安装脚本里用 AIRKO_DESKTOP_VERSION 覆盖）。 */
    const val PINNED_CODE_SERVER_VERSION = "4.141.0"

    /** rootfs 内的工作日志路径 (启动脚本重定向到这里) */
    const val LOG_PATH = "/tmp/airko-desktop.log"

    /** rootfs 内的安装日志路径 (App 包装安装命令时重定向到这里) */
    const val INSTALL_LOG_PATH = "/tmp/airko-desktop-install.log"

    /**
     * 安装脚本给 App 打的下载进度标记行: `[airko-dl] <已下载字节> <总字节>`
     * (总字节为 0 表示服务器没给 Content-Length, App 只显示已下载量)。
     */
    const val DOWNLOAD_PROGRESS_PREFIX = "[airko-dl]"

    /** code-server 的安装目录 (rootfs 内) */
    const val CODE_SERVER_HOME = "\$HOME/.airko/code-server"

    /** 读日志尾部时最多给 UI 多少字节: apt 的输出能到几十 MB, 全读会撑爆内存 */
    const val LOG_TAIL_BYTES = RootfsLogTail.DEFAULT_MAX_BYTES

    private val APK_PATHS = listOf("sbin/apk", "usr/sbin/apk", "bin/apk", "usr/bin/apk")
    private val APT_PATHS = listOf("usr/bin/apt-get", "bin/apt-get")
    private val PACMAN_PATHS = listOf("usr/bin/pacman", "bin/pacman")
    private val DNF_PATHS = listOf("usr/bin/dnf", "bin/dnf", "usr/bin/dnf5", "bin/dnf5")

    /** rootfs 里真实存在的包管理器; apk/apt-get/pacman 都是普通可执行文件, 宿主侧 exists() 可靠 */
    fun detectPackageManager(linuxDir: File): WorkspacePackageManager {
        if (!linuxDir.isDirectory) return WorkspacePackageManager.UNKNOWN
        return when {
            APK_PATHS.any { File(linuxDir, it).exists() } -> WorkspacePackageManager.APK
            APT_PATHS.any { File(linuxDir, it).exists() } -> WorkspacePackageManager.APT
            PACMAN_PATHS.any { File(linuxDir, it).exists() } -> WorkspacePackageManager.PACMAN
            DNF_PATHS.any { File(linuxDir, it).exists() } -> WorkspacePackageManager.DNF
            else -> WorkspacePackageManager.UNKNOWN
        }
    }

    /** 方案的下载体量估计 (与发行版无关, 选择方案时就要展示) */
    fun sizeHintBytes(desktop: WorkspaceDesktop): Long? = when (desktop) {
        // code-server 官方 linux tarball (含 node) 实测约 240 MB
        WorkspaceDesktop.CODE_SERVER -> 240L * 1024 * 1024
        WorkspaceDesktop.NONE -> null
    }

    /** 安装耗时估计, 按手机上的「下载 + 解包 + 装依赖」估算 */
    fun installMinutes(desktop: WorkspaceDesktop): Int? = when (desktop) {
        WorkspaceDesktop.CODE_SERVER -> 5
        WorkspaceDesktop.NONE -> null
    }

    fun isValidPort(port: Int): Boolean = port in 1..65535

    /** 桌面在 App 内打开时的地址, 只可能是回环地址 */
    fun urlFor(port: Int): String? =
        if (isValidPort(port)) "http://127.0.0.1:$port/" else null

    /**
     * WebView 只允许加载回环地址: 桌面方案监听在本机, 页内 JS 跑在 shell 旁边,
     * 一旦跟随链接跳到公网, 等于把一个可执行的浏览器指向外部站点。
     */
    fun isLocalUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { URI(url).host }.getOrNull() ?: return false
        val normalized = host.removePrefix("[").removeSuffix("]")
        return normalized.equals("127.0.0.1", ignoreCase = true) ||
            normalized.equals("localhost", ignoreCase = true) ||
            normalized == "::1"
    }

    /** 由探测结果推导 UI 状态; installed == null 表示该方案没有安装步骤, 视为已就绪 */
    fun statusOf(
        desktop: WorkspaceDesktop,
        rootfsReady: Boolean,
        installed: Boolean?,
        running: Boolean,
    ): WorkspaceDesktopStatus = when {
        desktop == WorkspaceDesktop.NONE -> WorkspaceDesktopStatus.NOT_CONFIGURED
        !rootfsReady -> WorkspaceDesktopStatus.ROOTFS_MISSING
        running -> WorkspaceDesktopStatus.RUNNING
        installed == false -> WorkspaceDesktopStatus.NOT_INSTALLED
        else -> WorkspaceDesktopStatus.INSTALLED
    }

    /**
     * 生成方案脚本。
     *
     * @param packageManager 由 [detectPackageManager] 探测得到; 仅用于计划描述, 保留给后续扩展。
     */
    fun plan(
        desktop: WorkspaceDesktop,
        packageManager: WorkspacePackageManager,
        codeServerPort: Int = PORT_CODE_SERVER,
    ): WorkspaceDesktopPlan? = when (desktop) {
        WorkspaceDesktop.NONE -> null

        WorkspaceDesktop.CODE_SERVER -> WorkspaceDesktopPlan(
            desktop = desktop,
            packageManager = packageManager,
            installScript = codeServerInstallScript(),
            probeScript = CODE_SERVER_PROBE,
            // 安装脚本固定装到 $HOME/.airko/code-server（HOME=/root），宿主侧 stat 即可
            hostProbePath = "root/.airko/code-server/bin/code-server",
            startScript = codeServerStartScript(codeServerPort),
            stopScript = codeServerStopScript(codeServerPort),
            port = codeServerPort,
            url = urlFor(codeServerPort),
            sizeHintBytes = sizeHintBytes(desktop),
            installMinutes = installMinutes(desktop),
        )
    }

    // ---------------------------------------------------------------- code-server

    /**
     * 官方 standalone tarball 的资源名里带版本号 (code-server-<版本>-linux-<架构>.tar.gz),
     * 所以不能用 releases/latest/download/<固定文件名> 这种地址, 得先解析最新 tag。
     *
     * 国内加速: 下载地址前缀由 `AIRKO_DESKTOP_DOWNLOAD_MIRROR` 提供 (例如 https://gh-proxy.com/);
     * api.github.com 不通时用 `AIRKO_DESKTOP_VERSION=4.141.0` 直接指定版本, 跳过解析。
     */
    /**
     * 保证 rootfs 里有 curl + CA 证书（Ubuntu/Debian 最小 rootfs 两样都没有）。
     * 幂等：已装过再跑也只是 apt 的 no-op。
     */
    private val ENSURE_DOWNLOAD_TOOLS = script(
        "if command -v apt-get >/dev/null 2>&1; then",
        "  export DEBIAN_FRONTEND=noninteractive",
        "  apt-get update && apt-get install -y --no-install-recommends curl ca-certificates procps",
        "  command -v update-ca-certificates >/dev/null 2>&1 && update-ca-certificates || true",
        "elif command -v apk >/dev/null 2>&1; then",
        "  apk add --no-cache curl ca-certificates",
        "elif command -v pacman >/dev/null 2>&1; then",
        "  pacman -Sy --noconfirm curl ca-certificates",
        "elif command -v dnf >/dev/null 2>&1; then",
        "  dnf install -y curl ca-certificates procps-ng",
        "fi",
    )

    /**
     * 带进度输出的下载函数 (curl 版), 在 rootfs 里定义成 shell 函数。
     *
     * 原来直接前台 `curl -fsSL`, 下载 100+ MB 期间一条日志都没有, 用户判断不了是不是卡住了;
     * 而前台 curl 的进度只在同一条回车刷新的行里, 日志尾巴没法解析。所以这里把下载挪到后台,
     * 每秒打一行「已下载字节 总字节」(见 [DOWNLOAD_PROGRESS_PREFIX]) 给 App 解析出百分比。
     * 总字节来自 HEAD 请求的 Content-Length; 拿不到 (服务器不给或 HEAD 被拒) 就记 0。
     */
    private fun curlDownloadHelperLines(indent: String): Array<String> {
        val dollar = '$'
        return arrayOf(
            "${indent}airko_download() {",
            "${indent}  airko_dl_url=\"${dollar}1\"; airko_dl_dest=\"${dollar}2\"",
            "${indent}  airko_dl_total=${dollar}(curl -fsSIL --connect-timeout 8 -m 20 \"${dollar}airko_dl_url\" 2>/dev/null | tr -d '\\r' | " +
                "sed -n 's/^[Cc]ontent-[Ll]ength: *//p' | tail -n 1)",
            "${indent}  case \"${dollar}airko_dl_total\" in ''|*[!0-9]*) airko_dl_total=0 ;; esac",
            "${indent}  curl -fsSL --connect-timeout 12 -m 3600 --retry 1 \"${dollar}airko_dl_url\" -o \"${dollar}airko_dl_dest\" &",
            "${indent}  airko_dl_pid=${dollar}!",
            "${indent}  airko_dl_n=0",
            "${indent}  while kill -0 \"${dollar}airko_dl_pid\" 2>/dev/null && [ \"${dollar}airko_dl_n\" -lt 21600 ]; do",
            "${indent}    airko_dl_size=${dollar}(wc -c < \"${dollar}airko_dl_dest\" 2>/dev/null || echo 0)",
            "${indent}    echo \"$DOWNLOAD_PROGRESS_PREFIX ${dollar}airko_dl_size ${dollar}airko_dl_total\"",
            "${indent}    sleep 1",
            "${indent}    airko_dl_n=${dollar}((airko_dl_n + 1))",
            "${indent}  done",
            "${indent}  wait \"${dollar}airko_dl_pid\"",
            "${indent}}",
            "${indent}airko_fetch() { curl -fsSL \"${dollar}1\"; }",
        )
    }

    /** wget 版下载函数: wget 不方便先取总大小, 总字节一律 0 (App 只显示已下载量) */
    private fun wgetDownloadHelperLines(indent: String): Array<String> {
        val dollar = '$'
        return arrayOf(
            "${indent}airko_download() {",
            "${indent}  airko_dl_url=\"${dollar}1\"; airko_dl_dest=\"${dollar}2\"",
            "${indent}  wget -q -T 15 -O \"${dollar}airko_dl_dest\" \"${dollar}airko_dl_url\" &",
            "${indent}  airko_dl_pid=${dollar}!",
            "${indent}  airko_dl_n=0",
            "${indent}  while kill -0 \"${dollar}airko_dl_pid\" 2>/dev/null && [ \"${dollar}airko_dl_n\" -lt 21600 ]; do",
            "${indent}    airko_dl_size=${dollar}(wc -c < \"${dollar}airko_dl_dest\" 2>/dev/null || echo 0)",
            "${indent}    echo \"$DOWNLOAD_PROGRESS_PREFIX ${dollar}airko_dl_size 0\"",
            "${indent}    sleep 1",
            "${indent}    airko_dl_n=${dollar}((airko_dl_n + 1))",
            "${indent}  done",
            "${indent}  wait \"${dollar}airko_dl_pid\"",
            "${indent}}",
            "${indent}airko_fetch() { wget -q -O - \"${dollar}1\"; }",
        )
    }

    private fun codeServerInstallScript(): String {
        val dollar = '$'
        return script(
            "set -e",
            "case \"${dollar}(uname -m)\" in",
            "  x86_64|amd64) asset=amd64 ;;",
            "  aarch64|arm64) asset=arm64 ;;",
            "  *) echo \"code-server has no build for ${dollar}(uname -m)\"; exit 1 ;;",
            "esac",
            "",
            // Ubuntu/Debian 的最小 rootfs 里没有 curl，也没有 CA 证书（curl 会报 error 77）：先补齐
            "echo \"ensuring curl + ca-certificates...\"",
            ENSURE_DOWNLOAD_TOOLS,
            "",
            "if command -v curl >/dev/null 2>&1; then",
            *curlDownloadHelperLines(indent = "  "),
            "elif command -v wget >/dev/null 2>&1; then",
            *wgetDownloadHelperLines(indent = "  "),
            "else",
            "  echo \"curl or wget is required to download code-server\"",
            "  exit 1",
            "fi",
            "",
            "version=\"${dollar}{AIRKO_DESKTOP_VERSION:-}\"",
            "version=\"${dollar}{version#v}\"",
            "if [ -z \"${dollar}version\" ]; then",
            "  tag=\"${dollar}(airko_fetch \"https://api.github.com/repos/coder/code-server/releases/latest\" | " +
                "sed -n 's/.*\"tag_name\": *\"\\([^\"]*\\)\".*/\\1/p' | head -n 1)\"",
            "  version=\"${dollar}{tag#v}\"",
            "fi",
            "if [ -z \"${dollar}version\" ]; then",
            // 国内访问 api.github.com 经常不通：退回一个固定版本，至少还能从 releases 下到文件
            "  version=\"$PINNED_CODE_SERVER_VERSION\"",
            "  echo \"cannot resolve the latest code-server version (api.github.com unreachable?); " +
                "falling back to ${dollar}version - set AIRKO_DESKTOP_VERSION to override\"",
            "fi",
            "",
            "target=\"${dollar}HOME/.airko/code-server\"",
            "work=\"${dollar}HOME/.airko/.code-server-download\"",
            "rm -rf \"${dollar}target\" \"${dollar}work\"",
            "mkdir -p \"${dollar}work\"",
            "mirror=\"${dollar}{AIRKO_DESKTOP_DOWNLOAD_MIRROR:-}\"",
            "base=\"https://github.com/coder/code-server/releases/download/v${dollar}version/" +
                "code-server-${dollar}version-linux-${dollar}asset.tar.gz\"",
            "# 国内 github.com 常被阻断：未显式配置镜像时按顺序探测直连 / ghfast / ghproxy",
            "if [ -n \"${dollar}mirror\" ]; then",
            "  candidates=\"${dollar}{mirror}${dollar}{base}\"",
            "else",
            "  candidates=\"${dollar}{base} https://ghfast.top/${dollar}{base} https://ghproxy.net/${dollar}{base}\"",
            "fi",
            "downloaded=0",
            "for __airko_candidate in ${dollar}candidates; do",
            "  echo \"trying ${dollar}__airko_candidate\"",
            "  if airko_download \"${dollar}__airko_candidate\" \"${dollar}work/code-server.tar.gz\"; then",
            "    __airko_size=${dollar}(wc -c < \"${dollar}work/code-server.tar.gz\" 2>/dev/null || echo 0)",
            "    if [ \"${dollar}__airko_size\" -gt 1000000 ]; then",
            "      downloaded=1",
            "      break",
            "    fi",
            "    echo \"download too small (${dollar}{__airko_size} bytes), trying next mirror\"",
            "  fi",
            "done",
            "if [ \"${dollar}downloaded\" != \"1\" ]; then",
            "  echo \"failed to download code-server from all mirrors\"; exit 1",
            "fi",
            "tar -xzf \"${dollar}work/code-server.tar.gz\" -C \"${dollar}work\"",
            "# 解包目录名带版本号, 统一挪到固定路径, 启动脚本才不用再解析版本",
            "mv \"${dollar}work/code-server-${dollar}version-linux-${dollar}asset\" \"${dollar}target\"",
            "rm -rf \"${dollar}work\"",
            "mkdir -p /usr/local/bin",
            "ln -sf \"${dollar}target/bin/code-server\" /usr/local/bin/code-server",
            "",
            "# musl rootfs (用户自行粘贴的地址) 里的 standalone node 需要兼容层, 否则会直接起不来",
            "if command -v apk >/dev/null 2>&1; then",
            "  apk add --no-cache libstdc++ gcompat >/dev/null 2>&1 ||",
            "    echo \"warning: could not install gcompat/libstdc++, code-server may fail to start\"",
            "fi",
            "echo \"code-server installed to ${dollar}target\"",
        )
    }

    private const val CODE_SERVER_PROBE =
        "command -v code-server >/dev/null 2>&1 && code-server --version >/dev/null 2>&1"

    // --auth none 只在这条「只绑回环地址」的前提下安全: 端口不出本机, 没有登录页要过。
    // 谁把 bind-addr 改成 0.0.0.0, 谁就必须同时换回密码认证。
    private fun codeServerStartScript(port: Int): String = script(
        // 预置用户设置：首帧不打开欢迎页/walkthrough、不恢复窗口、不检查更新、少扫文件，
        // code-server 在 proot 里冷启动能省 0.3~1.5 秒（VS Code 的启动期大头是这些后台任务）
        "mkdir -p \"\$HOME/.local/share/code-server/User\"",
        "cat > \"\$HOME/.local/share/code-server/User/settings.json\" <<'AIRKO_SETTINGS_EOF'",
        "{",
        "  \"workbench.startupEditor\": \"none\",",
        "  \"workbench.welcomePage.walkthroughs.openOnInstall\": false,",
        "  \"workbench.tips.enabled\": false,",
        "  \"workbench.enableExperiments\": false,",
        "  \"window.restoreWindows\": \"none\",",
        "  \"security.workspace.trust.enabled\": false,",
        "  \"telemetry.telemetryLevel\": \"off\",",
        "  \"update.mode\": \"none\",",
        "  \"extensions.autoCheckUpdates\": false,",
        "  \"extensions.autoUpdate\": false,",
        "  \"editor.minimap.enabled\": false,",
        "  \"search.followSymlinks\": false,",
        "  \"files.watcherExclude\": { \"**/node_modules/**\": true, \"**/.git/objects/**\": true }",
        "}",
        "AIRKO_SETTINGS_EOF",
        "nohup \"\$HOME/.airko/code-server/bin/code-server\" \\",
        "  --bind-addr 127.0.0.1:$port \\",
        // --trusted-origins *: 反代会重写 Host，VS Code 的 Origin 校验会因此拒绝 WebSocket；
        // 端口只绑回环 + --auth none，放行任意 Origin 不增加实际暴露面
        "  --auth none --disable-telemetry --disable-update-check --disable-workspace-trust \\",
        "  --trusted-origins '*' \\",
        "  /workspace > $LOG_PATH 2>&1 &",
    )

    private fun codeServerStopScript(port: Int): String = script(
        // 只匹配绑定到本工作区端口的 code-server，不能误杀其他工作区的实例。
        "pkill -f -- \"code-server.*--bind-addr 127.0.0.1:$port\" >/dev/null 2>&1 || true",
        // 收尾兜底: 最多等 10 秒让进程自己退, 再强杀
        "for __airko_i in 1 2 3 4 5 6 7 8 9 10; do",
        "  pgrep -f -- \"code-server.*--bind-addr 127.0.0.1:$port\" >/dev/null 2>&1 || break",
        "  sleep 1",
        "done",
        "pkill -9 -f -- \"code-server.*--bind-addr 127.0.0.1:$port\" >/dev/null 2>&1 || true",
    )

    private fun script(vararg lines: String): String = lines.joinToString("\n")
}

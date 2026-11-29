package me.rerere.rikkahub.ui.pages.extensions.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.core.net.toUri
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.workspace.ProotRuntimeLibraries
import me.rerere.workspace.RootfsPatchOptions
import me.rerere.workspace.RootfsPatcher
import me.rerere.workspace.WorkspaceManager
import me.rerere.workspace.WorkspaceProcessControl
import me.rerere.workspace.WorkspaceRuntimeBinds
import java.io.File

/**
 * 会话是否真正活着。
 *
 * Termux 的 [TerminalSession.isRunning] 只看 `mShellPid != -1`：从未启动过的会话
 * （`mShellPid == 0`）也会被误报为「运行中」。判断存活必须带上 pid。
 */
internal val TerminalSession.isAlive: Boolean
    get() = pid > 0 && isRunning

/**
 * 安全地结束会话。
 *
 * Termux 的 [TerminalSession.finishIfRunning] 对未启动的会话（pid 0）也会认为「在运行」，
 * 于是执行 `Os.kill(0, SIGKILL)` —— pid 0 的含义是「调用者所在的整个进程组」，
 * 会把 Air-Ko 自己一起带走（真机症状：启动桌面卡满超时后 App 闪退）。
 * 只有拿到真实 pid 才允许结束；pid 0（未启动）与 -1（已退出）都直接放过。
 */
internal fun TerminalSession.finishIfRunningSafely() {
    if (pid <= 0) return
    // Termux 的 finishIfRunning() 直接 SIGKILL: 而 proot 的 --kill-on-exit 清理只在
    // 它自己正常退出时才跑, SIGKILL 会把整棵 guest 进程树放生。这里改成
    // SIGQUIT -> 宽限 2s -> SIGKILL (异步, 不阻塞调用方)。
    WorkspaceProcessControl.terminatePid(pid)
}

internal fun createWorkspaceTerminalSession(
    context: Context,
    root: String,
    client: TerminalSessionClient,
    shellCompatibilityMode: Boolean,
): TerminalSession {
    val appContext = context.applicationContext
    val workspaceDir = File(File(appContext.filesDir, "workspaces"), root)
    val filesDir = File(workspaceDir, "files")
    val linuxDir = File(workspaceDir, "linux")
    val tempDir = File(workspaceDir, "tmp")
    val skillsDir = File(appContext.filesDir, FileFolders.SKILLS).apply { mkdirs() }
    val builtinSkillsDir = File(appContext.filesDir, FileFolders.BUILTIN_SKILLS).apply { mkdirs() }
    val nativeLibraryDir = File(appContext.applicationInfo.nativeLibraryDir)
    val proot = File(nativeLibraryDir, "libproot_exec.so")
    val loader = File(nativeLibraryDir, "libproot_loader.so")
    val shell = WorkspaceManager.rootfsShell(linuxDir)

    val args = mutableListOf(
        "--root-id",
        "--link2symlink",
        "--kill-on-exit",
        "-r",
        linuxDir.absolutePath,
        "-w",
        WORKSPACE_DIR,
        "-b",
        "${filesDir.absolutePath}:$WORKSPACE_DIR",
        // L2S 替身文件写在 <workspace>/.l2s（宿主机绝对路径）；把 workspace 根按同一
        // 绝对路径挂回 guest，dpkg 解包硬链接（perl-base 升级等）才不会 ENOENT。
        "-b",
        "${workspaceDir.absolutePath}:${workspaceDir.absolutePath}",
        "-b",
        "${skillsDir.absolutePath}:$SKILLS_DIR",
        "-b",
        "${builtinSkillsDir.absolutePath}:$BUILTIN_SKILLS_DIR",
    )
    listOf("/dev", "/proc", "/sys").forEach { path ->
        if (File(path).exists()) {
            args += "-b"
            args += path
        }
    }
    // socket 目录重挂到 App cache 短路径 (AF_UNIX sun_path 108 上限), 必须在 /dev 之后
    val runtimeDir = WorkspaceRuntimeBinds.runtimeDir(appContext.cacheDir, root)
    WorkspaceRuntimeBinds.mounts(runtimeDir, linuxDir).forEach { mount ->
        args += "-b"
        args += "${mount.source.absolutePath}:${mount.target.trimEnd('/')}"
    }
    args += listOf(
        "/usr/bin/env",
        "-i",
        "HOME=/root",
        "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "TERM=xterm-256color",
        "LANG=C.UTF-8",
        "LC_ALL=C.UTF-8",
        "USER=root",
        "SHELL=$shell",
        shell,
    )

    val env = mutableListOf(
        "PROOT_LOADER=${loader.absolutePath}",
        "PROOT_TMP_DIR=${tempDir.absolutePath}",
        "TMPDIR=${tempDir.absolutePath}",
        // link2symlink 产物必须放在 rootfs 外面（linux 的兄弟目录），否则 Ubuntu 的
        // dpkg 备份硬链接会在 guest 里解析不到而报 ENOENT；见 ProotShellRunner 的说明。
        "PROOT_L2S_DIR=${File(workspaceDir, ".l2s").apply { mkdirs() }.absolutePath}",
        // proot 5.x 的 libtalloc / libandroid-shmem（ProotRuntimeLibraries 释放）
        "LD_LIBRARY_PATH=" + (ProotRuntimeLibraries.ensure(appContext)?.absolutePath ?: ""),
    )

    if (shellCompatibilityMode) {
        env += "PROOT_NO_SECCOMP=1"
    }

    return TerminalSession(
        proot.absolutePath,
        filesDir.absolutePath,
        args.toTypedArray(),
        env.toTypedArray(),
        2_000,
        client,
    ).apply {
        mSessionName = root
        // Termux 的 TerminalSession 是惰性启动的：构造器只记参数，真正的 fork/exec
        // （JNI.createSubprocess）发生在 updateSize() → initializeEmulator()，而它只在
        // TerminalView 附着时被触发。AI 会话/预热会话没有视图，不在这里主动初始化的话：
        //   * write() 因 mShellPid == 0 静默丢弃注入的命令（命令永不执行，只能干等超时）；
        //   * isRunning() 把未启动（pid 0）误报为「运行中」；
        //   * finishIfRunning() 随后的 Os.kill(0, SIGKILL) 会杀掉整个进程组，包括 Air-Ko 自己。
        // 先按默认尺寸把它拉起来；之后 TerminalView 附着时 updateSize() 会重设为视图尺寸。
        updateSize(DEFAULT_TERMINAL_COLUMNS, DEFAULT_TERMINAL_ROWS)
    }
}

internal fun prepareWorkspaceTerminalSession(context: Context, root: String) {
    val appContext = context.applicationContext
    val workspaceDir = File(File(appContext.filesDir, "workspaces"), root)
    val linuxDir = File(workspaceDir, "linux")
    File(workspaceDir, "files").mkdirs()
    File(workspaceDir, "tmp").mkdirs()
    File(appContext.filesDir, FileFolders.SKILLS).mkdirs()
    RootfsPatcher().patch(
        linuxDir,
        RootfsPatchOptions(nameservers = appContext.activeDnsServers())
    )
}

internal fun workspaceRootfsReady(context: Context, root: String): Boolean {
    val linuxDir = File(File(File(context.applicationContext.filesDir, "workspaces"), root), "linux")
    return WorkspaceManager.isUsableRootfs(linuxDir)
}

internal class WorkspaceTerminalSessionClient(
    private val context: Context,
) : TerminalSessionClient {
    var terminalView: TerminalView? = null

    // 会话池预热时还不知道会话会被哪个标签页取走, 回调由管理器在挂成标签页时才绑定
    var onTitleUpdated: (String?) -> Unit = {}
    var onFinished: () -> Unit = {}

    override fun onTextChanged(changedSession: TerminalSession) {
        terminalView?.onScreenUpdated()
    }

    override fun onTitleChanged(changedSession: TerminalSession) {
        onTitleUpdated(changedSession.title)
    }

    override fun onSessionFinished(finishedSession: TerminalSession) {
        terminalView?.onScreenUpdated()
        onFinished()
    }

    override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("terminal", text))
    }

    override fun onPasteTextFromClipboard(session: TerminalSession) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(context)
            ?.toString()
            ?: return
        val bytes = text.toByteArray()
        session.write(bytes, 0, bytes.size)
    }

    override fun onBell(session: TerminalSession) = Unit

    override fun onColorsChanged(session: TerminalSession) {
        terminalView?.invalidate()
    }

    override fun onTerminalCursorStateChange(state: Boolean) {
        terminalView?.invalidate()
    }

    override fun getTerminalCursorStyle(): Int =
        TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE

    override fun logError(tag: String, message: String) {
        Log.e(tag, message)
    }

    override fun logWarn(tag: String, message: String) {
        Log.w(tag, message)
    }

    override fun logInfo(tag: String, message: String) {
        Log.i(tag, message)
    }

    override fun logDebug(tag: String, message: String) {
        Log.d(tag, message)
    }

    override fun logVerbose(tag: String, message: String) {
        Log.v(tag, message)
    }

    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
        Log.e(tag, message, e)
    }

    override fun logStackTrace(tag: String, e: Exception) {
        Log.e(tag, "Terminal error", e)
    }
}

internal class WorkspaceTerminalViewClient(
    private val context: Context,
) : TerminalViewClient {
    var terminalView: TerminalView? = null
    var controlDown: Boolean = false
    var altDown: Boolean = false

    override fun onScale(scale: Float): Float = scale.coerceIn(0.8f, 1.25f)

    override fun onSingleTapUp(e: MotionEvent) {
        if (openUrlAtTap(e)) return
        focusAndShowKeyboard()
    }

    /**
     * 检测点击位置是否落在一个 URL 上, 是则用浏览器打开并返回 true.
     * TerminalView 0.118.0 没有内置链接点击, 这里基于 getColumnAndRow() + 屏幕缓冲文本自行实现,
     * 并通过 getLineWrap() 还原被软换行拆开的长 URL.
     */
    private fun openUrlAtTap(e: MotionEvent): Boolean {
        val view = terminalView ?: return false
        if (view.isSelectingText) return false
        val emulator = view.mEmulator ?: return false
        val screen = emulator.getScreen()
        val columns = emulator.mColumns
        val columnAndRow = view.getColumnAndRow(e, true)
        val column = columnAndRow[0]
        val row = columnAndRow[1]
        val rows = emulator.mRows
        val minAccessibleRow = -screen.activeTranscriptRows
        val maxAccessibleRow = rows - 1
        if (column < 0 || column >= columns) return false
        if (row < minAccessibleRow || row > maxAccessibleRow) return false

        // 向上/向下扩展到完整逻辑行(被软换行拆开的行 mLineWrap 为 true).
        // 限制最多扩展 URL_MAX_WRAP_ROWS 行: 真实 URL 跨不了这么多行, 同时避免连续无换行的
        // 长输出导致单次点击遍历整个 transcript.
        val minRow = (row - URL_MAX_WRAP_ROWS).coerceAtLeast(minAccessibleRow)
        val maxRow = (row + URL_MAX_WRAP_ROWS).coerceAtMost(maxAccessibleRow)
        var startRow = row
        while (startRow > minRow && screen.getLineWrap(startRow - 1)) startRow--
        var endRow = row
        while (endRow < maxRow && screen.getLineWrap(endRow)) endRow++

        val line = StringBuilder()
        var tapIndex = -1
        for (r in startRow..endRow) {
            if (r == row) {
                // 用 [0, column] 这段文本的长度精确换算点击字符在本行内的下标, 避免宽字符错位
                tapIndex = line.length + (screen.getSelectedText(0, r, column, r).length - 1).coerceAtLeast(0)
            }
            line.append(screen.getSelectedText(0, r, columns - 1, r))
        }
        if (tapIndex < 0) return false

        val match = URL_REGEX.findAll(line).firstOrNull { tapIndex in it.range } ?: return false
        val url = match.value.trimEnd(*URL_TRAILING_TRIM)
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, url.toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }.getOrElse {
            Log.w("WorkspaceTerminal", "Failed to open url: $url", it)
            false
        }
    }

    fun focusAndShowKeyboard() {
        val view = terminalView ?: return
        val inputMethodManager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        view.post {
            view.requestFocus()
            inputMethodManager.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    override fun shouldBackButtonBeMappedToEscape(): Boolean = false

    override fun shouldEnforceCharBasedInput(): Boolean = true

    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false

    override fun isTerminalViewSelected(): Boolean = true

    override fun copyModeChanged(copyMode: Boolean) = Unit

    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean = false

    override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false

    override fun onLongPress(event: MotionEvent): Boolean = false

    override fun readControlKey(): Boolean = controlDown

    override fun readAltKey(): Boolean = altDown

    override fun readShiftKey(): Boolean = false

    override fun readFnKey(): Boolean = false

    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean = false

    override fun onEmulatorSet() = Unit

    override fun logError(tag: String, message: String) {
        Log.e(tag, message)
    }

    override fun logWarn(tag: String, message: String) {
        Log.w(tag, message)
    }

    override fun logInfo(tag: String, message: String) {
        Log.i(tag, message)
    }

    override fun logDebug(tag: String, message: String) {
        Log.d(tag, message)
    }

    override fun logVerbose(tag: String, message: String) {
        Log.v(tag, message)
    }

    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
        Log.e(tag, message, e)
    }

    override fun logStackTrace(tag: String, e: Exception) {
        Log.e(tag, "Terminal view error", e)
    }
}

/** 会话没有视图附着时使用的初始窗口尺寸；真实尺寸由 TerminalView 附着后修正 */
private const val DEFAULT_TERMINAL_COLUMNS = 80
private const val DEFAULT_TERMINAL_ROWS = 24

private const val WORKSPACE_DIR = "/workspace"
private const val SKILLS_DIR = "/skills"
private const val BUILTIN_SKILLS_DIR = "/builtin_skills"

// 一个 URL 最多还原跨越的软换行行数(向上/向下各算), 足够覆盖任意真实 URL
private const val URL_MAX_WRAP_ROWS = 50

private val URL_REGEX =
    Regex("""(https?|ftp)://[\w\-._~:/?#\[\]@!$&'()*+,;=%]+""", RegexOption.IGNORE_CASE)

// 终端里 URL 后面常跟标点(行尾句号、被括号包裹等), 打开前去掉这些结尾字符
private val URL_TRAILING_TRIM = charArrayOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '\'', '"')

private fun Context.activeDnsServers(): List<String> {
    val connectivityManager =
        getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return emptyList()
    val network = connectivityManager.activeNetwork ?: return emptyList()
    return connectivityManager.getLinkProperties(network)
        ?.dnsServers
        ?.mapNotNull { it.hostAddress }
        .orEmpty()
}

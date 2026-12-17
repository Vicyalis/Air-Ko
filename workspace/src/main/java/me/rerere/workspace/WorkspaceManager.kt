package me.rerere.workspace

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

class WorkspaceManager(
    private val baseDir: File,
    private val config: WorkspaceConfig = WorkspaceConfig(),
    private val shellRunner: WorkspaceShellRunner = HostShellRunner(),
    private val bindMounts: List<WorkspaceBindMount> = emptyList(),
    /** App cache 目录; socket 短路径绑定的宿主落点从这里派生, 见 [WorkspaceRuntimeBinds] */
    private val runtimeBaseDir: File? = null,
) {
    private val fileSystem = WorkspaceFileSystem(config)

    // 每个工作区可单独指向 Android 共享目录；null/缺失表示继续使用 App 私有 files 目录。
    private val sharedDirs = ConcurrentHashMap<String, SharedDir>()

    // 按 target 长度降序, 保证 /a/b 优先于 /a 匹配
    private val sortedBindMounts = bindMounts.sortedByDescending { it.target.trimEnd('/').length }

    init {
        baseDir.mkdirs()
    }

    fun ensureWorkspace(root: String): File {
        val dir = workspaceDir(root)
        filesDir(root).mkdirs()
        linuxDir(root).mkdirs()
        tempDir(root).mkdirs()
        return dir
    }

    fun workspaceDir(root: String): File {
        requireValidRoot(root)
        return File(baseDir, root)
    }

    /** App 私有工作区文件目录；即使配置了共享目录也保留这个路径，便于迁移/回退。 */
    fun privateFilesDir(root: String): File = File(workspaceDir(root), FILES_DIR)

    /**
     * 配置工作区文件区指向 Android 共享目录。
     *
     * [WorkspaceSharedDirMode.BIND] 直接返回共享目录；
     * [WorkspaceSharedDirMode.SYMLINK] 让 App 私有 `files` 成为指向共享目录的符号链接。
     * PRoot 始终绑定共享目录的真实路径，避免 proot 对宿主符号链接处理不一致。
     */
    fun configureSharedDir(root: String, target: File, mode: WorkspaceSharedDirMode) {
        requireValidRoot(root)
        target.mkdirs()
        sharedDirs[root] = SharedDir(target, mode)
        if (mode == WorkspaceSharedDirMode.SYMLINK) {
            ensureSymlink(root, target)
        }
    }

    fun clearSharedDir(root: String) {
        sharedDirs.remove(root)
    }

    fun sharedDir(root: String): SharedDir? = sharedDirs[root]

    fun filesDir(root: String): File {
        val shared = sharedDirs[root]
        if (shared == null) return privateFilesDir(root)
        return when (shared.mode) {
            WorkspaceSharedDirMode.BIND -> shared.path
            WorkspaceSharedDirMode.SYMLINK -> {
                ensureSymlink(root, shared.path) ?: shared.path
            }
        }
    }

    /** PRoot/终端使用真实目录，不把宿主 symlink 交给 proot 解析。 */
    fun shellFilesDir(root: String): File = sharedDirs[root]?.path ?: filesDir(root)

    /**
     * 当前工作区在宿主上的文件区布局，供常驻终端 / AI 会话创建 PRoot 参数。
     *
     * 与 [executeCommand] 使用同一份 [shellFilesDir] / [bindMounts]，避免常驻会话与一次性
     * proot 各自解析共享目录而出现「AI 在 /workspace 看不到挂载目录」的漂移。
     * 共享目录变化后调用方（WorkspaceTerminalSessionManager）必须丢弃旧会话。
     */
    fun runtimeLayout(root: String): WorkspaceRuntimeLayout =
        WorkspaceRuntimeLayout(filesDir = shellFilesDir(root), bindMounts = bindMounts)

    private fun ensureSymlink(root: String, target: File): File? {
        val link = privateFilesDir(root)
        return runCatching {
            if (Files.isSymbolicLink(link.toPath())) {
                val current = link.canonicalFile
                if (current == target.canonicalFile) return@runCatching link
                Files.delete(link.toPath())
            } else if (link.exists()) {
                // 已有真实目录时不擅自删除；调用方应先迁移。这里退回真实目标，避免丢数据。
                return@runCatching null
            }
            link.parentFile?.mkdirs()
            Files.createSymbolicLink(link.toPath(), target.toPath())
            link
        }.getOrNull()
    }

    data class SharedDir(val path: File, val mode: WorkspaceSharedDirMode)

    fun linuxDir(root: String): File = File(workspaceDir(root), LINUX_DIR)

    fun tempDir(root: String): File = File(workspaceDir(root), TEMP_DIR)

    fun hasRootfs(root: String): Boolean = isUsableRootfs(linuxDir(root))

    fun rootfsShell(root: String): String = rootfsShell(linuxDir(root))

    fun deleteWorkspace(root: String): Boolean {
        runtimeDir(root)?.deleteRecursively()
        sharedDirs.remove(root)
        // 删除工作区目录前先摘掉指向 Android 共享目录的符号链接，
        // 否则 deleteRecursively 可能顺着链接删掉用户的共享文件。
        val privateFiles = privateFilesDir(root)
        if (Files.isSymbolicLink(privateFiles.toPath())) {
            runCatching { Files.deleteIfExists(privateFiles.toPath()) }
            if (Files.isSymbolicLink(privateFiles.toPath())) return false
        }
        return workspaceDir(root).deleteRecursively()
    }

    /** 工作区运行期目录 (socket 短路径绑定), 未注入 cacheDir 时为 null */
    fun runtimeDir(root: String): File? =
        runtimeBaseDir?.let { WorkspaceRuntimeBinds.runtimeDir(it, root) }

    fun listFiles(
        root: String,
        path: String = "",
        area: WorkspaceStorageArea = WorkspaceStorageArea.FILES,
    ): List<WorkspaceFileEntry> =
        fileSystem.list(areaDir(root, area), path)

    fun readText(
        root: String,
        path: String,
        charset: Charset = StandardCharsets.UTF_8,
    ): String = fileSystem.readText(filesDir(root), path, charset)

    fun writeText(
        root: String,
        path: String,
        text: String,
        overwrite: Boolean = true,
        charset: Charset = StandardCharsets.UTF_8,
    ): WorkspaceFileEntry = fileSystem.writeText(filesDir(root), path, text, overwrite, charset)

    fun createDirectory(
        root: String,
        path: String,
        area: WorkspaceStorageArea = WorkspaceStorageArea.FILES,
    ): WorkspaceFileEntry = fileSystem.createDirectory(areaDir(root, area), path)

    fun importFile(
        root: String,
        destinationPath: String,
        area: WorkspaceStorageArea = WorkspaceStorageArea.FILES,
        fileName: String,
        inputStream: InputStream,
    ): WorkspaceFileEntry {
        val areaRoot = areaDir(root, area)
        val targetPath = if (destinationPath.isBlank()) fileName else "$destinationPath/$fileName"
        return fileSystem.importBytes(areaRoot, targetPath, inputStream)
    }

    fun fileSize(
        root: String,
        path: String,
        area: WorkspaceStorageArea = WorkspaceStorageArea.FILES,
    ): Long {
        val file = fileSystem.resolve(areaDir(root, area), path)
        require(file.exists()) { "File does not exist: $path" }
        require(file.isFile) { "Path is not a file: $path" }
        return file.length()
    }

    fun resolveFile(
        root: String,
        path: String,
        area: WorkspaceStorageArea = WorkspaceStorageArea.FILES,
    ): File {
        val file = fileSystem.resolve(areaDir(root, area), path)
        require(file.exists()) { "File does not exist: $path" }
        require(file.isFile) { "Path is not a file: $path" }
        return file
    }

    fun exportFile(
        root: String,
        path: String,
        area: WorkspaceStorageArea = WorkspaceStorageArea.FILES,
        outputStream: OutputStream,
    ) {
        val file = fileSystem.resolve(areaDir(root, area), path)
        require(file.exists()) { "File does not exist: $path" }
        require(file.isFile) { "Path is not a file: $path" }
        outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
    }

    /**
     * 把 Rootfs 内的绝对路径映射到宿主机上的真实文件。
     *
     * bind mount 的 source 本身就是 Android 侧的普通目录, 因此 /skills 这类挂载路径
     * 可以直接用文件 IO 访问, 无需经过 PRoot; 只是 Rootfs 目录里对应位置是个空挂载点,
     * 按 [WorkspaceStorageArea.LINUX] 解析必然落空。
     */
    fun resolveRootfsPath(root: String, path: String): RootfsLocation {
        val trimmed = path.trim().trimEnd('/').ifBlank { "/" }
        require(trimmed.startsWith("/")) { "Rootfs path must be absolute: $path" }

        sortedBindMounts.forEach { mount ->
            val target = mount.target.trimEnd('/')
            if (trimmed == target) return RootfsLocation(mount.source, "")
            if (trimmed.startsWith("$target/")) {
                return RootfsLocation(mount.source, trimmed.removePrefix("$target/"))
            }
        }

        if (trimmed == ROOTFS_WORKSPACE_DIR || trimmed.startsWith("$ROOTFS_WORKSPACE_DIR/")) {
            return RootfsLocation(
                rootDir = filesDir(root),
                relativePath = trimmed.removePrefix(ROOTFS_WORKSPACE_DIR).trimStart('/'),
            )
        }

        // 内核伪文件系统: 显式拒绝, 而不是回落到一个必然读不到的物理路径
        KERNEL_FS_MOUNTS.firstOrNull { trimmed == it || trimmed.startsWith("$it/") }?.let {
            error("$it is a kernel filesystem and cannot be read as a file, use workspace_shell instead")
        }

        return RootfsLocation(linuxDir(root), trimmed.trimStart('/'))
    }

    fun rootfsFileSize(root: String, path: String): Long =
        resolveRootfsFile(root, path).also { it.requireReadableFile(path) }.length()

    fun exportRootfsFile(root: String, path: String, outputStream: OutputStream) {
        val file = resolveRootfsFile(root, path)
        file.requireReadableFile(path)
        outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
    }

    /**
     * 读 rootfs 内某个文本文件 (通常是日志) 的尾部。
     *
     * 与 [readText] 的区别: 读的是 rootfs 绝对路径、且只取末尾 [maxBytes] 字节,
     * 因为安装日志能有几十 MB, 而 [WorkspaceConfig.maxReadBytes] 那种全量限制会直接拒绝读取。
     * 返回 null 表示文件还不存在 (例如安装尚未开始)。
     */
    fun readRootfsTextTail(
        root: String,
        path: String,
        maxBytes: Int = RootfsLogTail.DEFAULT_MAX_BYTES,
    ): String? {
        val location = resolveRootfsPath(root, path)
        val file = fileSystem.resolve(location.rootDir, location.relativePath)
        return RootfsLogTail.read(file, maxBytes)
    }

    private fun resolveRootfsFile(root: String, path: String): File {
        val location = resolveRootfsPath(root, path)
        return fileSystem.resolve(location.rootDir, location.relativePath)
    }

    private fun File.requireReadableFile(path: String) {
        require(exists()) { "File does not exist: $path" }
        require(isFile) { "Path is not a file: $path" }
    }

    fun deleteFile(
        root: String,
        path: String,
        recursive: Boolean = false,
        area: WorkspaceStorageArea = WorkspaceStorageArea.FILES,
    ): Boolean =
        fileSystem.delete(areaDir(root, area), path, recursive)

    fun moveFile(root: String, source: String, target: String, overwrite: Boolean = false): WorkspaceFileEntry =
        fileSystem.move(filesDir(root), source, target, overwrite)

    fun glob(root: String, pattern: String, path: String = ""): List<WorkspaceFileEntry> =
        fileSystem.glob(filesDir(root), pattern, path)

    fun grep(
        root: String,
        query: String,
        path: String = "",
        regex: Boolean = false,
        ignoreCase: Boolean = true,
        includeGlob: String? = null,
    ): List<WorkspaceSearchMatch> =
        fileSystem.grep(filesDir(root), query, path, regex, ignoreCase, includeGlob)

    fun executeCommand(
        root: String,
        command: String,
        cwd: String = "",
        timeoutMillis: Long = DEFAULT_COMMAND_TIMEOUT_MS,
        stdin: ByteArray? = null,
        shellCompatibilityMode: Boolean = false,
        killOnExit: Boolean = true,
        detachedOutputPath: String? = null,
    ): WorkspaceCommandResult {
        require(command.isNotBlank()) { "Command is required" }
        val commandFilesDir = shellFilesDir(root)
        val workingDir = fileSystem.resolve(commandFilesDir, cwd)
        require(workingDir.exists()) { "Working directory does not exist: $cwd" }
        require(workingDir.isDirectory) { "Working path is not a directory: $cwd" }

        return shellRunner.execute(
            WorkspaceShellContext(
                root = root,
                command = command,
                cwd = cwd,
                filesDir = commandFilesDir,
                linuxDir = linuxDir(root),
                tempDir = tempDir(root),
                workingDir = workingDir,
                timeoutMillis = timeoutMillis,
                stdin = stdin,
                bindMounts = bindMounts,
                shellCompatibilityMode = shellCompatibilityMode,
                runtimeDir = runtimeDir(root),
                killOnExit = killOnExit,
                detachedOutputPath = detachedOutputPath,
            )
        )
    }

    private fun requireValidRoot(root: String) {
        require(root.matches(ROOT_NAME_REGEX)) {
            "Invalid workspace root name: $root"
        }
    }

    private fun areaDir(root: String, area: WorkspaceStorageArea): File = when (area) {
        WorkspaceStorageArea.FILES -> filesDir(root)
        WorkspaceStorageArea.LINUX -> linuxDir(root)
    }

    /**
     * 回收上一次进程崩溃/被系统杀掉后遗留的 proot 进程。
     *
     * App 进程死亡时，它 fork 出去的 proot（以及 guest 进程树）不会跟着退出，
     * 会一直占着 CPU、内存和端口，表现就是"用久了越来越慢"。启动时按 uid +
     * 可执行文件名精确清理本应用的遗留 proot，不碰任何其他进程。
     */
    fun killOrphanedProotProcesses() {
        val selfPid = android.os.Process.myPid()
        val myUid = android.os.Process.myUid()
        val procDirs = File("/proc").listFiles() ?: return
        for (dir in procDirs) {
            val pid = dir.name.toIntOrNull() ?: continue
            if (pid == selfPid) continue
            val cmdline = runCatching {
                File(dir, "cmdline").readBytes().toString(Charsets.UTF_8).trimEnd('\u0000')
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: continue
            if (!cmdline.contains(PROOT_EXEC_NAME)) continue
            // 桌面会话是"发射后不管"的常驻 proot（启动时没有 --kill-on-exit），
            // App 重启后它们仍在为 WebView 提供桌面服务，不能当成孤儿清掉；
            // 否则桌面进程会被连带杀掉，表现为“重启 App 后自动停止”。
            if (!cmdline.contains("--kill-on-exit")) continue
            val ownerUid = runCatching {
                File(dir, "status").readLines()
                    .firstOrNull { it.startsWith("Uid:") }
                    ?.substringAfter("Uid:")
                    ?.trim()
                    ?.split(Regex("\\s+"))
                    ?.firstOrNull()
                    ?.toIntOrNull()
            }.getOrNull()
            if (ownerUid != null && ownerUid != myUid) continue
            // SIGQUIT 让 proot 自己收尾（它会连带结束 guest 进程树）
            runCatching { android.system.Os.kill(pid, SIGQUIT) }
        }
    }

    fun cleanupAllTempDirs() {
        val roots = baseDir.listFiles()?.filter { it.isDirectory } ?: return
        for (dir in roots) {
            val root = dir.name
            if (!root.matches(ROOT_NAME_REGEX)) continue
            // PRoot temp files（宿主目录，可以整个删掉再建）
            tempDir(root).let { if (it.exists()) it.deleteRecursively(); it.mkdirs() }
            // Rootfs /tmp 和 /var/tmp 只清内容，目录本身必须保留：
            // 删掉目录会让 apt/dpkg、code-server、X11 在 guest 里直接遇到 "Directory nonexistent"。
            clearDirContents(File(linuxDir(root), "tmp"))
            clearDirContents(File(linuxDir(root), "var/tmp"))
            // socket 短路径运行目录 (残留的 wayland/X11 socket 会让下次启动连到死进程)
            runtimeDir(root)?.let { if (it.exists()) it.deleteRecursively() }
            // 旧的 link2symlink 目录曾放在 rootfs 内（会破坏 guest 的硬链接解析），启动时清掉；
            // 新版放在 linux 的兄弟目录，是运行中 proot 的硬链接仓库，桌面 detached proot 可能
            // 在 App 进程重启后仍存活，这里绝不能删（删了运行中的登录/备份链接会全部断掉）。
            File(linuxDir(root), L2S_DIR_NAME).let { if (it.exists()) it.deleteRecursively() }
        }
    }


    /** 清空目录内容但保留目录本身；目录缺失时补建。 */
    private fun clearDirContents(dir: File) {
        if (!dir.isDirectory) {
            dir.mkdirs()
            return
        }
        dir.listFiles()?.forEach { child -> runCatching { child.deleteRecursively() } }
    }

    companion object {
        /** 工作区根目录名 (context.filesDir 下); 备份等跨模块代码复用它, 避免目录名漂移 */
        const val BASE_DIR_NAME = "workspaces"
        const val FILES_DIR = "files"
        const val LINUX_DIR = "linux"
        private const val TEMP_DIR = "tmp"
        const val DEFAULT_COMMAND_TIMEOUT_MS = 30_000L
        private const val PROOT_EXEC_NAME = "libproot_exec.so"
        private const val L2S_DIR_NAME = ".l2s"
        private const val SIGQUIT = 3

        /** Rootfs 内工作区文件区的挂载点 */
        const val ROOTFS_WORKSPACE_DIR = "/workspace"

        /** 由宿主机透传的内核伪文件系统, 只能通过 shell 访问 */
        val KERNEL_FS_MOUNTS = listOf("/dev", "/proc", "/sys")

        private val ROOT_NAME_REGEX = Regex("[A-Za-z0-9._-]+")

        /** Rootfs 是否可用, 以 /bin/sh 存在为准 */
        fun isUsableRootfs(linuxDir: File): Boolean =
            linuxDir.isDirectory && linuxDir.hasRootfsEntry("bin/sh")

        /** Rootfs 内使用的 shell: 优先 bash, 没有时回退到 /bin/sh */
        fun rootfsShell(linuxDir: File): String =
            if (linuxDir.hasRootfsEntry("bin/bash")) "/bin/bash" else "/bin/sh"

        // 部分发行版的 /bin/sh 是指向 /bin/busybox 的绝对路径软链, 在宿主机上解析不到目标,
        // 只有 proot 内才能正确解析, 所以软链本身存在即视为存在
        private fun File.hasRootfsEntry(path: String): Boolean {
            val entry = File(this, path)
            return entry.isFile || Files.isSymbolicLink(entry.toPath())
        }
    }
}

/** Rootfs 内绝对路径在宿主机上的落点 */
data class RootfsLocation(
    val rootDir: File,
    val relativePath: String,
)

/**
 * 常驻终端 / AI 会话创建 PRoot 时使用的宿主布局。
 *
 * [filesDir] 是 `/workspace` 在宿主机上的真实落点：未配置共享目录时是 App 私有
 * `files/`；配置 Android 共享目录后（BIND / SYMLINK 都一样）是共享目录的真实路径。
 * [bindMounts] 与一次性 [ProotShellRunner] 共用，避免两套挂载参数漂移。
 */
data class WorkspaceRuntimeLayout(
    val filesDir: File,
    val bindMounts: List<WorkspaceBindMount>,
)

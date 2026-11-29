package me.rerere.rikkahub.data.repository

import android.util.Log
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.dao.WorkspaceDAO
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.workspace.RootfsInstallProgress
import me.rerere.workspace.RootfsInstaller
import me.rerere.workspace.RootfsLogTail
import me.rerere.workspace.WorkspaceCommandResult
import me.rerere.workspace.WorkspaceDesktop
import me.rerere.workspace.WorkspaceDesktopCatalog
import me.rerere.workspace.WorkspaceDesktopPlan
import me.rerere.workspace.WorkspaceFileEntry
import me.rerere.workspace.WorkspaceManager
import me.rerere.workspace.WorkspaceSharedDirMode
import me.rerere.workspace.WorkspaceShellStatus
import me.rerere.workspace.WorkspaceStorageArea
import java.io.ByteArrayOutputStream
import kotlin.uuid.Uuid

class WorkspaceRepository(
    private val dao: WorkspaceDAO,
    private val manager: WorkspaceManager,
    private val rootfsInstaller: RootfsInstaller,
    private val settingsStore: SettingsStore,
    private val appScope: AppScope,
) {
    init {
        // 进程重启后先把每个工作区的共享目录配置灌回 WorkspaceManager，
        // 这样文件工具、终端和 Web API 在第一次访问前就使用正确目录。
        appScope.launch(Dispatchers.IO) {
            runCatching {
                dao.listFlow().collect { workspaces ->
                    workspaces.forEach(::applySharedDirConfig)
                }
            }.onFailure { Log.w(TAG, "observe shared dirs failed", it) }
        }
    }

    private fun applySharedDirConfig(workspace: WorkspaceEntity) {
        if (workspace.sharedDirPath.isBlank()) {
            manager.clearSharedDir(workspace.root)
            return
        }
        runCatching {
            manager.configureSharedDir(
                root = workspace.root,
                target = File(workspace.sharedDirPath),
                mode = WorkspaceSharedDirMode.fromWire(workspace.sharedDirMode),
            )
        }.onFailure {
            Log.w(TAG, "applySharedDirConfig failed: ${workspace.id}", it)
        }
    }
    fun listFlow(): Flow<List<WorkspaceEntity>> = dao.listFlow()

    suspend fun checkIntegrity() = withContext(Dispatchers.IO) {
        val workspaces = dao.getAll()
        for (workspace in workspaces) {
            val dir = manager.workspaceDir(workspace.root)
            if (!dir.exists()) {
                // 目录缺失时不删除记录(例如恢复备份后工作区文件未随数据库一起恢复),
                // 仅标记为 BROKEN 以保留记录与助手绑定, 避免误删用户工作区
                Log.w(TAG, "Workspace directory missing, marking as broken: id=${workspace.id}, root=${workspace.root}")
                if (workspace.shellStatus != WorkspaceShellStatus.BROKEN.name) {
                    updateShellState(workspace.id, WorkspaceShellStatus.BROKEN.name)
                }
                continue
            }
            val statusName = workspace.shellStatus
            if ((statusName == WorkspaceShellStatus.READY.name || statusName == WorkspaceShellStatus.INSTALLING.name)
                && !manager.hasRootfs(workspace.root)
            ) {
                Log.w(TAG, "Rootfs missing, resetting shell status: id=${workspace.id}")
                updateShellState(workspace.id, WorkspaceShellStatus.DISABLED.name)
            }
        }
    }

    suspend fun getById(id: String): WorkspaceEntity? = withContext(Dispatchers.IO) {
        dao.getById(id)?.also(::applySharedDirConfig)
    }

    suspend fun create(
        name: String,
        desktop: WorkspaceDesktop = WorkspaceDesktop.NONE,
        desktopCustomCommand: String = "",
        desktopCustomPort: Int = 0,
    ): WorkspaceEntity {
        val id = Uuid.random().toString()
        val now = System.currentTimeMillis()
        val finalName = name.trim().ifBlank { "Workspace" }
        require(!isNameTaken(finalName, excludeId = null)) {
            "Workspace name already exists: $finalName"
        }
        val workspace = WorkspaceEntity(
            id = id,
            name = finalName,
            root = id,
            createdAt = now,
            updatedAt = now,
            lastAccessAt = null,
            desktop = desktop.id,
            desktopCustomCommand = desktopCustomCommand.trim(),
            desktopCustomPort = normalizedDesktopPort(desktopCustomPort),
        )
        manager.ensureWorkspace(workspace.root)
        dao.upsert(workspace)
        return workspace
    }

    /**
     * 终端备份恢复专用: 用备份里的 id/root 重建工作区, 这样即使没有恢复数据库,
     * 设置里保存的 workspaceId 和备份里的文件目录也能对上。
     */
    suspend fun createRestored(
        id: String,
        name: String,
        root: String,
        desktop: WorkspaceDesktop = WorkspaceDesktop.NONE,
        desktopCustomCommand: String = "",
        desktopCustomPort: Int = 0,
        shellCompatibilityMode: Boolean = false,
    ): WorkspaceEntity {
        require(id.matches(RESTORED_ROOT_REGEX) && id != "." && id != "..") {
            "Invalid workspace id: $id"
        }
        dao.getById(id)?.let { return it }

        val usedRoots = dao.getAll().map { it.root }.toSet()
        val finalRoot = sequenceOf(root, id, "${id}_restored", "${id}_${System.currentTimeMillis()}")
            .map { it.trim() }
            .firstOrNull {
                it.matches(RESTORED_ROOT_REGEX) && it != "." && it != ".." && it !in usedRoots
            }
            ?: error("Cannot allocate a workspace directory")

        val now = System.currentTimeMillis()
        val workspace = WorkspaceEntity(
            id = id,
            name = uniqueRestoredName(name, id),
            root = finalRoot,
            createdAt = now,
            updatedAt = now,
            shellCompatibilityMode = shellCompatibilityMode,
            desktop = desktop.id,
            desktopCustomCommand = desktopCustomCommand.trim(),
            desktopCustomPort = normalizedDesktopPort(desktopCustomPort),
        )
        manager.ensureWorkspace(workspace.root)
        dao.upsert(workspace)
        return workspace
    }

    private suspend fun uniqueRestoredName(name: String, id: String): String {
        val base = name.trim().ifBlank { "Workspace" }.take(128)
        val candidates = sequenceOf(
            base,
            "$base (restored)",
            "$base (${id.take(8)})",
            "$base ${System.currentTimeMillis()}",
        )
        return candidates.firstOrNull { !isNameTaken(it, excludeId = id) } ?: base
    }

    /**
     * 把工作区文件区切换到 Android 共享目录，并把现有文件迁移过去。
     *
     * [mode] 为 SYMLINK 时，App 私有 `files` 会被替换成指向共享目录的符号链接；
     * PRoot 始终绑定共享目录真实路径。调用方应先确认已获得所有文件访问权限。
     */
    suspend fun updateSharedDir(
        id: String,
        path: String,
        mode: WorkspaceSharedDirMode,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id)
            ?: return@withContext Result.failure(IllegalArgumentException("Workspace not found: $id"))
        val target = validateSharedDir(path)
            ?: return@withContext Result.failure(IllegalArgumentException("共享目录无效：$path"))
        runCatching {
            val current = manager.filesDir(workspace.root)
            val currentCanonical = runCatching { current.canonicalFile }.getOrDefault(current)
            if (target.path.startsWith(currentCanonical.path + File.separator)) {
                error("不能选择当前工作区目录的子目录")
            }
            if (currentCanonical != target) {
                copyDirectoryContents(current, target)
            }
            if (mode == WorkspaceSharedDirMode.SYMLINK) {
                val private = manager.privateFilesDir(workspace.root)
                if (Files.isSymbolicLink(private.toPath())) {
                    Files.deleteIfExists(private.toPath())
                } else if (private.exists()) {
                    private.deleteRecursively()
                }
            }
            manager.configureSharedDir(workspace.root, target, mode)
            dao.setSharedDir(
                id = id,
                path = target.absolutePath,
                mode = mode.wire,
                updatedAt = System.currentTimeMillis(),
            )
            Unit
        }
    }

    private fun validateSharedDir(path: String): File? {
        val raw = path.trim()
        if (raw.isEmpty()) return null
        val target = File(raw)
        if (!target.isAbsolute) return null
        val canonical = runCatching { target.canonicalFile }.getOrNull() ?: return null
        val publicRoot = runCatching { android.os.Environment.getExternalStorageDirectory()?.canonicalFile }
            .getOrNull()
        if (publicRoot != null && canonical == publicRoot) return null
        val appRoot = runCatching { manager.workspaceDir("__probe__").parentFile?.canonicalFile }
            .getOrNull()
        if (appRoot != null && canonical.path.startsWith(appRoot.path + File.separator)) return null
        if (!canonical.exists() && !canonical.mkdirs() && !canonical.isDirectory) return null
        if (!canonical.isDirectory) return null
        return canonical
    }

    /** 递归复制文件；目标已存在的文件保留（避免覆盖用户外部修改），仅补缺失内容。 */
    private suspend fun copyDirectoryContents(source: File, target: File) {
        if (!source.exists()) return
        val sourceRoot = runCatching { source.canonicalFile }.getOrDefault(source)
        target.mkdirs()
        val stack = ArrayDeque<File>()
        stack.add(sourceRoot)
        while (stack.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val dir = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                currentCoroutineContext().ensureActive()
                if (Files.isSymbolicLink(child.toPath())) continue
                if (child.isDirectory) {
                    stack.add(child)
                    continue
                }
                if (!child.isFile) continue
                val relative = child.relativeTo(sourceRoot).invariantSeparatorsPath
                val destination = File(target, relative)
                if (destination.exists()) continue
                destination.parentFile?.mkdirs()
                runInterruptible {
                    Files.copy(child.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }

    suspend fun setAllowAllTools(id: String, allow: Boolean): Boolean =
        dao.setAllowAllTools(id, allow, System.currentTimeMillis()) > 0

    /**
     * 把备份 staging 里的文件树复制回工作区的 /workspace 目录。
     *
     * 路径逐层校验, 跳过符号链接; 每 8KB 检查一次协程取消, 大文件也能及时中断。
     */
    suspend fun restoreWorkspaceFiles(
        id: String,
        sourceRoot: File,
        onProgress: (copiedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Int = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.ensureWorkspace(workspace.root)
        val targetRoot = manager.filesDir(workspace.root)
        val files = if (sourceRoot.isDirectory) {
            sourceRoot.walkTopDown()
                .onEnter { dir ->
                    dir == sourceRoot || (!Files.isSymbolicLink(dir.toPath()) &&
                        dir.name != RESTORE_SKIP_DIR)
                }
                .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }
                .toList()
        } else {
            emptyList()
        }

        val totalBytes = files.sumOf { it.length() }
        var copiedBytes = 0L
        files.forEach { source ->
            currentCoroutineContext().ensureActive()
            val relative = source.relativeTo(sourceRoot).invariantSeparatorsPath
            val target = resolveRestoredFile(targetRoot, relative)
            if (Files.isSymbolicLink(target.toPath())) {
                target.delete()
            }
            check(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true) {
                "Cannot create workspace directory: $relative"
            }
            source.inputStream().buffered().use { input ->
                target.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        copiedBytes += read
                        onProgress(copiedBytes, totalBytes)
                    }
                }
            }
        }
        files.size
    }

    private fun resolveRestoredFile(root: File, relativePath: String): File {
        require(
            relativePath.isNotBlank() && !relativePath.startsWith('/') &&
                '\\' !in relativePath &&
                relativePath.split('/').none { it == ".." || it == "." }
        ) {
            "Invalid workspace file path: $relativePath"
        }
        val target = File(root, relativePath).canonicalFile
        require(target.path.startsWith(root.canonicalPath + File.separator)) {
            "Workspace file is outside its directory"
        }
        return target
    }

    suspend fun rename(id: String, name: String): Boolean {
        val workspace = dao.getById(id) ?: return false
        val finalName = name.trim().ifBlank { workspace.name }
        require(!isNameTaken(finalName, excludeId = id)) {
            "Workspace name already exists: $finalName"
        }
        dao.upsert(
            workspace.copy(
                name = finalName,
                updatedAt = System.currentTimeMillis(),
            )
        )
        return true
    }

    /** 名字是否已被其他 workspace 占用（trim 后精确匹配，排除 [excludeId] 自身） */
    suspend fun isNameTaken(name: String, excludeId: String?): Boolean {
        val target = name.trim()
        return dao.getAll().any { it.id != excludeId && it.name.trim() == target }
    }

    suspend fun setShellCompatibilityMode(id: String, enabled: Boolean) {
        dao.setShellCompatibilityMode(id, enabled, System.currentTimeMillis())
    }

    /**
     * 更新工作区的桌面方案。端口只在自定义方案下有意义, 非法端口统一落成 0 (未设置)。
     */
    suspend fun updateDesktop(
        id: String,
        desktop: WorkspaceDesktop,
        customCommand: String = "",
        customPort: Int = 0,
    ): Boolean {
        val rows = dao.setDesktop(
            id = id,
            desktop = desktop.id,
            customCommand = customCommand.trim(),
            customPort = normalizedDesktopPort(customPort),
            updatedAt = System.currentTimeMillis(),
        )
        return rows > 0
    }

    /**
     * 桌面方案的执行计划: 安装/启动/停止脚本与端口。
     *
     * 包管理器按 rootfs 内真实存在的 apk/apt-get/pacman 探测, 不看发行版名字 —— 用户可能自己
     * 粘贴任意 rootfs 地址。未配置桌面时返回 null。
     */
    suspend fun desktopPlan(id: String): WorkspaceDesktopPlan? = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: return@withContext null
        val desktop = workspace.desktopScheme()
        if (desktop == WorkspaceDesktop.NONE) return@withContext null
        val packageManager = WorkspaceDesktopCatalog.detectPackageManager(manager.linuxDir(workspace.root))
        val base = WorkspaceDesktopCatalog.plan(
            desktop = desktop,
            packageManager = packageManager,
            customCommand = workspace.desktopCustomCommand,
            customPort = workspace.desktopCustomPort,
        )
        // VNC 系桌面默认都绑 6080/5900，多工作区同时开桌面会互相抢端口。
        // 按 workspace root 稳定哈希分配一对专属端口（网页口 6100..6698 偶数，
        // RFB 口 5700..6098 偶数，两段不重叠），并同步替换脚本里的端口字面量。
        if (base != null && base.port == WorkspaceDesktopCatalog.PORT_NOVNC) {
            val hash = workspace.root.hashCode() and 0x7fffffff
            val webPort = 6100 + (hash % 300) * 2
            val rawPort = 5700 + (hash % 200) * 2
            // X 显示号也要按工作区分：否则多个 noVNC/GNOME 工作区会抢同一个 :99/:1。
            val display = 10 + (hash % 80)
            fun portFixed(text: String?): String? = text
                ?.replace(":6080", ":" + webPort)
                ?.replace("127.0.0.1:5900", "127.0.0.1:" + rawPort)
                ?.replace("-rfbport 5900", "-rfbport " + rawPort)
                ?.replace("127.0.0.1 5900", "127.0.0.1 " + rawPort)
                ?.replace("Xvfb :99", "Xvfb :" + display)
                ?.replace("Xvnc :1", "Xvnc :" + display)
                ?.replace("\" :1 -geometry", "\" :" + display + " -geometry")
                ?.replace("DISPLAY=:99", "DISPLAY=:" + display)
                ?.replace("DISPLAY=:1", "DISPLAY=:" + display)
                ?.replace("x11vnc -display :99", "x11vnc -display :" + display)
                ?.replace("X11-unix/X99", "X11-unix/X" + display)
                ?.replace("X11-unix/X1", "X11-unix/X" + display)
                ?.replace(".X99-lock", ".X" + display + "-lock")
                ?.replace(".X1-lock", ".X" + display + "-lock")
            return@withContext base.copy(
                port = webPort,
                url = portFixed(base.url),
                startScript = portFixed(base.startScript),
                stopScript = portFixed(base.stopScript),
                probeScript = portFixed(base.probeScript),
            )
        }
        base
    }

    /**
     * 宿主侧检查 rootfs 内是否存在某个文件（[relativePath] 相对 rootfs 根）。
     *
     * 用于替代"为了一次安装探测就启动一个 proot"：code-server 的探测会因此白烧 2.5~5 秒。
     */
    suspend fun hasRootfsFile(id: String, relativePath: String): Boolean = withContext(Dispatchers.IO) {
        val workspace = getById(id) ?: return@withContext false
        File(manager.linuxDir(workspace.root), relativePath).isFile
    }

    suspend fun hasRootfs(id: String): Boolean = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: return@withContext false
        manager.hasRootfs(workspace.root)
    }

    /**
     * 读 rootfs 内日志文件的尾部 (桌面安装/运行日志)。
     * 返回 null 表示文件还不存在, 让 UI 区分「还没有日志」与「日志是空的」。
     */
    suspend fun readRootfsLogTail(
        id: String,
        path: String,
        maxBytes: Int = RootfsLogTail.DEFAULT_MAX_BYTES,
    ): String? = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: return@withContext null
        manager.readRootfsTextTail(workspace.root, path, maxBytes)
    }

    private fun normalizedDesktopPort(port: Int): Int =
        port.takeIf { WorkspaceDesktopCatalog.isValidPort(it) } ?: 0

    suspend fun setToolApproval(id: String, toolName: String, needsApproval: Boolean): Boolean {
        val workspace = dao.getById(id) ?: return false
        val overrides = workspace.toolApprovalOverrides() + (toolName to needsApproval)
        dao.upsert(
            workspace.copy(
                toolApprovals = JsonInstant.encodeToString(overrides),
                updatedAt = System.currentTimeMillis(),
            )
        )
        return true
    }

    suspend fun installRootfs(
        id: String,
        url: String,
        onProgress: (RootfsInstallProgress) -> Unit = {},
    ): Boolean {
        val workspace = dao.getById(id) ?: return false
        updateShellState(workspace, WorkspaceShellStatus.INSTALLING.name)
        try {
            // runInterruptible 让协程取消转成线程中断, 打断 install 内阻塞的下载/解压循环
            runInterruptible(Dispatchers.IO) {
                rootfsInstaller.install(workspace.root, url, onProgress)
            }
            updateShellState(workspace, WorkspaceShellStatus.READY.name)
            return true
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                restoreShellState(workspace)
            }
            throw e
        } catch (e: InterruptedException) {
            withContext(NonCancellable) {
                restoreShellState(workspace)
            }
            throw CancellationException("Rootfs install cancelled").also { it.initCause(e) }
        } catch (e: Throwable) {
            Log.e(TAG, "installRootfs failed: workspace=${workspace.id}, root=${workspace.root}, url=$url", e)
            updateShellState(workspace, WorkspaceShellStatus.BROKEN.name)
            throw e
        }
    }

    suspend fun listFiles(
        id: String,
        area: WorkspaceStorageArea,
        path: String,
    ): List<WorkspaceFileEntry> = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: return@withContext emptyList()
        manager.ensureWorkspace(workspace.root)
        manager.listFiles(workspace.root, path, area)
    }

    suspend fun readText(
        id: String,
        path: String,
    ): String = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.ensureWorkspace(workspace.root)
        manager.readText(workspace.root, path)
    }

    suspend fun writeText(
        id: String,
        path: String,
        text: String,
        overwrite: Boolean,
    ): WorkspaceFileEntry = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.ensureWorkspace(workspace.root)
        manager.writeText(workspace.root, path, text, overwrite)
    }

    /** 新建目录（应用内文件管理与网页上传页共用） */
    suspend fun createDirectory(
        id: String,
        area: WorkspaceStorageArea,
        path: String,
    ): WorkspaceFileEntry = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.ensureWorkspace(workspace.root)
        manager.createDirectory(workspace.root, path, area)
    }

    /**
     * 读取文本用于应用内预览/编辑, 支持两个存储区.
     * FILES 区走 [WorkspaceManager.readText] (自带大小保护); LINUX 区通过 exportFile 读入内存,
     * 因此这里对 LINUX 区显式做大小限制, 避免大文件撑爆内存.
     */
    suspend fun readTextForPreview(
        id: String,
        area: WorkspaceStorageArea,
        path: String,
    ): String = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.ensureWorkspace(workspace.root)
        when (area) {
            WorkspaceStorageArea.FILES -> manager.readText(workspace.root, path)
            WorkspaceStorageArea.LINUX -> {
                val size = manager.fileSize(workspace.root, path, area)
                require(size <= MAX_PREVIEW_BYTES) {
                    "文件过大, 无法预览 (${size} bytes)"
                }
                ByteArrayOutputStream().use { out ->
                    manager.exportFile(workspace.root, path, area, out)
                    out.toString(Charsets.UTF_8.name())
                }
            }
        }
    }

    suspend fun importFile(
        id: String,
        area: WorkspaceStorageArea,
        destinationPath: String,
        fileName: String,
        inputStream: InputStream,
    ): WorkspaceFileEntry = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.ensureWorkspace(workspace.root)
        manager.importFile(workspace.root, destinationPath, area, fileName, inputStream)
    }

    suspend fun fileSize(
        id: String,
        area: WorkspaceStorageArea,
        path: String,
    ): Long = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.fileSize(workspace.root, path, area)
    }

    suspend fun resolveFile(
        id: String,
        area: WorkspaceStorageArea,
        path: String,
    ) = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.ensureWorkspace(workspace.root)
        manager.resolveFile(workspace.root, path, area)
    }

    suspend fun exportFile(
        id: String,
        area: WorkspaceStorageArea,
        path: String,
        outputStream: OutputStream,
    ) = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.exportFile(workspace.root, path, area, outputStream)
    }

    /** 按 Rootfs 内绝对路径读取文件大小, 支持 /workspace、bind mount 与 Rootfs 内部路径 */
    suspend fun rootfsFileSize(
        id: String,
        path: String,
    ): Long = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.ensureWorkspace(workspace.root)
        manager.rootfsFileSize(workspace.root, path)
    }

    /** Rootfs 内执行命令实际使用的 shell 路径 (/bin/bash 或 /bin/sh) */
    suspend fun rootfsShell(id: String): String = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.rootfsShell(workspace.root)
    }

    /** 按 Rootfs 内绝对路径导出文件内容, 支持 /workspace、bind mount 与 Rootfs 内部路径 */
    suspend fun exportRootfsFile(
        id: String,
        path: String,
        outputStream: OutputStream,
    ) = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.ensureWorkspace(workspace.root)
        manager.exportRootfsFile(workspace.root, path, outputStream)
    }

    suspend fun deleteFile(
        id: String,
        area: WorkspaceStorageArea,
        path: String,
        recursive: Boolean,
    ): Boolean {
        val deleted = withContext(Dispatchers.IO) {
            val workspace = dao.getById(id) ?: return@withContext false
            manager.deleteFile(workspace.root, path, recursive, area)
        }
        return deleted
    }

    suspend fun moveFile(
        id: String,
        source: String,
        target: String,
        overwrite: Boolean,
    ): WorkspaceFileEntry = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        manager.ensureWorkspace(workspace.root)
        manager.moveFile(workspace.root, source, target, overwrite)
    }

    suspend fun executeCommand(
        id: String,
        command: String,
        cwd: String = "",
        timeoutMillis: Long = WorkspaceManager.DEFAULT_COMMAND_TIMEOUT_MS,
        stdin: ByteArray? = null,
        killOnExit: Boolean = true,
        detachedOutputPath: String? = null,
    ): WorkspaceCommandResult {
        val workspace = dao.getById(id) ?: error("Workspace not found: $id")
        // runInterruptible 让协程取消转化为线程中断，从而打断阻塞的 Process.waitFor 并杀掉进程
        return runInterruptible(Dispatchers.IO) {
            manager.ensureWorkspace(workspace.root)
            manager.executeCommand(
                workspace.root, command, cwd, timeoutMillis, stdin,
                shellCompatibilityMode = workspace.shellCompatibilityMode,
                killOnExit = killOnExit,
                detachedOutputPath = detachedOutputPath,
            )
        }
    }

    suspend fun delete(id: String): Boolean {
        val workspace = dao.getById(id) ?: return false
        dao.deleteById(id)
        withContext(Dispatchers.IO) {
            manager.deleteWorkspace(workspace.root)
        }
        cleanupAssistantReferences(id)
        return true
    }

    private suspend fun cleanupAssistantReferences(workspaceId: String) {
        settingsStore.update { settings ->
            settings.copy(
                assistants = settings.assistants.map { assistant ->
                    if (assistant.workspaceId?.toString() == workspaceId) {
                        assistant.copy(workspaceId = null)
                    } else {
                        assistant
                    }
                }
            )
        }
    }

    private suspend fun restoreShellState(workspace: WorkspaceEntity) {
        updateShellState(workspace.id, workspace.shellStatus)
    }

    private suspend fun updateShellState(
        workspace: WorkspaceEntity,
        shellStatus: String,
    ) = updateShellState(workspace.id, shellStatus)

    private suspend fun updateShellState(
        workspaceId: String,
        shellStatus: String,
    ) {
        dao.updateShellStatus(
            id = workspaceId,
            shellStatus = shellStatus,
            updatedAt = System.currentTimeMillis(),
        )
    }

    companion object {
        private const val TAG = "WorkspaceRepository"
        private const val MAX_PREVIEW_BYTES = 512L * 1024

        /** 与 WorkspaceManager 的 root 校验保持一致 */
        private val RESTORED_ROOT_REGEX = Regex("[A-Za-z0-9._-]+")

        /** 桌面安装脚本目录, 恢复用户文件时不能覆盖 */
        private const val RESTORE_SKIP_DIR = ".airko"
    }
}

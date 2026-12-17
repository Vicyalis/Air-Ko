package me.rerere.workspace

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 验证常驻终端 / AI 会话使用的 [WorkspaceManager.runtimeLayout] 与一次性 proot、
 * 文件工具共用同一份共享目录配置。
 *
 * 真机 bug：配置共享目录后，AI 在 `/workspace` 仍只看到旧私有 files 目录。根因之一是
 * 常驻会话创建参数时硬编码了 `workspaceDir/files`，没有走这里给出的真实文件区。
 */
class WorkspaceRuntimeLayoutTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val root = "test-workspace"

    private fun newManager(bindMounts: List<WorkspaceBindMount> = emptyList()): WorkspaceManager =
        WorkspaceManager(
            baseDir = tempFolder.newFolder(),
            bindMounts = bindMounts,
        ).also { it.ensureWorkspace(root) }

    @Test
    fun defaultLayoutUsesPrivateFilesDir() {
        val bindMounts = listOf(WorkspaceBindMount(tempFolder.newFolder("skills"), "/skills"))
        val manager = newManager(bindMounts)

        val layout = manager.runtimeLayout(root)

        assertEquals(manager.privateFilesDir(root).canonicalPath, layout.filesDir.canonicalPath)
        assertEquals(bindMounts, layout.bindMounts)
    }

    @Test
    fun bindModeLayoutPointsAtSharedDirectory() {
        val manager = newManager()
        val shared = tempFolder.newFolder("shared-bind")
        val privateFiles = manager.privateFilesDir(root)
        File(privateFiles, "old-private.txt").writeText("old")

        manager.configureSharedDir(root, shared, WorkspaceSharedDirMode.BIND)

        val layout = manager.runtimeLayout(root)
        assertEquals(shared.canonicalPath, layout.filesDir.canonicalPath)
        assertNotEquals(privateFiles.canonicalPath, layout.filesDir.canonicalPath)
        // BIND 不改 App 私有目录本身；PRoot 必须绑定共享目录真实路径。
        assertTrue(privateFiles.isDirectory)
        assertFalse(Files.isSymbolicLink(privateFiles.toPath()))
    }

    @Test
    fun symlinkModeLayoutStillPointsAtRealSharedDirectory() {
        // Windows 无符号链接权限时 ensureSymlink 会安全回退到真实目标；该用例在 Windows 上报跳过。
        org.junit.Assume.assumeFalse(
            "SYMLINK 用例需要符号链接权限（Windows 非管理员/开发者模式下不可用）",
            System.getProperty("os.name").startsWith("Windows"),
        )
        val manager = newManager()
        val shared = tempFolder.newFolder("shared-symlink")
        val privateFiles = manager.privateFilesDir(root)
        // 与 WorkspaceRepository.updateSharedDir 的 SYMLINK 迁移一致：先删私有目录再建软链。
        privateFiles.deleteRecursively()

        manager.configureSharedDir(root, shared, WorkspaceSharedDirMode.SYMLINK)

        val layout = manager.runtimeLayout(root)
        assertEquals(shared.canonicalPath, layout.filesDir.canonicalPath)
        assertTrue(Files.isSymbolicLink(privateFiles.toPath()))
        // filesDir() 走软链给文件工具；PRoot/终端用 runtimeLayout，拿真实目标避免宿主软链解析歧义。
        assertEquals(shared.canonicalPath, manager.filesDir(root).canonicalPath)
    }

    @Test
    fun switchingSharedDirectoryUpdatesLayout() {
        val manager = newManager()
        val first = tempFolder.newFolder("shared-1")
        val second = tempFolder.newFolder("shared-2")

        manager.configureSharedDir(root, first, WorkspaceSharedDirMode.BIND)
        assertEquals(first.canonicalPath, manager.runtimeLayout(root).filesDir.canonicalPath)

        manager.configureSharedDir(root, second, WorkspaceSharedDirMode.BIND)
        assertEquals(second.canonicalPath, manager.runtimeLayout(root).filesDir.canonicalPath)

        manager.clearSharedDir(root)
        assertEquals(manager.privateFilesDir(root).canonicalPath, manager.runtimeLayout(root).filesDir.canonicalPath)
    }
}

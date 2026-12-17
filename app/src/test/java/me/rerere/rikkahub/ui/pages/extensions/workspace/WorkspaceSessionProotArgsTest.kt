package me.rerere.rikkahub.ui.pages.extensions.workspace

import java.io.File
import me.rerere.workspace.WorkspaceBindMount
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 常驻 AI / 终端会话的 proot 参数必须把当前真实文件区绑到 `/workspace`。
 *
 * 真机 bug：共享目录配置为 `/storage/emulated/0/Linux` 后，AI 在 `/workspace` 仍只看到
 * App 私有 `files/` 的旧文件。旧实现把 `workspaceDir/files` 写死进 `-b`，没有使用
 * [me.rerere.workspace.WorkspaceManager.runtimeLayout]；这里锁住该回归。
 */
class WorkspaceSessionProotArgsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun bindPair(args: List<String>, source: String, target: String): Boolean {
        val needle = "$source:$target"
        return args.indices.any { index ->
            args[index] == "-b" && args.getOrNull(index + 1) == needle
        }
    }

    private data class Fixture(
        val args: List<String>,
        val workspaceDir: File,
        val linuxDir: File,
    )

    private fun buildArgs(filesDir: File, bindMounts: List<WorkspaceBindMount> = emptyList()): Fixture {
        val workspaceDir = tempFolder.newFolder("ws")
        val linuxDir = tempFolder.newFolder("linux")
        val runtimeMounts = listOf(
            WorkspaceBindMount(tempFolder.newFolder("run"), "/run"),
            WorkspaceBindMount(tempFolder.newFolder("x11"), "/tmp/.X11-unix"),
            WorkspaceBindMount(tempFolder.newFolder("shm"), "/dev/shm"),
        )
        val args = buildWorkspaceSessionProotArgs(
            filesDir = filesDir,
            workspaceDir = workspaceDir,
            linuxDir = linuxDir,
            bindMounts = bindMounts,
            runtimeMounts = runtimeMounts,
            shell = "/bin/bash",
        )
        return Fixture(args, workspaceDir, linuxDir)
    }

    @Test
    fun sharedDirectoryIsBoundToWorkspace() {
        // 不要叫 "Linux"：Windows 大小写不敏感，会和 buildArgs 里的 "linux" 目录冲突。
        val shared = tempFolder.newFolder("shared-android-dir")
        val skills = tempFolder.newFolder("skills")

        val fixture = buildArgs(
            filesDir = shared,
            bindMounts = listOf(WorkspaceBindMount(skills, "/skills")),
        )
        val args = fixture.args

        assertTrue(
            "shared dir must be bound to /workspace: $args",
            bindPair(args, shared.absolutePath, "/workspace"),
        )
        assertFalse(
            "the private files dir must not be bound when the layout points at the shared dir",
            args.any { it.contains("/workspace/files:") },
        )
        assertTrue("additional bind mounts must be passed", bindPair(args, skills.absolutePath, "/skills"))
        assertTrue("rootfs path must be the real linux dir", args.contains(fixture.linuxDir.absolutePath))
        // 旧代码把 skills/builtin_skills 写死；现在由 WorkspaceManager.bindMounts 统一传入。
        assertFalse(args.contains("/skills"))
    }

    @Test
    fun defaultPrivateFilesDirectoryIsStillBound() {
        val privateFiles = tempFolder.newFolder("files")
        val args = buildArgs(filesDir = privateFiles).args

        assertTrue(bindPair(args, privateFiles.absolutePath, "/workspace"))
    }

    @Test
    fun workspaceRootIsAlsoBoundAtHostPathForL2S() {
        val filesDir = tempFolder.newFolder("files")
        val fixture = buildArgs(filesDir = filesDir)

        assertTrue(
            "L2S host path bind is required for hard links: ${fixture.args}",
            bindPair(fixture.args, fixture.workspaceDir.absolutePath, fixture.workspaceDir.absolutePath),
        )
    }
}

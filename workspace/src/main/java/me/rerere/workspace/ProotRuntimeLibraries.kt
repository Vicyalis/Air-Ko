package me.rerere.workspace

import android.content.Context
import android.os.Build
import java.io.File

/**
 * proot 5.1.107.102 起依赖 libtalloc / libandroid-shmem，这两个库不在系统里，
 * 也不能直接以 libtalloc.so.2 的文件名打进 jniLibs（AGP 只接受 lib*.so）。
 *
 * 这里把 assets/proot-libs/<abi>/ 释放到 filesDir，供 ProotShellRunner /
 * WorkspaceTerminalSession 通过 LD_LIBRARY_PATH 交给 proot 的动态链接器。
 */
object ProotRuntimeLibraries {
    private const val ASSET_ROOT = "proot-libs"
    private const val VERSION = "5.1.107.102"

    fun ensure(context: Context): File? {
        val abi = Build.SUPPORTED_ABIS.firstOrNull { abi -> assetNames(context, abi).isNotEmpty() } ?: return null
        val target = File(context.filesDir, ASSET_ROOT + "/" + abi)
        val marker = File(target, ".version")
        val names = assetNames(context, abi)
        if (marker.isFile && marker.readText() == VERSION && names.all { File(target, it).isFile }) {
            return target
        }
        target.mkdirs()
        names.forEach { name ->
            context.assets.open(ASSET_ROOT + "/" + abi + "/" + name).use { input ->
                File(target, name).outputStream().use { output -> input.copyTo(output) }
            }
            File(target, name).apply {
                setReadable(true, false)
                setExecutable(true, false)
            }
        }
        marker.writeText(VERSION)
        return target
    }

    private fun assetNames(context: Context, abi: String): List<String> =
        context.assets.list(ASSET_ROOT + "/" + abi)?.toList().orEmpty()
}

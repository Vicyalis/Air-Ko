package me.rerere.rikkahub.ui.pages.setting

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.workspace.WorkspaceFileEntry
import me.rerere.workspace.WorkspaceStorageArea

/**
 * 存储管理里「用其他应用打开」的实现。
 *
 * - 文件：优先用 FileProvider 把真实文件直接变成 content URI（external-path 覆盖已挂载的
 *   Android 共享目录，app 有所有文件访问权限，大视频不用复制）；FileProvider 无法暴露的
 *   路径回退为复制到 App cache 再分享。
 * - 临时读权限：`FLAG_GRANT_READ_URI_PERMISSION` + ClipData 同时带上，接收方无需存储权限。
 * - MIME：先用真实类型；没有应用接受时回退通配 MIME（未知扩展名/非标准类型）。
 * - 文件夹：交给系统文件管理器（vnd.android.document/directory），使用本 App 已导出的
 *   WorkspaceDocumentsProvider 目录文档 URI；不是所有文件管理器都支持外部目录文档，
 *   失败时返回 false 由调用方提示。
 */
internal object LinuxStorageOpen {
    private const val TAG = "LinuxStorageOpen"
    private const val CACHE_SUBDIR = "workspace_open"
    private const val FALLBACK_MIME = "application/octet-stream"
    private const val ANY_MIME = "*/*"

    /** Android 的 MimeTypeMap 常识别不了这些文本扩展名；它们统一回退 text/plain，确保文本类 MIME 可打开。 */
    private val TEXT_EXTENSIONS = setOf(
        "txt", "text", "md", "markdown", "log", "csv", "tsv",
        "json", "jsonl", "ndjson", "xml", "yaml", "yml", "toml",
        "ini", "conf", "cfg", "properties", "env",
        "kt", "kts", "java", "py", "js", "mjs", "cjs", "ts", "tsx", "jsx",
        "sh", "bash", "zsh", "rs", "go", "c", "h", "cc", "cpp", "hpp",
        "gradle", "sql", "srt", "vtt", "tex", "rst",
    )

    /**
     * 选 MIME：平台 MimeTypeMap 能识别就用它；识别不了但对文本类扩展名给 text/plain；
     * 其余回退 application/octet-stream（调用方随后会用通配 MIME 重试）。
     */
    internal fun resolveMimeType(fileName: String, platformMime: String?): String {
        val platform = platformMime
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() && it != FALLBACK_MIME }
        if (platform != null) return platform
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (extension in TEXT_EXTENSIONS) "text/plain" else FALLBACK_MIME
    }

    private fun mimeFor(context: Context, fileName: String): String {
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val platform = runCatching {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        }.getOrNull()
        return resolveMimeType(fileName, platform)
    }

    /**
     * 构造可交给外部应用的 content URI。
     *
     * FileProvider 的 external-path 覆盖主共享存储（app 有 MANAGE_EXTERNAL_STORAGE 时可读），
     * 所以共享目录里的大文件不必复制；只有 FileProvider 无法暴露的路径（例如非 primary
     * 外置存储）才复制到 cache 再分享。
     */
    private fun contentUriFor(context: Context, file: File, cacheDir: File): Uri {
        val authority = context.packageName + ".fileprovider"
        runCatching { FileProvider.getUriForFile(context, authority, file) }
            .onFailure { Log.w(TAG, "FileProvider rejected ${file.absolutePath}, copy to cache", it) }
            .getOrNull()
            ?.let {
                Log.i(TAG, "FileProvider direct: ${file.absolutePath} -> $it")
                return it
            }
        val dir = File(cacheDir, CACHE_SUBDIR).apply { mkdirs() }
        val target = File(dir, file.name.ifBlank { "file" })
        file.inputStream().use { input -> target.outputStream().use { output -> input.copyTo(output) } }
        val uri = FileProvider.getUriForFile(context, authority, target)
        Log.i(TAG, "FileProvider cache copy: ${file.absolutePath} -> ${target.absolutePath} -> $uri")
        return uri
    }

    private fun viewIntent(uri: Uri, mime: String, name: String): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            // 部分接收方/系统选择器依赖 ClipData 才能拿到临时读权限。
            // 用 newRawUri 避免依赖 provider 的 getType 返回非空 MIME（未知扩展名可能为 null）。
            clipData = ClipData.newRawUri(name, uri)
        }

    /** 先按真实 MIME 打开；没有应用接受时回退通配 MIME（未知类型/非标准扩展名）。 */
    private fun startView(context: Context, uri: Uri, mime: String, name: String): Boolean {
        val candidates = listOf(mime, ANY_MIME).filter { it.isNotBlank() }.distinct()
        var lastFailure: Throwable? = null
        for (candidate in candidates) {
            try {
                context.startActivity(viewIntent(uri, candidate, name))
                Log.i(TAG, "open $name as $candidate via $uri")
                return true
            } catch (error: ActivityNotFoundException) {
                lastFailure = error
            } catch (error: SecurityException) {
                lastFailure = error
            }
        }
        Log.w(TAG, "No activity can open ${name.ifBlank { "(file)" }} as $mime", lastFailure)
        return false
    }

    /**
     * 文件夹：用本 App 的 WorkspaceDocumentsProvider 目录文档 URI 交给系统文件管理器
     * （vnd.android.document/directory）。不是所有文件管理器都支持外部目录文档，失败时
     * 调用方提示用户；文件打开不依赖该路径。
     */
    private fun startDirectory(context: Context, workspaceRoot: String, entryPath: String): Boolean {
        val authority = context.packageName + ".documents"
        val documentId = buildString {
            append("ws/").append(workspaceRoot)
            if (entryPath.isNotBlank()) append('/').append(entryPath.trimStart('/'))
        }
        val uri = DocumentsContract.buildDocumentUri(authority, documentId)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (error: ActivityNotFoundException) {
            Log.w(TAG, "No file manager can open directory $entryPath", error)
            false
        } catch (error: SecurityException) {
            Log.w(TAG, "No permission to open directory $entryPath", error)
            false
        }
    }

    /**
     * 供存储管理文件行调用：解析文件、准备 content URI / 文件管理器 Intent，再调用系统应用打开。
     * 返回 false 表示没有可处理的应用（或路径解析失败），由调用方 toast。
     */
    internal suspend fun open(
        context: Context,
        repository: WorkspaceRepository,
        workspaceId: String,
        workspaceRoot: String,
        entry: WorkspaceFileEntry,
        cacheDir: File,
    ): Boolean {
        if (entry.isDirectory) return startDirectory(context, workspaceRoot, entry.path)
        val prepared = try {
            withContext(Dispatchers.IO) {
                val file = repository.resolveFile(workspaceId, WorkspaceStorageArea.FILES, entry.path)
                val mime = mimeFor(context, entry.name)
                mime to contentUriFor(context, file, cacheDir)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.w(TAG, "Failed to prepare ${entry.path} for external app", error)
            return false
        }
        return startView(context, prepared.second, prepared.first, entry.name)
    }
}

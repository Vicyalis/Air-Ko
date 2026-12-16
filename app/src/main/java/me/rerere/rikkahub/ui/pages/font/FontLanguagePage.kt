package me.rerere.rikkahub.ui.pages.font

import android.graphics.Typeface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.ChatFontFamily
import me.rerere.rikkahub.data.datastore.CustomFontEntry
import me.rerere.rikkahub.data.datastore.CustomLanguageNote
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.files.FileUtils
import me.rerere.rikkahub.font.FontStorage
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import java.io.File
import kotlin.uuid.Uuid

/**
 * 字体与语言库（第 15 条）：上传 TTF/OTF + 描述；管理自创语言/文字说明。所选字体通过
 * 既有 displaySetting.chatCustomFontPath 应用到聊天；AI 可用 font_library/font_use/font_reset。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FontLanguagePage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsStore: SettingsStore = koinInject()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    var message by remember { mutableStateOf<String?>(null) }
    var pendingFont by remember { mutableStateOf<PendingFont?>(null) }
    var editingFont by remember { mutableStateOf<CustomFontEntry?>(null) }
    var editDescription by remember { mutableStateOf("") }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var editingNote by remember { mutableStateOf<CustomLanguageNote?>(null) }
    var noteName by remember { mutableStateOf("") }
    var noteDesc by remember { mutableStateOf("") }
    var noteSample by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { importFont(context, uri) } }
                .onSuccess { pendingFont = it }
                .onFailure { message = "导入失败：${it.message}" }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("字体与自创语言") },
                navigationIcon = { BackButton() },
                colors = CustomColors.topBarColors,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("用户自定义字体与语言", fontWeight = FontWeight.Bold)
                        Text(
                            "上传 TTF/OTF 并写清“这是什么字体/文字、表达什么、如何使用”。AI 会读到这些描述，可在对话中调用 font_use 切换聊天字体、font_reset 还原；遇到自创文字时会按描述和示例尽力解读，不确定就会先问你。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text("字体会立即作用到聊天正文（与“显示 → 聊天字体”共享同一设置）；缺失字形会回退系统字体。", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            item {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { picker.launch(arrayOf("font/*", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream", "*/*")) }) { Text("上传字体文件") }
                    TextButton(onClick = {
                        scope.launch {
                            settingsStore.update { it.copy(displaySetting = it.displaySetting.copy(chatFontFamily = ChatFontFamily.DEFAULT, chatCustomFontPath = "", chatCustomFontName = "")) }
                            message = "已切回默认字体"
                        }
                    }) { Text("切回默认字体") }
                }
            }
            message?.let { item { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) } }
            item { Text("字体库（${settings.fontLibrary.size}）", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium) }
            if (settings.fontLibrary.isEmpty()) {
                item { Text("还没有字体。点“上传字体文件”选择 TTF/OTF；导入后会让你填写字体描述。", style = MaterialTheme.typography.bodyMedium) }
            }
            items(settings.fontLibrary, key = { it.id }) { font ->
                val active = settings.displaySetting.chatFontFamily == ChatFontFamily.CUSTOM && settings.displaySetting.chatCustomFontPath == font.relativePath
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(font.name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            if (active) Text("当前使用中", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                        }
                        Text(
                            font.description.ifBlank { "（没有描述；AI 只能知道有这种字体，无法理解字形/含义）" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text("预览：The quick brown fox · 天地玄黄 123", style = MaterialTheme.typography.bodyMedium, fontFamily = me.rerere.rikkahub.ui.theme.rememberChatFontFamily(settings.displaySetting.copy(chatFontFamily = ChatFontFamily.CUSTOM, chatCustomFontPath = font.relativePath, chatCustomFontName = font.name)))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilledTonalButton(onClick = {
                                scope.launch {
                                    settingsStore.update {
                                        it.copy(displaySetting = it.displaySetting.copy(chatFontFamily = ChatFontFamily.CUSTOM, chatCustomFontPath = font.relativePath, chatCustomFontName = font.name))
                                    }
                                    message = "已启用字体：${font.name}"
                                }
                            }) { Text(if (active) "已启用" else "用于聊天") }
                            TextButton(onClick = { editingFont = font; editDescription = font.description }) { Text("编辑描述") }
                            TextButton(onClick = {
                                scope.launch {
                                    settingsStore.update { s ->
                                        val wasActive = s.displaySetting.chatFontFamily == ChatFontFamily.CUSTOM && s.displaySetting.chatCustomFontPath == font.relativePath
                                        s.copy(
                                            fontLibrary = s.fontLibrary.filterNot { it.id == font.id },
                                            displaySetting = if (wasActive) s.displaySetting.copy(chatFontFamily = ChatFontFamily.DEFAULT, chatCustomFontPath = "", chatCustomFontName = "") else s.displaySetting,
                                        )
                                    }
                                    FontStorage.resolve(context, font.relativePath)?.delete()
                                    message = "已删除字体：${font.name}"
                                }
                            }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
            item {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("自创语言 / 文字（${settings.languageNotes.size}）", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { editingNote = null; noteName = ""; noteDesc = ""; noteSample = ""; showLanguageDialog = true }) { Text("新增语言说明") }
                }
            }
            if (settings.languageNotes.isEmpty()) {
                item { Text("还没有自创语言说明。你可以记录一套自创文字/语言的字母表、含义、语法和示例，AI 会在对话中参考。", style = MaterialTheme.typography.bodyMedium) }
            }
            items(settings.languageNotes, key = { it.id }) { note ->
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(note.name, fontWeight = FontWeight.Bold)
                        Text(note.description, style = MaterialTheme.typography.bodySmall)
                        if (note.sample.isNotBlank()) Text("示例：${note.sample}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row {
                            TextButton(onClick = { editingNote = note; noteName = note.name; noteDesc = note.description; noteSample = note.sample; showLanguageDialog = true }) { Text("编辑") }
                            TextButton(onClick = {
                                scope.launch { settingsStore.update { s -> s.copy(languageNotes = s.languageNotes.filterNot { it.id == note.id }) } }
                            }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }

    pendingFont?.let { pending ->
        var name by remember(pending) { mutableStateOf(pending.displayName) }
        var desc by remember(pending) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pendingFont = null; FontStorage.resolve(context, pending.relativePath)?.delete() },
            title = { Text("添加字体描述") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("字体名称（AI 用它引用）") }, singleLine = true)
                    OutlinedTextField(desc, { desc = it }, label = { Text("字体描述：外观、用途、字形/文字含义、示例") }, minLines = 4)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val entry = CustomFontEntry(
                            id = Uuid.random().toString(),
                            name = name.trim().ifBlank { "自定义字体" },
                            relativePath = pending.relativePath,
                            description = desc.trim(),
                        )
                        settingsStore.update { s ->
                            s.copy(
                                fontLibrary = s.fontLibrary + entry,
                                displaySetting = s.displaySetting.copy(chatFontFamily = ChatFontFamily.CUSTOM, chatCustomFontPath = entry.relativePath, chatCustomFontName = entry.name),
                            )
                        }
                        pendingFont = null
                        message = "已添加并启用字体：${entry.name}"
                    }
                }) { Text("保存并启用") }
            },
            dismissButton = {
                TextButton(onClick = { pendingFont = null; FontStorage.resolve(context, pending.relativePath)?.delete() }) { Text("取消") }
            },
        )
    }

    editingFont?.let { font ->
        AlertDialog(
            onDismissRequest = { editingFont = null },
            title = { Text("编辑字体描述") },
            text = {
                OutlinedTextField(editDescription, { editDescription = it }, label = { Text("字体描述") }, minLines = 4)
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        settingsStore.update { s ->
                            s.copy(fontLibrary = s.fontLibrary.map { if (it.id == font.id) it.copy(description = editDescription.trim()) else it })
                        }
                        editingFont = null
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editingFont = null }) { Text("取消") } },
        )
    }

    if (showLanguageDialog) {
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            title = { Text(if (editingNote == null) "新增自创语言/文字" else "编辑语言说明") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(noteName, { noteName = it }, label = { Text("名称") }, singleLine = true)
                    OutlinedTextField(noteDesc, { noteDesc = it }, label = { Text("含义、规则、字母/词映射（越具体 AI 越容易理解）") }, minLines = 5)
                    OutlinedTextField(noteSample, { noteSample = it }, label = { Text("示例文本（可选）") }, minLines = 2)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val name = noteName.trim().ifBlank { "未命名文字" }
                        val desc = noteDesc.trim()
                        val sample = noteSample.trim()
                        val existing = editingNote
                        settingsStore.update { s ->
                            if (existing == null) {
                                s.copy(languageNotes = s.languageNotes + CustomLanguageNote(Uuid.random().toString(), name, desc, sample))
                            } else {
                                s.copy(languageNotes = s.languageNotes.map { if (it.id == existing.id) it.copy(name = name, description = desc, sample = sample) else it })
                            }
                        }
                        showLanguageDialog = false
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showLanguageDialog = false }) { Text("取消") } },
        )
    }
}

private data class PendingFont(val relativePath: String, val displayName: String)

private fun importFont(context: android.content.Context, uri: Uri): PendingFont {
    val originalName = FileUtils.getFileNameFromUri(context, uri)?.takeIf { it.isNotBlank() } ?: "custom_font.ttf"
    val ext = originalName.substringAfterLast('.', "ttf").lowercase().takeIf { it in setOf("ttf", "otf", "ttc") } ?: "ttf"
    val dir = File(context.filesDir, FileFolders.FONTS).apply { mkdirs() }
    val file = File(dir, "font_${Uuid.random()}.$ext")
    val tmp = File(dir, "font_import_${System.currentTimeMillis()}.tmp")
    try {
        context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { output -> input.copyTo(output) } }
            ?: error("无法打开所选文件")
        runCatching { Typeface.createFromFile(tmp) }.onFailure { error ->
            throw IllegalArgumentException(error.message ?: "不是有效的字体文件", error)
        }
        if (!tmp.renameTo(file)) error("无法保存字体文件")
        val relative = FileUtils.getRelativePathInFilesDir(context.filesDir, file) ?: "${FileFolders.FONTS}/${file.name}"
        return PendingFont(relative, originalName.substringBeforeLast('.'))
    } catch (e: Throwable) {
        tmp.delete()
        file.delete()
        throw e
    }
}

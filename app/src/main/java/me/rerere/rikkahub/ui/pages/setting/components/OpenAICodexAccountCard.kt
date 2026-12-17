package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.openai.OpenAICodexModels
import me.rerere.ai.provider.providers.openai.OpenAICodexOAuth
import me.rerere.rikkahub.data.ai.openai.OpenAIAuthRepository
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.toast.ToastType
import okhttp3.OkHttpClient
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * OpenAI 官方 provider 的「ChatGPT 账号（Codex OAuth）」卡片。
 *
 * 显示登录状态（套餐/邮箱/令牌到期时间）、登录/取消/退出/刷新按钮、账号额度说明与 Codex 模型说明。
 * 真正的令牌只存在 Android Keystore 加密后的 SharedPreferences 中；这里只消费不含 token 的
 * [OpenAICodexOAuth.SessionInfo]。
 */
@Composable
fun OpenAICodexAccountCard(
    provider: ProviderSetting.OpenAI,
    onEdit: (ProviderSetting) -> Unit,
) {
    val context = LocalContext.current
    val okHttpClient: OkHttpClient = koinInject()
    val toaster = LocalToaster.current
    val repository = remember(context, okHttpClient) { OpenAIAuthRepository(context, okHttpClient) }
    val session by repository.session.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var loggingIn by remember { mutableStateOf(false) }
    var loggingOut by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var loginJob by remember { mutableStateOf<Job?>(null) }
    var lastAction by remember { mutableStateOf<String?>(null) }

    val addedPresetCount = OpenAICodexModels.presets.count { preset ->
        provider.models.any { it.modelId == preset.modelId }
    }

    CardGroup {
        formItem(
            headlineContent = { Text("ChatGPT 账号登录") },
            supportingContent = {
                Text(
                    "用 ChatGPT 账号登录，消耗订阅额度（非 API Key 计费）。"
                )
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (session != null) {
                    LoggedInSummary(session = session!!)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (loggingOut || refreshing) return@OutlinedButton
                                loggingOut = true
                                errorMessage = null
                                scope.launch {
                                    try {
                                        repository.logout()
                                        lastAction = "已退出 ChatGPT 账号，本机令牌已清除。"
                                        toaster.show("已退出 ChatGPT 账号", type = ToastType.Success)
                                    } catch (e: Exception) {
                                        errorMessage = e.message ?: "退出登录失败"
                                    } finally {
                                        loggingOut = false
                                    }
                                }
                            },
                            enabled = !loggingOut && !refreshing,
                        ) {
                            if (loggingOut) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text("退出登录")
                        }
                        TextButton(
                            onClick = {
                                if (refreshing || loggingOut) return@TextButton
                                refreshing = true
                                errorMessage = null
                                scope.launch {
                                    val result = repository.refreshNow()
                                    refreshing = false
                                    result.onSuccess {
                                        lastAction = "令牌已刷新，新的到期时间已更新。"
                                        toaster.show("ChatGPT 令牌已刷新", type = ToastType.Success)
                                    }.onFailure {
                                        errorMessage = it.message ?: "刷新令牌失败"
                                    }
                                }
                            },
                            enabled = !refreshing && !loggingOut,
                        ) {
                            if (refreshing) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text("立即刷新令牌")
                        }
                    }
                    if (!session!!.hasRefreshToken) {
                        Notice(
                            text = "本次登录没有拿到 refresh_token：access token 过期后需要退出并重新登录。",
                            isError = true,
                        )
                    }
                } else {
                    Button(
                        onClick = {
                            if (loggingIn) return@Button
                            loggingIn = true
                            errorMessage = null
                            lastAction = null
                            loginJob = scope.launch {
                                try {
                                    val result = repository.login(context)
                                    result.onSuccess {
                                        lastAction = "登录成功。点击页面底部「保存」后，账号模式即用于新对话。"
                                        toaster.show("已登录 ChatGPT 账号", type = ToastType.Success)
                                    }.onFailure {
                                        errorMessage = it.message ?: "登录失败"
                                    }
                                } finally {
                                    loggingIn = false
                                    loginJob = null
                                }
                            }
                        },
                        enabled = !loggingIn,
                    ) {
                        if (loggingIn) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text("等待浏览器完成授权…")
                        } else {
                            Text("登录 ChatGPT 账号")
                        }
                    }
                    if (loggingIn) {
                        TextButton(onClick = { loginJob?.cancel() }) {
                            Text("取消登录")
                        }
                    }
                    if (!loggingIn) {
                        Text(
                            "将打开浏览器登录（回调 localhost:1455/1457）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                errorMessage?.let { message ->
                    Notice(text = message, isError = true)
                }
                lastAction?.let { message ->
                    Notice(text = message, isError = false)
                }
            }
        }

        formItem(
            headlineContent = { Text("账号额度说明") },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Bullet("消耗 ChatGPT 订阅额度，不是 API 余额；额度与限速由套餐决定，Air-Ko 查不到剩余额度。")
                Bullet("仅支持 Codex 文本对话与工具调用；Embedding、图片生成、余额查询请用 API Key。")
                Bullet("令牌由 Android Keystore 加密保存；不保存账号密码、不写入设置或日志。")
            }
        }

        formItem(
            headlineContent = { Text("账号模式模型") },
            supportingContent = {
                Text(
                    "账号模式固定请求 https://chatgpt.com/backend-api/codex/responses，只支持 ChatGPT/Codex 后端开放的模型。" +
                        "下面是从 Codex CLI 2026-12 模型目录整理的预设；实际可用性取决于你的套餐，未列出的模型可在「模型」页手动添加 model id。"
                )
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "已添加 $addedPresetCount / ${OpenAICodexModels.presets.size} 个 Codex 预设模型",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (addedPresetCount == OpenAICodexModels.presets.size) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Text(
                    text = OpenAICodexModels.presets.joinToString("、") { it.modelId },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        val merged = OpenAICodexModels.mergeInto(provider.models)
                        onEdit(provider.copy(models = merged))
                        val added = merged.size - provider.models.size
                        lastAction = if (added > 0) {
                            "已添加 $added 个 Codex 预设模型。记得点击页面底部「保存」。"
                        } else {
                            "所有 Codex 预设模型都已存在。"
                        }
                    },
                    enabled = addedPresetCount < OpenAICodexModels.presets.size,
                ) {
                    Text(if (addedPresetCount == 0) "添加 Codex 预设模型" else "补齐 Codex 预设模型")
                }
                Text(
                    "切换认证方式或添加模型后，请点击页面底部「保存」才会写入设置。API Key 与 ChatGPT 账号两种模式互斥：账号模式忽略 API Key、Base URL 与路径字段。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun LoggedInSummary(session: OpenAICodexOAuth.SessionInfo) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "已登录",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = session.planDisplayName,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            if (session.email.isNotBlank()) {
                Text(
                    text = session.email,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (session.accountId.isNotBlank()) {
                Text(
                    text = "账号 ID：${maskAccountId(session.accountId)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            val expiresText = if (session.expiresAt > 0L) {
                "access token 有效期至 ${formatEpoch(session.expiresAt)}，到期前 5 分钟自动刷新；请求被 401 拒绝时会强制刷新并重试一次。"
            } else {
                "access token 到期时间未知；请求前会自动刷新。"
            }
            Text(
                text = expiresText,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun Notice(text: String, isError: Boolean) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isError) MaterialTheme.colorScheme.errorContainer else CustomColors.listItemColors.containerColor,
        contentColor = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun Bullet(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("•", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun maskAccountId(accountId: String): String {
    if (accountId.length <= 10) return accountId
    return accountId.take(4) + "…" + accountId.takeLast(4)
}

private fun formatEpoch(epochSeconds: Long): String = runCatching {
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.getDefault())
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochSecond(epochSeconds))
}.getOrDefault("未知时间")

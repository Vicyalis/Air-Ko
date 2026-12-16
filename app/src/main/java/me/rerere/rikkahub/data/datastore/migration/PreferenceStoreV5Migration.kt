package me.rerere.rikkahub.data.datastore.migration

import android.util.Log
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.utils.JsonInstant

private const val TAG = "PreferenceStoreV5Migration"
private const val QUICK_MESSAGE_IDS_KEY = "quickMessageIds"

/**
 * W0 范围重置: 一次性清掉已删除的「快捷消息」与「SSH 远程主机」留下的设置数据。
 *
 * - 删除 DataStore 里的 `quick_messages` / `ssh_hosts` key;
 * - 从 `assistants` JSON 中移除每个助手的 `quickMessageIds`, 其它字段(含未知字段)原样保留;
 * - 其它设置(模型 / 主题 / 提供商等)完全不动。
 *
 * 旧版本(V1–V4)的迁移逻辑不重写: 它们可能还会写出 quickMessages/quickMessageIds,
 * 最终由本迁移统一清掉。`ssh_hosts` 的存在与否不能只看 key (历史迁移可能已处理),
 * 设备上旧的 SSH 凭据由启动时的 `LegacySshCleanup` 无条件清理。
 */
class PreferenceStoreV5Migration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean {
        val version = currentData[SettingsStore.VERSION]
        return version == null || version < 5
    }

    override suspend fun migrate(currentData: Preferences): Preferences {
        val prefs = currentData.toMutablePreferences()
        prefs.remove(LEGACY_QUICK_MESSAGES)
        prefs.remove(LEGACY_SSH_HOSTS)
        prefs[SettingsStore.ASSISTANTS]?.let { json ->
            migrateAssistantsRemoveQuickMessageIds(json)?.let { migrated ->
                prefs[SettingsStore.ASSISTANTS] = migrated
            }
        }
        prefs[SettingsStore.VERSION] = 5
        return prefs.toPreferences()
    }

    override suspend fun cleanUp() {}

    internal companion object {
        val LEGACY_QUICK_MESSAGES = stringPreferencesKey("quick_messages")
        val LEGACY_SSH_HOSTS = stringPreferencesKey("ssh_hosts")
    }
}

/**
 * 从 assistants JSON 数组里移除每个助手的 `quickMessageIds` 字段。
 *
 * 保留所有其它字段(包括本版本不认识的字段), 不重排已有内容以外的任何东西;
 * 解析失败时返回 null, 调用方保持原值并记日志, 不能因为清理失败让设置整体丢失。
 */
internal fun migrateAssistantsRemoveQuickMessageIds(assistantsJson: String): String? {
    return runCatching {
        val root = JsonInstant.parseToJsonElement(assistantsJson) as? JsonArray ?: return@runCatching null
        var changed = false
        val migrated = JsonArray(
            root.map { element ->
                val assistant = element as? JsonObject ?: return@map element
                if (QUICK_MESSAGE_IDS_KEY !in assistant) return@map element
                changed = true
                JsonObject(assistant.toMutableMap().apply { remove(QUICK_MESSAGE_IDS_KEY) })
            }
        )
        if (changed) JsonInstant.encodeToString(migrated) else assistantsJson
    }.onFailure {
        // JVM 单测里 android.util.Log 是空壳, 记日志失败不能影响清理流程
        runCatching { Log.w(TAG, "remove quickMessageIds from assistants failed; keeping raw value", it) }
    }.getOrNull()
}

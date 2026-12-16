package me.rerere.rikkahub.data.security

import android.content.Context
import android.util.Log
import java.security.KeyStore

/**
 * 一次性清除已删除的 SSH 远程主机功能在设备上留下的本地凭据。
 *
 * SSH 功能在 W0 被彻底删除; 旧版本可能留下:
 * - SharedPreferences 文件 `airko_ssh_secrets` (加密后的密码/私钥);
 * - Android Keystore 别名 `airko_ssh_secret_key` (解密密钥)。
 *
 * 这两项只被已删除的 SshSecretStore 使用, 无条件清理是安全的; 不存在时是 no-op。
 * 所有异常都吞掉并记日志, 不影响启动。
 */
object LegacySshCleanup {
    private const val TAG = "LegacySshCleanup"
    private const val LEGACY_PREFS_NAME = "airko_ssh_secrets"
    private const val LEGACY_KEY_ALIAS = "airko_ssh_secret_key"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    fun cleanup(context: Context) {
        val appContext = context.applicationContext
        runCatching {
            appContext.deleteSharedPreferences(LEGACY_PREFS_NAME)
            Log.i(TAG, "legacy SSH secret preferences removed")
        }.onFailure {
            Log.w(TAG, "remove legacy SSH secret preferences failed", it)
        }
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(LEGACY_KEY_ALIAS)) {
                keyStore.deleteEntry(LEGACY_KEY_ALIAS)
                Log.i(TAG, "legacy SSH keystore alias removed")
            }
        }.onFailure {
            Log.w(TAG, "remove legacy SSH keystore alias failed", it)
        }
    }
}

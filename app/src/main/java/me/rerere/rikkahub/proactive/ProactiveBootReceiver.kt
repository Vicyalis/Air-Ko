package me.rerere.rikkahub.proactive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.SettingsStore

/** Restarts the opt-in proactive background loop after reboot if the user left it enabled. */
class ProactiveBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != "android.intent.action.QUICKBOOT_POWERON") return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settingsStore = org.koin.core.context.GlobalContext.get().get<SettingsStore>()
                if (settingsStore.awaitLoaded().proactive.enabled) ProactiveService.start(context.applicationContext)
            } catch (_: Throwable) {
            } finally {
                pending.finish()
            }
        }
    }
}

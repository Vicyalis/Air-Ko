package me.rerere.rikkahub.virtualscreen

import android.annotation.SuppressLint
import android.app.Application
import android.app.Instrumentation
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log

/**
 * Creates an Android Context that reports itself as com.android.shell.
 *
 * This runs inside a Shizuku UserService, where the process already has shell (uid 2000)
 * privileges. Adapted from niki914/zafiro (MIT), "privileged/ShellContext.kt".
 * It is only used to construct a DisplayManager and resolve launcher intents.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
internal class ShizukuShellContext private constructor(base: Context) : ContextWrapper(base) {
    override fun getPackageName(): String = SHELL_PACKAGE
    override fun getOpPackageName(): String = SHELL_PACKAGE

    override fun getAttributionSource(): AttributionSource =
        AttributionSource.Builder(SHELL_UID).setPackageName(SHELL_PACKAGE).build()

    override fun getApplicationContext(): Context = this

    companion object {
        private const val TAG = "VirtualDisplayCtx"
        const val SHELL_PACKAGE = "com.android.shell"
        const val SHELL_UID = 2000

        fun create(): Context {
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            val thread = activityThreadClass.getMethod("currentActivityThread").invoke(null)
                ?: createActivityThread(activityThreadClass)
            val system = activityThreadClass.getDeclaredMethod("getSystemContext").invoke(thread) as Context
            val context = ShizukuShellContext(system)
            try {
                val initialApp = activityThreadClass.getDeclaredField("mInitialApplication").apply { isAccessible = true }
                if (initialApp.get(thread) == null) {
                    val app = Instrumentation.newApplication(Application::class.java, context)
                    initialApp.set(thread, app)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "initial app init skipped", e)
            }
            return context
        }

        private fun createActivityThread(activityThreadClass: Class<*>): Any {
            val thread = activityThreadClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            activityThreadClass.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, thread)
            activityThreadClass.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(thread, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    val controllerClass = Class.forName("android.app.ConfigurationController")
                    val internalClass = Class.forName("android.app.ActivityThreadInternal")
                    val controller = controllerClass.getDeclaredConstructor(internalClass)
                        .apply { isAccessible = true }
                        .newInstance(thread)
                    activityThreadClass.getDeclaredField("mConfigurationController").apply { isAccessible = true }
                        .set(thread, controller)
                }
            }
            runCatching {
                val bindDataClass = Class.forName("android.app.ActivityThread\$AppBindData")
                val bindData = bindDataClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                bindDataClass.getDeclaredField("appInfo").apply { isAccessible = true }
                    .set(bindData, ApplicationInfo().apply { packageName = SHELL_PACKAGE })
                activityThreadClass.getDeclaredField("mBoundApplication").apply { isAccessible = true }
                    .set(thread, bindData)
            }
            return thread
        }
    }
}

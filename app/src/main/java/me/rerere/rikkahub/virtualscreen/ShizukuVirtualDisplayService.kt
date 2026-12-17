package me.rerere.rikkahub.virtualscreen

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Display
import android.view.InputEvent
import android.view.MotionEvent
import android.view.Surface
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

/**
 * Shizuku UserService 内的虚拟屏服务（与 Air-Ko app 进程分离，以 shell/root 身份运行）。
 *
 * The virtual-display/surface/input plumbing is adapted from niki914/zafiro (MIT, 2026-12-14
 * snapshot): ShizukuVirtualDisplayService.kt, DisplayFlags.

 * It only creates a display and injects input; the app process owns the ImageReader and the
 * visible preview surface, so no bitmap crosses Binder.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
class ShizukuVirtualDisplayService : IShizukuVirtualDisplayService.Stub() {
    private val context: Context by lazy { ShizukuShellContext.create() }
    private val displays = ConcurrentHashMap<Int, VirtualDisplay>()
    private val displaySeq = AtomicInteger(1)
    private val launchLock = Any()
    private var clientToken: IBinder? = null
    private val deathRecipient = IBinder.DeathRecipient { destroy() }

    private val displayManager: DisplayManager by lazy {
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }
            .newInstance(context)
    }

    private val taskManager: Any by lazy {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
    }

    override fun registerClient(token: IBinder?) {
        if (token == null) return
        try {
            clientToken?.unlinkToDeath(deathRecipient, 0)
        } catch (_: Throwable) {
        }
        clientToken = token
        try {
            token.linkToDeath(deathRecipient, 0)
        } catch (e: Throwable) {
            Log.w(TAG, "linkToDeath failed", e)
        }
    }

    override fun createVirtualDisplay(surface: Surface?, width: Int, height: Int, dpi: Int): Int {
        if (surface == null || width <= 0 || height <= 0 || dpi <= 0) return -1
        return try {
            createDisplay(surface, width, height, dpi, trusted = true)
        } catch (e: SecurityException) {
            Log.w(TAG, "trusted virtual display rejected; trying untrusted", e)
            try {
                createDisplay(surface, width, height, dpi, trusted = false)
            } catch (e2: Throwable) {
                Log.e(TAG, "createVirtualDisplay untrusted failed", e2)
                -1
            }
        } catch (e: Throwable) {
            Log.e(TAG, "createVirtualDisplay failed", e)
            -1
        }
    }

    override fun releaseDisplay(displayId: Int) {
        displays.remove(displayId)?.let { display ->
            runCatching { display.release() }.onFailure { Log.w(TAG, "release $displayId failed", it) }
        }
    }

    override fun startApp(displayId: Int, packageName: String): Int {
        synchronized(launchLock) {
            if (!displays.containsKey(displayId)) return START_ERROR
            if (isForegroundOnMain(packageName)) return START_IN_USE_ON_MAIN
            val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: return START_NOT_FOUND
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
            val started = runCatching {
                val startMethod = taskManager.javaClass.methods.first {
                    it.name == "startActivityAsUser" && it.parameterTypes.size == 12
                }
                val result = startMethod.invoke(
                    taskManager,
                    null,
                    ShizukuShellContext.SHELL_PACKAGE,
                    null,
                    launchIntent,
                    null,
                    null,
                    null,
                    0,
                    0,
                    null,
                    options,
                    USER_CURRENT,
                ) as Int
                result >= 0
            }.getOrElse { error ->
                Log.w(TAG, "startActivityAsUser failed, fallback to am start", error)
                val component = launchIntent.component?.flattenToShortString() ?: return START_NOT_FOUND
                executeShellCommand("am", "start", "--display", "$displayId", "-n", component)
            }
            return if (started) START_OK else START_ERROR
        }
    }

    override fun destroy() {
        try {
            clientToken?.unlinkToDeath(deathRecipient, 0)
        } catch (_: Throwable) {
        }
        displays.values.forEach { display ->
            runCatching { display.release() }
        }
        displays.clear()
        try {
            exitProcess(0)
        } catch (_: Throwable) {
        }
    }

    override fun injectMotionEvent(displayId: Int, event: MotionEvent?) {
        if (event == null) return
        try {
            VirtualDisplayInputInjector.inject(displayId, event)
        } finally {
            runCatching { event.recycle() }
        }
    }

    private fun createDisplay(surface: Surface, width: Int, height: Int, dpi: Int, trusted: Boolean): Int {
        val flags = VirtualDisplayFlags.compute(Build.VERSION.SDK_INT, trusted)
        // 一个 UserService 可同时创建多块虚拟屏：名字加序号，方便 dumpsys display 区分。
        val display = displayManager.createVirtualDisplay(
            "$DISPLAY_NAME-${displaySeq.getAndIncrement()}",
            width,
            height,
            dpi,
            surface,
            flags,
        ) ?: return -1
        val id = display.display.displayId
        displays[id] = display
        setImePolicy(id)
        return id
    }

    private fun setImePolicy(displayId: Int) {
        runCatching {
            val windowGlobal = Class.forName("android.view.WindowManagerGlobal")
            val window = windowGlobal.getMethod("getWindowManagerService").invoke(null)!!
            window.javaClass.getMethod("setDisplayImePolicy", Int::class.java, Int::class.java)
                .invoke(window, displayId, IME_POLICY_LOCAL)
        }.onFailure { Log.w(TAG, "setDisplayImePolicy failed for $displayId", it) }
    }

    private fun isForegroundOnMain(packageName: String): Boolean = runCatching {
        val method = taskManager.javaClass.getMethod("getAllRootTaskInfosOnDisplay", Int::class.java)
        val tasks = method.invoke(taskManager, Display.DEFAULT_DISPLAY) as? List<*> ?: return@runCatching false
        val top = tasks.firstOrNull() ?: return@runCatching false
        val component = top.javaClass.getField("topActivity").get(top) as? ComponentName
        component?.packageName == packageName
    }.getOrDefault(false)

    private fun executeShellCommand(vararg command: String): Boolean = runCatching {
        val process = Runtime.getRuntime().exec(command)
        val finished = process.waitFor(5, TimeUnit.SECONDS)
        if (!finished) {
            process.destroy()
            return@runCatching false
        }
        process.exitValue() == 0
    }.getOrDefault(false)

    companion object {
        private const val TAG = "AirKoVirtualDisplay"
        private const val DISPLAY_NAME = "airko-agent-vd"
        private const val USER_CURRENT = -2
        private const val IME_POLICY_LOCAL = 0

        const val START_OK = 0
        const val START_IN_USE_ON_MAIN = 1
        const val START_NOT_FOUND = 2
        const val START_ERROR = 3
    }
}

@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
private object VirtualDisplayInputInjector {
    private const val TAG = "AirKoVirtualDisplay"
    private const val INJECT_INPUT_EVENT_MODE_ASYNC = 0

    private val inputManagerInstance: Any?
    private val injectMethod: Method?
    private val setDisplayIdMethod: Method?

    init {
        var im: Any? = null
        var inject: Method? = null
        var setDisplayId: Method? = null
        try {
            val inputManagerClass = runCatching {
                Class.forName("android.hardware.input.InputManagerGlobal")
            }.getOrElse {
                Class.forName("android.hardware.input.InputManager")
            }
            im = inputManagerClass.getMethod("getInstance").invoke(null)
            inject = inputManagerClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            setDisplayId = runCatching {
                InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            }.getOrElse {
                MotionEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            }.apply { isAccessible = true }
        } catch (e: Throwable) {
            Log.e(TAG, "InputInjector reflection init failed", e)
        }
        inputManagerInstance = im
        injectMethod = inject
        setDisplayIdMethod = setDisplayId
    }

    fun inject(displayId: Int, event: MotionEvent): Boolean {
        val im = inputManagerInstance ?: return false
        val inject = injectMethod ?: return false
        val setDisplay = setDisplayIdMethod ?: return false
        return try {
            setDisplay.invoke(event, displayId)
            inject.invoke(im, event, INJECT_INPUT_EVENT_MODE_ASYNC) as? Boolean ?: true
        } catch (e: Throwable) {
            Log.w(TAG, "injectInputEvent failed for displayId=$displayId", e)
            false
        }
    }
}

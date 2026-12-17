package me.rerere.rikkahub.virtualscreen

import android.content.Context
import android.util.Base64
import android.view.MotionEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.agentcontrol.AgentPointer
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.device.ShizukuSupport
import me.rerere.rikkahub.device.deviceListApps

/**
 * Tools for the Shizuku virtual display. These are intentionally separate from device_*
 * rather than silently redirecting it: the model can see explicitly whether an action is
 * going to the background virtual screen or the physical display.
 *
 * The virtual display is the preferred surface for app tasks that should not disturb the
 * user's foreground screen. If virtual_display fails to start, the model can fall back to
 * device_* (the physical screen) with a note to the user.
 */
class VirtualScreenTools(
    private val context: Context,
    private val settingsStore: SettingsStore,
) {
    private val ask: (JsonElement) -> Boolean = {
        !settingsStore.settingsFlow.value.deviceAgentAutoApprove
    }

    private val readTools: List<Tool> get() = listOf(statusTool, screenshotTool, waitTool)
    private val actionTools: List<Tool> get() = listOf(openTool, tapTool, longPressTool, swipeTool, typeTool, keyTool, closeTool)

    fun getTools(): List<Tool> = readTools + actionTools

    private fun result(ok: Boolean, message: String, extra: Map<String, Any?> = emptyMap()): List<UIMessagePart> {
        val json = buildJsonObject {
            put("ok", ok)
            put("message", message)
            extra.forEach { (k, v) ->
                when (v) {
                    null -> {}
                    is Boolean -> put(k, v)
                    is Int -> put(k, v)
                    is Long -> put(k, v)
                    is Number -> put(k, v.toDouble())
                    else -> put(k, v.toString())
                }
            }
        }
        return listOf(UIMessagePart.Text(json.toString()))
    }

    private fun stateError(): List<UIMessagePart>? {
        val state = VirtualDisplayManager.state.value
        if (state.phase != VirtualDisplayPhase.RUNNING) {
            return result(false, "虚拟屏尚未运行。先调用 virtual_screen_open 打开目标应用。", mapOf("phase" to state.phase.name, "error" to state.error))
        }
        return null
    }

    private fun requireInt(args: JsonElement, name: String): Int =
        args.jsonObject[name]?.jsonPrimitive?.intOrNull ?: error("$name is required")

    private fun requireDouble(args: JsonElement, name: String): Double =
        args.jsonObject[name]?.jsonPrimitive?.doubleOrNull ?: error("$name is required")

    private fun pointerAt(x: Float, y: Float, label: String) {
        val m = VirtualDisplayManager.state.value.metrics ?: return
        AgentPointer.showVirtual(x, y, m.width, m.height, label)
    }

    private val statusTool = Tool(
        name = "virtual_screen_status",
        description = "Check whether the background virtual screen is running, which app is on it, and its pixel size. Call this before using the other virtual_screen_* tools.",
        parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
        concurrencySafe = true,
        execute = {
            val state = VirtualDisplayManager.state.value
            val m = state.metrics
            result(
                ok = state.phase == VirtualDisplayPhase.RUNNING,
                message = when (state.phase) {
                    VirtualDisplayPhase.RUNNING -> "虚拟屏正在后台运行；请优先用 virtual_screen_* 操作它，以免干扰用户主屏。"
                    VirtualDisplayPhase.IDLE -> "虚拟屏未运行。"
                    else -> state.error ?: "虚拟屏状态：${state.phase.name}"
                },
                extra = mapOf(
                    "phase" to state.phase.name,
                    "app" to state.appLabel,
                    "package" to state.packageName,
                    "width" to m?.width,
                    "height" to m?.height,
                    "dpi" to m?.dpi,
                    "error" to state.error,
                    "screenshot_tool" to "virtual_screen_screenshot",
                ),
            )
        },
    )

    private val openTool = Tool(
        name = "virtual_screen_open",
        description = "Open an installed Android app on the background virtual screen (not on the user's physical screen). Pass an app name or package name. The virtual display requires Shizuku/Sui; if it fails, explain that and use device_* only if the user agrees to possibly disturbing the physical screen.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("app", buildJsonObject {
                        put("type", "string")
                        put("description", "App name or package name, e.g. '设置' or 'com.android.settings'")
                    })
                },
                required = listOf("app"),
            )
        },
        needsApproval = { ask(it) },
        execute = { args ->
            val target = args.jsonObject["app"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (target.isEmpty()) return@Tool result(false, "app is required")
            val app = withContext(Dispatchers.Default) {
                val apps = context.deviceListApps(limit = 500)
                apps.firstOrNull { it.packageName.equals(target, true) || it.label.equals(target, true) }
                    ?: apps.firstOrNull { it.packageName.contains(target, true) || it.label.contains(target, true) }
            } ?: return@Tool result(false, "app not found: $target")
            val outcome = VirtualDisplayManager.openApp(app.packageName, app.label)
            val failure = outcome.exceptionOrNull()
            if (failure == null) {
                result(true, "已在虚拟屏打开 ${app.label}。用 virtual_screen_screenshot 查看画面；坐标使用虚拟屏像素。", mapOf("package" to app.packageName, "app" to app.label))
            } else {
                result(false, failure.message ?: "无法打开虚拟屏", mapOf("package" to app.packageName, "app" to app.label))
            }
        },
    )

    private val screenshotTool = Tool(
        name = "virtual_screen_screenshot",
        description = "Capture the current background virtual screen as an image for you to inspect. Returns screen_width/screen_height (virtual display pixel space) and image_width/image_height (image may be scaled). Use coordinates in virtual display pixels for virtual_screen_tap/swipe.",
        parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
        concurrencySafe = false,
        execute = {
            stateError()?.let { return@Tool it }
            delay(250)
            val state = VirtualDisplayManager.state.value
            val frame = VirtualDisplayManager.latestFrame()
                ?: return@Tool result(false, "还没有收到虚拟屏画面；稍后重试。")
            val w = state.metrics?.width ?: frame.width
            val h = state.metrics?.height ?: frame.height
            val jpeg = VirtualDisplayManager.screenshotJpeg() ?: return@Tool result(false, "虚拟屏截图失败")
            val imageW = if (frame.width <= 1200) frame.width else 1200
            val imageH = if (frame.width <= 1200) frame.height else (frame.height * 1200 / frame.width).coerceAtLeast(1)
            val base64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
            listOf(
                UIMessagePart.Text(
                    buildJsonObject {
                        put("ok", true)
                        put("app", state.appLabel ?: state.packageName ?: "")
                        put("screen_width", w)
                        put("screen_height", h)
                        put("image_width", imageW)
                        put("image_height", imageH)
                        put("hint", "Coordinates for virtual_screen_tap/swipe/long_press are in virtual display pixels (screen_width x screen_height).")
                    }.toString()
                ),
                UIMessagePart.Image("data:image/jpeg;base64,$base64"),
            )
        },
    )

    private val tapTool = Tool(
        name = "virtual_screen_tap",
        description = "Tap a point on the background virtual screen. Coordinates are virtual display pixels, as returned by virtual_screen_screenshot. Does not touch the physical screen.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("x", buildJsonObject { put("type", "number") })
                    put("y", buildJsonObject { put("type", "number") })
                },
                required = listOf("x", "y"),
            )
        },
        needsApproval = { ask(it) },
        execute = { args ->
            stateError()?.let { return@Tool it }
            val m = VirtualDisplayManager.state.value.metrics ?: return@Tool result(false, "虚拟屏尺寸未知")
            val x = requireDouble(args, "x").toFloat().coerceIn(0f, m.width - 1f)
            val y = requireDouble(args, "y").toFloat().coerceIn(0f, m.height - 1f)
            val down = System.nanoTime() / 1_000_000
            pointerAt(x, y, "点击")
            val a = VirtualDisplayManager.injectTouch(x, y, MotionEvent.ACTION_DOWN, downTime = down)
            delay(70)
            VirtualDisplayManager.injectTouch(x, y, MotionEvent.ACTION_MOVE, downTime = down)
            val b = VirtualDisplayManager.injectTouch(x, y, MotionEvent.ACTION_UP, downTime = down)
            VirtualDisplayManager.pulseHighQuality()
            result(a && b, if (a && b) "已点击虚拟屏 ($x, $y)" else "虚拟屏点击注入失败")
        },
    )

    private val longPressTool = Tool(
        name = "virtual_screen_long_press",
        description = "Long-press a point on the background virtual screen (virtual display pixels).",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("x", buildJsonObject { put("type", "number") })
                    put("y", buildJsonObject { put("type", "number") })
                    put("duration_ms", buildJsonObject { put("type", "integer") })
                },
                required = listOf("x", "y"),
            )
        },
        needsApproval = { ask(it) },
        execute = { args ->
            stateError()?.let { return@Tool it }
            val m = VirtualDisplayManager.state.value.metrics ?: return@Tool result(false, "虚拟屏尺寸未知")
            val x = requireDouble(args, "x").toFloat().coerceIn(0f, m.width - 1f)
            val y = requireDouble(args, "y").toFloat().coerceIn(0f, m.height - 1f)
            val hold = (args.jsonObject["duration_ms"]?.jsonPrimitive?.intOrNull ?: 700).coerceIn(300, 3000)
            val down = System.nanoTime() / 1_000_000
            pointerAt(x, y, "长按")
            val a = VirtualDisplayManager.injectTouch(x, y, MotionEvent.ACTION_DOWN, downTime = down)
            delay(hold.toLong())
            val b = VirtualDisplayManager.injectTouch(x, y, MotionEvent.ACTION_UP, downTime = down)
            VirtualDisplayManager.pulseHighQuality()
            result(a && b, if (a && b) "已长按虚拟屏 ($x, $y) ${hold}ms" else "虚拟屏长按注入失败")
        },
    )

    private val swipeTool = Tool(
        name = "virtual_screen_swipe",
        description = "Swipe/drag on the background virtual screen from (x1,y1) to (x2,y2), in virtual display pixels. Use for scrolling lists, dragging handles, etc.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("x1", buildJsonObject { put("type", "number") })
                    put("y1", buildJsonObject { put("type", "number") })
                    put("x2", buildJsonObject { put("type", "number") })
                    put("y2", buildJsonObject { put("type", "number") })
                    put("duration_ms", buildJsonObject { put("type", "integer") })
                },
                required = listOf("x1", "y1", "x2", "y2"),
            )
        },
        needsApproval = { ask(it) },
        execute = { args ->
            stateError()?.let { return@Tool it }
            val m = VirtualDisplayManager.state.value.metrics ?: return@Tool result(false, "虚拟屏尺寸未知")
            val x1 = requireDouble(args, "x1").toFloat().coerceIn(0f, m.width - 1f)
            val y1 = requireDouble(args, "y1").toFloat().coerceIn(0f, m.height - 1f)
            val x2 = requireDouble(args, "x2").toFloat().coerceIn(0f, m.width - 1f)
            val y2 = requireDouble(args, "y2").toFloat().coerceIn(0f, m.height - 1f)
            val duration = (args.jsonObject["duration_ms"]?.jsonPrimitive?.intOrNull ?: 300).coerceIn(80, 2000)
            pointerAt(x1, y1, "拖动")
            val ok = withContext(Dispatchers.IO) { VirtualDisplayManager.swipe(x1, y1, x2, y2, duration.toLong()) }
            pointerAt(x2, y2, "拖动")
            VirtualDisplayManager.pulseHighQuality()
            result(ok, if (ok) "已在虚拟屏滑动 ($x1,$y1) → ($x2,$y2)" else "虚拟屏滑动注入失败")
        },
    )

    private val typeTool = Tool(
        name = "virtual_screen_type",
        description = "Type ASCII text into the focused field on the background virtual screen, via the system input command scoped to that display. For CJK text this may fail; prefer clipboard/paste on the physical screen in that case. Returns whether the command was accepted.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("text", buildJsonObject { put("type", "string") })
                },
                required = listOf("text"),
            )
        },
        needsApproval = { ask(it) },
        execute = { args ->
            stateError()?.let { return@Tool it }
            val text = args.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (text.isEmpty()) return@Tool result(false, "text is required")
            val id = VirtualDisplayManager.state.value.displayId
            val escaped = text.replace(" ", "%s").replace("'", "'\\''")
            val command = "input -d $id text '$escaped'"
            val exec = withContext(Dispatchers.IO) { ShizukuSupport.exec(command, 15_000) }
            VirtualDisplayManager.pulseHighQuality()
            result(exec.ok, if (exec.ok) "已向虚拟屏输入文本" else (exec.error ?: exec.stderr.ifBlank { "input failed" }), mapOf("exit" to exec.exitCode))
        },
    )

    private val keyTool = Tool(
        name = "virtual_screen_key",
        description = "Send an Android key event (for example KEYCODE_BACK, KEYCODE_HOME, KEYCODE_ENTER, KEYCODE_DEL) to the background virtual screen.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("key", buildJsonObject { put("type", "string"); put("description", "Key name such as KEYCODE_BACK or numeric keycode") })
                },
                required = listOf("key"),
            )
        },
        needsApproval = { ask(it) },
        execute = { args ->
            stateError()?.let { return@Tool it }
            val key = args.jsonObject["key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (key.isEmpty()) return@Tool result(false, "key is required")
            val id = VirtualDisplayManager.state.value.displayId
            val token = if (key.all { it.isDigit() }) key else key
            val exec = withContext(Dispatchers.IO) { ShizukuSupport.exec("input -d $id keyevent $token", 10_000) }
            VirtualDisplayManager.pulseHighQuality()
            result(exec.ok, if (exec.ok) "已发送按键 $key 到虚拟屏" else (exec.error ?: exec.stderr.ifBlank { "keyevent failed" }))
        },
    )

    private val closeTool = Tool(
        name = "virtual_screen_close",
        description = "Stop the background virtual screen and release its display. Use this when the virtual-screen task is done, or when you need to fall back to the physical screen. Always close a virtual screen you opened.",
        parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
        needsApproval = { false },
        execute = {
            VirtualDisplayManager.stop()
            result(true, "虚拟屏已停止并释放")
        },
    )

    private val waitTool = Tool(
        name = "virtual_screen_wait",
        description = "Wait for a background app to settle before taking the next screenshot. Only sleeps; it does not touch the screen.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("ms", buildJsonObject { put("type", "integer"); put("description", "milliseconds, 100-10000") })
                },
                required = listOf("ms"),
            )
        },
        concurrencySafe = true,
        execute = { args ->
            val ms = (args.jsonObject["ms"]?.jsonPrimitive?.intOrNull ?: 500).coerceIn(100, 10_000)
            delay(ms.toLong())
            result(true, "等待了 ${ms}ms")
        },
    )
}

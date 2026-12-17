package me.rerere.rikkahub.virtualscreen

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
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
 * 多屏语义（2026-12 重写）：
 * - `virtual_screen_open` 在容量允许时新建一块虚拟屏（默认最多 2 块，设置 1..4）；同包名已开则复用，
 *   `force_new=true` 才强制再开一块；
 * - `virtual_screen_list` / `virtual_screen_status` 列出全部 session，每个有整数 `screen_id`（= displayId）；
 * - `screenshot/tap/long_press/swipe/type/key/wait/close` 都有可选 `screen_id`；省略时作用于当前
 *   （最近活跃）屏。显式指定 screen_id 会把该屏切为当前屏，后续省略的调用继续作用于它；
 * - `virtual_screen_close` 默认只关当前屏；`screen_id` 指定一块；`all=true` 关闭全部。
 */
class VirtualScreenTools(
    private val context: Context,
    private val settingsStore: SettingsStore,
) {
    private val ask: (JsonElement) -> Boolean = {
        !settingsStore.settingsFlow.value.deviceAgentAutoApprove
    }

    private val readTools: List<Tool> get() = listOf(statusTool, listTool, screenshotTool, waitTool)
    private val actionTools: List<Tool> get() = listOf(openTool, tapTool, longPressTool, swipeTool, typeTool, keyTool, closeTool)

    fun getTools(): List<Tool> = readTools + actionTools

    private fun result(ok: Boolean, message: String, extra: Map<String, Any?> = emptyMap()): List<UIMessagePart> {
        val json = buildJsonObject {
            put("ok", ok)
            put("message", message)
            extra.forEach { (k, v) ->
                when (v) {
                    null -> {}
                    is JsonElement -> put(k, v)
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

    // ---------- screen_id resolution ----------

    private sealed interface Target {
        data class Ok(val session: VirtualScreenSession, val explicit: Boolean) : Target
        data class Error(val parts: List<UIMessagePart>) : Target
    }

    private fun parseScreenId(raw: JsonElement): Int? {
        val prim = raw as? JsonPrimitive ?: return null
        prim.intOrNull?.let { return it }
        prim.doubleOrNull?.let { return it.toInt() }
        val text = prim.contentOrNull?.trim().orEmpty()
        if (text.isEmpty()) return null
        return text.toIntOrNull() ?: text.toDoubleOrNull()?.toInt()
    }

    private fun noScreenMessage(state: VirtualDisplayState): List<UIMessagePart> = result(
        false,
        when {
            state.pendingOpens > 0 -> "虚拟屏正在启动，请稍候再试。"
            state.phase == VirtualDisplayPhase.ERROR -> {
                val error = state.error?.takeIf { it.isNotBlank() } ?: "虚拟屏启动失败"
                "$error。可重新调用 virtual_screen_open。"
            }
            else -> "虚拟屏尚未运行。先调用 virtual_screen_open 打开目标应用。"
        },
        mapOf(
            "phase" to state.phase.name,
            "error" to state.error,
            "pending_opens" to state.pendingOpens,
            "max_sessions" to state.maxSessions,
        ),
    )

    /** 解析可选 screen_id；未指定时取当前屏（state.displayId），并附带全部可用 id 便于模型纠正。 */
    private fun resolveTarget(args: JsonElement, activate: Boolean = true): Target {
        val managerState = VirtualDisplayManager.state.value
        val sessions = managerState.sessions
        val raw = args.jsonObject["screen_id"]
        val hasKey = raw != null && raw !is JsonNull
        if (!hasKey) {
            val current = sessions.firstOrNull { it.displayId == managerState.displayId }
                ?: sessions.maxByOrNull { it.createdAt }
            if (current == null) return Target.Error(noScreenMessage(managerState))
            if (activate) VirtualDisplayManager.selectSession(current.displayId)
            return Target.Ok(current, explicit = false)
        }
        val id = parseScreenId(raw)
        if (id == null) {
            val available = sessions.joinToString(", ") { "${it.displayId}(${it.appLabel ?: it.packageName ?: "?"})" }
            return Target.Error(
                result(
                    false,
                    "screen_id 必须是虚拟屏 id 数字（来自 virtual_screen_list / virtual_screen_open）。" +
                        if (available.isBlank()) "当前没有运行中的虚拟屏。" else "可用 screen_id：$available",
                    mapOf("available_screen_ids" to available),
                )
            )
        }
        val session = sessions.firstOrNull { it.displayId == id }
        if (session == null) {
            val available = sessions.joinToString(", ") { "${it.displayId}(${it.appLabel ?: it.packageName ?: "?"})" }
            return Target.Error(
                result(
                    false,
                    "找不到 screen_id=$id 的虚拟屏。" +
                        if (available.isBlank()) "当前没有运行中的虚拟屏，先用 virtual_screen_open 打开应用。" else "可用 screen_id：$available",
                    mapOf("screen_id" to id, "available_screen_ids" to available),
                )
            )
        }
        if (activate) VirtualDisplayManager.selectSession(session.displayId)
        return Target.Ok(session, explicit = true)
    }

    private fun pointerAt(session: VirtualScreenSession, x: Float, y: Float, label: String) {
        val m = session.metrics
        AgentPointer.showVirtual(x, y, m.width, m.height, label)
    }

    private fun screenJson(session: VirtualScreenSession, activeId: Int): JsonObject = buildJsonObject {
        put("screen_id", session.displayId)
        put("display_id", session.displayId)
        put("app", session.appLabel ?: session.packageName ?: "")
        put("package", session.packageName ?: "")
        put("width", session.metrics.width)
        put("height", session.metrics.height)
        put("dpi", session.metrics.dpi)
        put("active", session.displayId == activeId)
        put("age_ms", (SystemClock.uptimeMillis() - session.createdAt).coerceAtLeast(0L))
    }

    private fun screensJson(sessions: List<VirtualScreenSession>, activeId: Int): JsonArray = buildJsonArray {
        sessions.forEach { add(screenJson(it, activeId)) }
    }

    private fun screenIdProperty(): JsonObject = buildJsonObject {
        put("type", "integer")
        put("description", "Optional virtual screen id from virtual_screen_list/virtual_screen_open. Omit to use the current (most recently active) screen.")
    }

    // ---------- tools ----------

    private val statusTool = Tool(
        name = "virtual_screen_status",
        description = "Check all background virtual screens: how many are running, which apps are on them, each screen_id and pixel size, and which one is current. Call this or virtual_screen_list before using the other virtual_screen_* tools.",
        parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
        concurrencySafe = true,
        execute = {
            val state = VirtualDisplayManager.state.value
            val sessions = state.sessions
            val running = sessions.isNotEmpty()
            val message = when {
                running -> "有 ${sessions.size} 个虚拟屏正在后台运行" +
                    (state.appLabel?.let { "，当前：$it（screen_id=${state.displayId}）" } ?: "") +
                    "。不传 screen_id 时作用于当前屏；每块屏的坐标是它自己的像素空间。"
                state.pendingOpens > 0 -> "虚拟屏正在启动，请稍候。"
                state.phase == VirtualDisplayPhase.ERROR -> state.error ?: "虚拟屏启动失败"
                else -> "虚拟屏未运行。"
            }
            result(
                ok = running,
                message = message,
                extra = mapOf(
                    "phase" to state.phase.name,
                    "count" to sessions.size,
                    "pending_opens" to state.pendingOpens,
                    "active_screen_id" to state.displayId.takeIf { it > 0 },
                    "app" to state.appLabel,
                    "package" to state.packageName,
                    "width" to state.metrics?.width,
                    "height" to state.metrics?.height,
                    "dpi" to state.metrics?.dpi,
                    "max_sessions" to state.maxSessions,
                    "error" to state.error,
                    "screens" to screensJson(sessions, state.displayId),
                    "screenshot_tool" to "virtual_screen_screenshot",
                    "hint" to "Pass screen_id to virtual_screen_screenshot/tap/long_press/swipe/type/key/wait/close to target a screen; omit it to use the current screen.",
                ),
            )
        },
    )

    private val listTool = Tool(
        name = "virtual_screen_list",
        description = "List every running background virtual screen with its screen_id, app label, package, pixel size, dpi and whether it is current. Use this to pick a screen_id for screenshot/tap/long_press/swipe/type/key/wait/close.",
        parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
        concurrencySafe = true,
        execute = {
            val state = VirtualDisplayManager.state.value
            val sessions = state.sessions
            result(
                ok = true,
                message = if (sessions.isEmpty()) {
                    "当前没有运行中的虚拟屏。" + (state.error?.takeIf { it.isNotBlank() }?.let { "上次错误：$it" } ?: "")
                } else {
                    "共 ${sessions.size} 个虚拟屏" +
                        (state.appLabel?.let { "，当前：$it（screen_id=${state.displayId}）" } ?: "") +
                        "；上限 ${state.maxSessions} 个。"
                },
                extra = mapOf(
                    "count" to sessions.size,
                    "pending_opens" to state.pendingOpens,
                    "active_screen_id" to state.displayId.takeIf { it > 0 },
                    "max_sessions" to state.maxSessions,
                    "screens" to screensJson(sessions, state.displayId),
                    "error" to state.error,
                    "screenshot_tool" to "virtual_screen_screenshot",
                ),
            )
        },
    )

    private val openTool = Tool(
        name = "virtual_screen_open",
        description = "Open an installed Android app on a background virtual screen (not on the user's physical screen). Pass an app name or package name. This creates a NEW screen when capacity allows (several screens can run at once); if the same app is already on a virtual screen it focuses that screen and returns its existing screen_id — pass force_new=true to open another instance. Returns screen_id, width/height and the current screen count. The virtual display requires Shizuku/Sui; if it fails, explain that and use device_* only if the user agrees to possibly disturbing the physical screen.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("app", buildJsonObject {
                        put("type", "string")
                        put("description", "App name or package name, e.g. '设置' or 'com.android.settings'")
                    })
                    put("force_new", buildJsonObject {
                        put("type", "boolean")
                        put("description", "Open another screen for the same app even if one already exists (default false).")
                    })
                },
                required = listOf("app"),
            )
        },
        needsApproval = { ask(it) },
        execute = { args ->
            val target = args.jsonObject["app"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (target.isEmpty()) return@Tool result(false, "app is required")
            val forceNew = args.jsonObject["force_new"]?.jsonPrimitive?.booleanOrNull == true
            val app = withContext(Dispatchers.Default) {
                val apps = context.deviceListApps(limit = 500)
                apps.firstOrNull { it.packageName.equals(target, true) || it.label.equals(target, true) }
                    ?: apps.firstOrNull { it.packageName.contains(target, true) || it.label.contains(target, true) }
            } ?: return@Tool result(false, "app not found: $target")
            val existing = if (!forceNew) {
                VirtualDisplayManager.sessions().firstOrNull { it.packageName == app.packageName }
            } else null
            val outcome = VirtualDisplayManager.openScreen(app.packageName, app.label, forceNew = forceNew)
            val failure = outcome.exceptionOrNull()
            if (failure == null) {
                val session = outcome.getOrThrow()
                val state = VirtualDisplayManager.state.value
                val reused = existing != null && existing.displayId == session.displayId
                result(
                    true,
                    if (reused) {
                        "虚拟屏已在运行 ${app.label}（screen_id=${session.displayId}），已切换为当前屏。"
                    } else {
                        "已新建虚拟屏并打开 ${app.label}（screen_id=${session.displayId}，当前共 ${state.sessions.size} 个）。" +
                            "用 virtual_screen_screenshot 查看画面；坐标使用该屏像素（${session.metrics.width}×${session.metrics.height}）。"
                    },
                    mapOf(
                        "screen_id" to session.displayId,
                        "app" to app.label,
                        "package" to app.packageName,
                        "width" to session.metrics.width,
                        "height" to session.metrics.height,
                        "dpi" to session.metrics.dpi,
                        "count" to state.sessions.size,
                        "max_sessions" to state.maxSessions,
                        "reused" to reused,
                    ),
                )
            } else {
                result(
                    false,
                    failure.message ?: "无法打开虚拟屏",
                    mapOf(
                        "package" to app.packageName,
                        "app" to app.label,
                        "count" to VirtualDisplayManager.state.value.sessions.size,
                        "max_sessions" to VirtualDisplayManager.state.value.maxSessions,
                    ),
                )
            }
        },
    )

    private val screenshotTool = Tool(
        name = "virtual_screen_screenshot",
        description = "Capture a background virtual screen as an image for you to inspect. Returns screen_id, screen_width/screen_height (that screen's virtual pixel space) and image_width/image_height (image may be scaled). Pass screen_id to choose a screen; omit it for the current screen. Use coordinates in that screen's virtual pixels for virtual_screen_tap/swipe/long_press.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("screen_id", screenIdProperty())
                },
            )
        },
        concurrencySafe = false,
        execute = { args ->
            val target = resolveTarget(args)
            if (target is Target.Error) return@Tool target.parts
            val session = (target as Target.Ok).session
            val id = session.displayId
            VirtualDisplayManager.pulseHighQuality(durationMs = 1200L, screenId = id)
            delay(250)
            val frame = VirtualDisplayManager.latestFrame(id)
                ?: return@Tool result(false, "还没有收到虚拟屏画面；稍后重试。", mapOf("screen_id" to id, "app" to (session.appLabel ?: session.packageName)))
            val w = session.metrics.width
            val h = session.metrics.height
            val jpeg = VirtualDisplayManager.screenshotJpeg(screenId = id)
                ?: return@Tool result(false, "虚拟屏截图失败", mapOf("screen_id" to id, "app" to (session.appLabel ?: session.packageName)))
            val imageW = if (frame.width <= 1200) frame.width else 1200
            val imageH = if (frame.width <= 1200) frame.height else (frame.height * 1200 / frame.width).coerceAtLeast(1)
            val base64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
            listOf(
                UIMessagePart.Text(
                    buildJsonObject {
                        put("ok", true)
                        put("screen_id", id)
                        put("app", session.appLabel ?: session.packageName ?: "")
                        put("package", session.packageName ?: "")
                        put("screen_width", w)
                        put("screen_height", h)
                        put("image_width", imageW)
                        put("image_height", imageH)
                        put("hint", "Coordinates for virtual_screen_tap/swipe/long_press are in this screen's pixels (screen_width x screen_height). Pass the same screen_id to those tools.")
                    }.toString()
                ),
                UIMessagePart.Image("data:image/jpeg;base64,$base64"),
            )
        },
    )

    private val tapTool = Tool(
        name = "virtual_screen_tap",
        description = "Tap a point on a background virtual screen. Coordinates are virtual display pixels, as returned by virtual_screen_screenshot for that screen_id. Does not touch the physical screen.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("x", buildJsonObject { put("type", "number") })
                    put("y", buildJsonObject { put("type", "number") })
                    put("screen_id", screenIdProperty())
                },
                required = listOf("x", "y"),
            )
        },
        needsApproval = { ask(it) },
        execute = { args ->
            val target = resolveTarget(args)
            if (target is Target.Error) return@Tool target.parts
            val session = (target as Target.Ok).session
            val m = session.metrics
            val x = requireDouble(args, "x").toFloat().coerceIn(0f, m.width - 1f)
            val y = requireDouble(args, "y").toFloat().coerceIn(0f, m.height - 1f)
            val down = SystemClock.uptimeMillis()
            pointerAt(session, x, y, "点击")
            val a = VirtualDisplayManager.injectTouch(x, y, MotionEvent.ACTION_DOWN, downTime = down, screenId = session.displayId)
            delay(70)
            VirtualDisplayManager.injectTouch(x, y, MotionEvent.ACTION_MOVE, downTime = down, screenId = session.displayId)
            val b = VirtualDisplayManager.injectTouch(x, y, MotionEvent.ACTION_UP, downTime = down, screenId = session.displayId)
            VirtualDisplayManager.pulseHighQuality(durationMs = 1600L, screenId = session.displayId)
            result(
                a && b,
                if (a && b) "已点击虚拟屏 screen_id=${session.displayId} ($x, $y)" else "虚拟屏点击注入失败",
                mapOf("screen_id" to session.displayId, "app" to (session.appLabel ?: session.packageName)),
            )
        },
    )

    private val longPressTool = Tool(
        name = "virtual_screen_long_press",
        description = "Long-press a point on a background virtual screen (virtual display pixels). Optional screen_id selects the screen; omit for the current one.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("x", buildJsonObject { put("type", "number") })
                    put("y", buildJsonObject { put("type", "number") })
                    put("duration_ms", buildJsonObject { put("type", "integer") })
                    put("screen_id", screenIdProperty())
                },
                required = listOf("x", "y"),
            )
        },
        needsApproval = { ask(it) },
        execute = { args ->
            val target = resolveTarget(args)
            if (target is Target.Error) return@Tool target.parts
            val session = (target as Target.Ok).session
            val m = session.metrics
            val x = requireDouble(args, "x").toFloat().coerceIn(0f, m.width - 1f)
            val y = requireDouble(args, "y").toFloat().coerceIn(0f, m.height - 1f)
            val hold = (args.jsonObject["duration_ms"]?.jsonPrimitive?.intOrNull ?: 700).coerceIn(300, 3000)
            val down = SystemClock.uptimeMillis()
            pointerAt(session, x, y, "长按")
            val a = VirtualDisplayManager.injectTouch(x, y, MotionEvent.ACTION_DOWN, downTime = down, screenId = session.displayId)
            delay(hold.toLong())
            val b = VirtualDisplayManager.injectTouch(x, y, MotionEvent.ACTION_UP, downTime = down, screenId = session.displayId)
            VirtualDisplayManager.pulseHighQuality(durationMs = 1600L, screenId = session.displayId)
            result(
                a && b,
                if (a && b) "已长按虚拟屏 screen_id=${session.displayId} ($x, $y) ${hold}ms" else "虚拟屏长按注入失败",
                mapOf("screen_id" to session.displayId, "app" to (session.appLabel ?: session.packageName)),
            )
        },
    )

    private val swipeTool = Tool(
        name = "virtual_screen_swipe",
        description = "Swipe/drag on a background virtual screen from (x1,y1) to (x2,y2), in that screen's virtual display pixels. Use for scrolling lists, dragging handles, etc. Optional screen_id selects the screen; omit for the current one.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("x1", buildJsonObject { put("type", "number") })
                    put("y1", buildJsonObject { put("type", "number") })
                    put("x2", buildJsonObject { put("type", "number") })
                    put("y2", buildJsonObject { put("type", "number") })
                    put("duration_ms", buildJsonObject { put("type", "integer") })
                    put("screen_id", screenIdProperty())
                },
                required = listOf("x1", "y1", "x2", "y2"),
            )
        },
        needsApproval = { ask(it) },
        execute = { args ->
            val target = resolveTarget(args)
            if (target is Target.Error) return@Tool target.parts
            val session = (target as Target.Ok).session
            val m = session.metrics
            val x1 = requireDouble(args, "x1").toFloat().coerceIn(0f, m.width - 1f)
            val y1 = requireDouble(args, "y1").toFloat().coerceIn(0f, m.height - 1f)
            val x2 = requireDouble(args, "x2").toFloat().coerceIn(0f, m.width - 1f)
            val y2 = requireDouble(args, "y2").toFloat().coerceIn(0f, m.height - 1f)
            val duration = (args.jsonObject["duration_ms"]?.jsonPrimitive?.intOrNull ?: 300).coerceIn(80, 2000)
            pointerAt(session, x1, y1, "拖动")
            val ok = withContext(Dispatchers.IO) {
                VirtualDisplayManager.swipe(x1, y1, x2, y2, duration.toLong(), screenId = session.displayId)
            }
            pointerAt(session, x2, y2, "拖动")
            VirtualDisplayManager.pulseHighQuality(durationMs = 1600L, screenId = session.displayId)
            result(
                ok,
                if (ok) "已在虚拟屏 screen_id=${session.displayId} 滑动 ($x1,$y1) → ($x2,$y2)" else "虚拟屏滑动注入失败",
                mapOf("screen_id" to session.displayId, "app" to (session.appLabel ?: session.packageName)),
            )
        },
    )

    private val typeTool = Tool(
        name = "virtual_screen_type",
        description = "Type ASCII text into the focused field on a background virtual screen, via the system input command scoped to that display. For CJK text this may fail; prefer clipboard/paste on the physical screen in that case. Optional screen_id selects the screen; omit for the current one.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("text", buildJsonObject { put("type", "string") })
                    put("screen_id", screenIdProperty())
                },
                required = listOf("text"),
            )
        },
        needsApproval = { ask(it) },
        execute = { args ->
            val target = resolveTarget(args)
            if (target is Target.Error) return@Tool target.parts
            val session = (target as Target.Ok).session
            val text = args.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (text.isEmpty()) return@Tool result(false, "text is required")
            val id = session.displayId
            val escaped = text.replace(" ", "%s").replace("'", "'\\''")
            val command = "input -d $id text '$escaped'"
            val exec = withContext(Dispatchers.IO) { ShizukuSupport.exec(command, 15_000) }
            VirtualDisplayManager.pulseHighQuality(durationMs = 1600L, screenId = id)
            result(
                exec.ok,
                if (exec.ok) "已向虚拟屏 screen_id=$id 输入文本" else (exec.error ?: exec.stderr.ifBlank { "input failed" }),
                mapOf("screen_id" to id, "exit" to exec.exitCode),
            )
        },
    )

    private val keyTool = Tool(
        name = "virtual_screen_key",
        description = "Send an Android key event (for example KEYCODE_BACK, KEYCODE_HOME, KEYCODE_ENTER, KEYCODE_DEL) to a background virtual screen. Optional screen_id selects the screen; omit for the current one.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("key", buildJsonObject { put("type", "string"); put("description", "Key name such as KEYCODE_BACK or numeric keycode") })
                    put("screen_id", screenIdProperty())
                },
                required = listOf("key"),
            )
        },
        needsApproval = { ask(it) },
        execute = { args ->
            val target = resolveTarget(args)
            if (target is Target.Error) return@Tool target.parts
            val session = (target as Target.Ok).session
            val key = args.jsonObject["key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (key.isEmpty()) return@Tool result(false, "key is required")
            val id = session.displayId
            val token = if (key.all { it.isDigit() }) key else key
            val exec = withContext(Dispatchers.IO) { ShizukuSupport.exec("input -d $id keyevent $token", 10_000) }
            VirtualDisplayManager.pulseHighQuality(durationMs = 1600L, screenId = id)
            result(
                exec.ok,
                if (exec.ok) "已发送按键 $key 到虚拟屏 screen_id=$id" else (exec.error ?: exec.stderr.ifBlank { "keyevent failed" }),
                mapOf("screen_id" to id, "exit" to exec.exitCode),
            )
        },
    )

    private val closeTool = Tool(
        name = "virtual_screen_close",
        description = "Stop a background virtual screen and release its display. Default (no screen_id) only closes the CURRENT screen; pass screen_id to close a specific one, or all=true to stop every screen. Always close screens you opened when their task is done.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("screen_id", screenIdProperty())
                    put("all", buildJsonObject {
                        put("type", "boolean")
                        put("description", "Close every virtual screen and cancel pending opens (default false).")
                    })
                },
            )
        },
        needsApproval = { false },
        execute = { args ->
            val all = args.jsonObject["all"]?.jsonPrimitive?.booleanOrNull == true
            if (all) {
                VirtualDisplayManager.stopAll()
                return@Tool result(true, "已停止全部虚拟屏并释放资源。", mapOf("closed" to "all", "remaining" to 0, "remaining_screen_ids" to ""))
            }
            val state = VirtualDisplayManager.state.value
            if (state.sessions.isEmpty()) {
                return@Tool result(false, "当前没有运行中的虚拟屏。", mapOf("remaining" to 0, "pending_opens" to state.pendingOpens))
            }
            val raw = args.jsonObject["screen_id"]
            val hasKey = raw != null && raw !is JsonNull
            val id: Int
            if (hasKey) {
                val parsed = parseScreenId(raw)
                    ?: return@Tool result(false, "screen_id 必须是虚拟屏 id 数字；先用 virtual_screen_list 查看。")
                id = parsed
            } else {
                id = state.displayId
            }
            val target = state.sessions.firstOrNull { it.displayId == id }
                ?: return@Tool result(
                    false,
                    "找不到 screen_id=$id 的虚拟屏；可用：" + state.sessions.joinToString(", ") { "${it.displayId}(${it.appLabel ?: it.packageName ?: "?"})" },
                )
            val stopped = VirtualDisplayManager.stopSession(id)
            val remaining = VirtualDisplayManager.state.value.sessions
            val remainingIds = remaining.joinToString(",") { it.displayId.toString() }
            result(
                stopped,
                if (stopped) {
                    "已停止虚拟屏 ${target.appLabel ?: target.packageName ?: "#$id"}（screen_id=$id）。" +
                        if (remaining.isEmpty()) "已没有运行中的虚拟屏。" else "剩余 ${remaining.size} 个：${remaining.joinToString(", ") { "${it.displayId}(${it.appLabel ?: it.packageName ?: "?"})" }}。"
                } else {
                    "停止失败：找不到 screen_id=$id 的虚拟屏。"
                },
                mapOf(
                    "closed_screen_id" to id,
                    "remaining" to remaining.size,
                    "remaining_screen_ids" to remainingIds,
                ),
            )
        },
    )

    private val waitTool = Tool(
        name = "virtual_screen_wait",
        description = "Wait for a background app to settle before taking the next screenshot. Only sleeps; it does not touch the screen. Optional screen_id just validates/identifies the screen you are waiting on; omit it for the current one.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("ms", buildJsonObject { put("type", "integer"); put("description", "milliseconds, 100-10000") })
                    put("screen_id", screenIdProperty())
                },
                required = listOf("ms"),
            )
        },
        concurrencySafe = true,
        execute = { args ->
            val ms = (args.jsonObject["ms"]?.jsonPrimitive?.intOrNull ?: 500).coerceIn(100, 10_000)
            val raw = args.jsonObject["screen_id"]
            val hasKey = raw != null && raw !is JsonNull
            if (hasKey) {
                val target = resolveTarget(args, activate = false)
                if (target is Target.Error) return@Tool target.parts
                val session = (target as Target.Ok).session
                delay(ms.toLong())
                result(
                    true,
                    "等待了 ${ms}ms（screen_id=${session.displayId}）",
                    mapOf("screen_id" to session.displayId, "app" to (session.appLabel ?: session.packageName)),
                )
            } else {
                delay(ms.toLong())
                result(true, "等待了 ${ms}ms")
            }
        },
    )

    private fun requireDouble(args: JsonElement, name: String): Double =
        args.jsonObject[name]?.jsonPrimitive?.doubleOrNull ?: error("$name is required")
}

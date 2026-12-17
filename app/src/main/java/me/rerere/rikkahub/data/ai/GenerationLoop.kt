package me.rerere.rikkahub.data.ai

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.util.isRetryableProviderFailure
import me.rerere.ai.util.retryAfterMillisFromChain
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.handleTextGenerationResult
import me.rerere.ai.ui.limitContext
import me.rerere.ai.ui.estimateTokens
import me.rerere.ai.ui.trimContextPreservingSystem
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.prompts.buildMemoryPrompt
import me.rerere.rikkahub.data.ai.prompts.buildAgentPolicyPrompt
import me.rerere.rikkahub.data.ai.subagent.SubagentRegistry
import me.rerere.rikkahub.data.ai.subagent.SubagentRun
import me.rerere.rikkahub.data.ai.subagent.SubagentStatus
import me.rerere.rikkahub.data.ai.subagent.SubagentTools
import me.rerere.rikkahub.data.ai.transformers.InputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.MessageTransformer
import me.rerere.rikkahub.data.ai.transformers.OutputMessageTransformer
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.plugin.PluginManager
import me.rerere.rikkahub.data.ai.transformers.onGenerationFinish
import me.rerere.rikkahub.data.ai.transformers.transforms
import me.rerere.rikkahub.data.ai.transformers.visualTransforms
import me.rerere.rikkahub.data.ai.transformers.visualTransformsIncremental
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.HarnessSetting
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.memory.VectorMemoryIndex
import me.rerere.rikkahub.font.buildFontLanguagePrompt
import me.rerere.rikkahub.usage.UsageLedger
import me.rerere.rikkahub.virtualscreen.VirtualDisplayManager
import me.rerere.rikkahub.virtualscreen.VirtualDisplayPhase
import java.io.File
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.time.Clock
import kotlin.uuid.Uuid

private const val TAG = "GenerationHandler"
private const val MAX_TOOL_OUTPUT_CHARS = 32 * 1024

/**
 * 工具失败时只把异常类型、消息和前三帧写回模型。
 *
 * 之前把完整 stackTraceToString() 塞进工具结果，一次失败就能带进几千 token 的
 * 上下文（下一轮还会重复发送），既贵又容易触发上下文压缩。
 */
private const val MAX_TOOL_ERROR_CHARS = 1_200

private fun Throwable.toToolErrorText(): String {
    val frames = stackTrace.take(3).joinToString("\n") { "  at $it" }
    val head = "[$javaClass.name] $message"
    return (if (frames.isBlank()) head else "$head\n$frames").take(MAX_TOOL_ERROR_CHARS)
}
private const val TOOL_OUTPUT_PREVIEW_CHARS = 4 * 1024

// 搜索结果的体积由用户设置的结果数决定，且结果列表 UI 与引用跳转都依赖完整的 JSON 结构，不参与截断
private val TOOLS_WITHOUT_OUTPUT_TRUNCATION = setOf("search_web")
private const val MAX_PROVIDER_NETWORK_RETRIES = 3
private const val INITIAL_PROVIDER_RETRY_DELAY_MS = 1_000L
private const val MAX_PROVIDER_RETRY_DELAY_MS = 30_000L

private const val MAX_RETRY_AFTER_MS = 60_000L

/**
 * 解析本次生成的工具循环步数上限：
 * - Harness 里用户显式设置的数字优先（Auto 时 [HarnessSetting.maxStepsLimit] 为 null）；
 * - 否则使用调用方传入的兜底上限（例如记忆整理内部的 32）；
 * - 仍为 0/负数则返回 null = Auto，不设内建上限。
 */
internal fun resolveMaxSteps(harness: HarnessSetting, callerMaxSteps: Int): Int? =
    harness.maxStepsLimit ?: callerMaxSteps.takeIf { it > 0 }

/** 数字步数上限的停止判定；[maxSteps] 为 null 表示 Auto（永不因步数停止）。 */
internal fun stepLimitReached(stepIndex: Int, maxSteps: Int?): Boolean =
    maxSteps != null && stepIndex >= maxSteps

private class StreamChunkHandlingException(cause: Throwable) : RuntimeException(cause)

@Serializable
sealed interface GenerationChunk {
    data class Messages(
        val messages: List<UIMessage>
    ) : GenerationChunk
}

class GenerationLoop(
    private val context: Context,
    private val providerManager: ProviderManager,
    private val json: Json,
    private val pluginManager: PluginManager,
) {
    fun generateText(
        settings: Settings,
        model: Model,
        messages: List<UIMessage>,
        inputTransformers: List<InputMessageTransformer> = emptyList(),
        outputTransformers: List<OutputMessageTransformer> = emptyList(),
        assistant: Assistant,
        memories: List<MemoryFile>? = null,
        tools: List<Tool> = emptyList(),
        // 调用方默认不设步数上限；只有显式传入正数（如记忆整理的内部兜底）才会作为上限。
        // 用户 Harness 里显式设置的数字优先（Auto = 0/-1 时走这里的兜底 / 无上限）。
        maxSteps: Int = 0,
        processingStatus: MutableStateFlow<String?> = MutableStateFlow(null),
        conversationSystemPrompt: String? = null,
        conversationId: Uuid? = null,
        workspaceCwd: String? = null,
        // 是否把已启用插件的提示词拼进系统提示词；记忆整理这类内部生成应传 false
        includePlugins: Boolean = true,
        /** 子智能体深度：0 为主智能体；超过设置 maxDepth 时拒绝再派生。 */
        subagentDepth: Int = 0,
        /** 用量账本的 kind：chat / subagent 等；每次模型请求（含重试）都会记一笔。 */
        usageKind: String = "chat",
    ): Flow<GenerationChunk> = flow {
        val provider = model.findProvider(settings.providers) ?: error("Provider not found")
        val providerImpl = providerManager.getProviderByType(provider)

        val harness = settings.harness
        // 步数上限：用户显式数字 > 调用方兜底 > Auto（不设上限，保持 W3 的 DSH 式无内建上限）。
        // 旧版 customEnabled 总开关已废弃，以下所有项始终生效。
        val effectiveMaxSteps: Int? = resolveMaxSteps(harness, maxSteps)
        // null = Auto（不截断）；数字 = KB 上限（不再夹 4..256）。
        val toolOutputLimit: Int? = harness.toolOutputLimitChars
        // Auto 走内置默认 3 次；数字不夹 5。
        val maxRetries: Int = harness.effectiveNetworkRetries

        var messages: List<UIMessage> = messages
        // 上一次发射给 UI 的视觉结果：流式期间历史部分的视觉转换结果不变，只重算最后一条
        var visualMessages: List<UIMessage> = emptyList()

        // 插件提示词整轮生成只读一次；没有启用插件时 buildPromptSection 直接返回空串，不碰磁盘
        val pluginPrompt = if (includePlugins) {
            try {
                pluginManager.buildPromptSection(settings.enabledPluginIds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 插件读取失败不能影响正常生成
                Log.w(TAG, "Failed to build plugin prompt", e)
                ""
            }
        } else {
            ""
        }

        fun buildPromptExtras(): String = if (includePlugins) {
            buildString {
                appendLine()
                appendLine(buildAgentPolicyPrompt())
                append(buildFontLanguagePrompt(settings))
                if (settings.harness.vectorMemoryEnabled && !memories.isNullOrEmpty()) {
                    val query = messages.lastOrNull { it.role == MessageRole.USER }?.toText().orEmpty()
                    if (query.isNotBlank()) append(VectorMemoryIndex.buildPromptBlock(query, memories))
                }
                val vd = VirtualDisplayManager.state.value
                if (vd.phase == VirtualDisplayPhase.RUNNING) {
                    appendLine()
                    appendLine("## 后台虚拟屏正在运行（Air-Ko 虚拟屏）")
                    val sessions = vd.sessions
                    if (sessions.size > 1) {
                        appendLine("同时有 ${sessions.size} 个虚拟屏（最多 ${vd.maxSessions} 个）；当前屏 displayId=${vd.displayId}。")
                        appendLine("各屏：" + sessions.joinToString("；") { s ->
                            "screen_id=${s.displayId} ${s.appLabel ?: s.packageName} ${s.metrics.width}×${s.metrics.height}" +
                                (if (s.displayId == vd.displayId) "（当前）" else "")
                        } + "。")
                        appendLine("要操作指定屏，给 virtual_screen_* 工具传 screen_id（不传则作用于当前屏）；用 virtual_screen_list 查看全部会话，用 virtual_screen_open 新开一屏。")
                    } else {
                        appendLine("当前虚拟屏应用：${vd.appLabel ?: vd.packageName}；screen_id=${vd.displayId}；像素尺寸 ${vd.metrics?.width}×${vd.metrics?.height}。需要时可用 virtual_screen_open 再开第二块虚拟屏（上限 ${vd.maxSessions}）。")
                    }
                    appendLine("用户的手机主屏在别处，可能正在做别的事。要操作虚拟屏里的应用，请优先使用 virtual_screen_* 工具（open/screenshot/tap/swipe/long_press/type/key/wait/close）：它们只作用于后台虚拟屏，不会打断主屏。")
                    appendLine("用 virtual_screen_screenshot 看画面；坐标是目标屏的虚拟屏像素（screen_width/screen_height）。screen_id 可省略（=当前屏）。完成任务后调用 virtual_screen_close 释放当前屏（all=true 全部释放）；不能用 device_* 操作虚拟屏。")
                }
            }
        } else {
            ""
        }

        // 子智能体工具的执行体必须在当前 settings/model/assistant 上下文中重建，才能递归
        // 继承同一工具集、workspace 与模型；工具定义本身仍来自 ChatToolFactory。
        val runtimeTools = bindSubagentTools(
            tools = tools,
            settings = settings,
            model = model,
            assistant = assistant,
            memories = memories,
            conversationId = conversationId,
            workspaceCwd = workspaceCwd,
            depth = subagentDepth,
        )

        var stepIndex = 0
        while (true) {
            // 数字步数上限（Auto 时 effectiveMaxSteps == null，永不触发）：每轮 = 一次模型生成 + 工具批执行。
            if (stepLimitReached(stepIndex, effectiveMaxSteps)) {
                Log.i(TAG, "generateText: reached maxSteps limit ($effectiveMaxSteps), stopping tool loop")
                break
            }
            Log.i(TAG, "streamText: start step #$stepIndex (${model.id})")

            // 最后一个 assistant 消息里若还有未执行工具（等审批 / 已审批待恢复），跳过模型生成，
            // 直接进入工具批决策；否则请求模型产出本轮内容与工具调用。
            val pendingBatchTools = messages.lastOrNull()?.getTools()?.filter { !it.isExecuted } ?: emptyList()
            val generatedThisStep = pendingBatchTools.isEmpty()

            if (generatedThisStep) {
                generateInternal(
                    assistant = assistant,
                    settings = settings,
                    messages = messages,
                    onUpdateMessages = {
                        messages = it.transforms(
                            transformers = outputTransformers,
                            context = context,
                            model = model,
                            assistant = assistant,
                            settings = settings
                        )
                        // 历史消息的视觉转换结果在流式期间不变，只重算最后一条，避免每个 chunk 全量 map
                        val visible = messages.visualTransformsIncremental(
                            previous = visualMessages,
                            transformers = outputTransformers,
                            context = context,
                            model = model,
                            assistant = assistant,
                            settings = settings,
                        )
                        visualMessages = visible
                        emit(GenerationChunk.Messages(visible))
                    },
                    transformers = inputTransformers,
                    model = model,
                    providerImpl = providerImpl,
                    provider = provider,
                    tools = runtimeTools,
                    memories = memories ?: emptyList(),
                    pluginPrompt = pluginPrompt,
                    extraSystemPrompt = buildPromptExtras(),
                    stream = assistant.streamOutput,
                    processingStatus = processingStatus,
                    conversationSystemPrompt = conversationSystemPrompt,
                    conversationId = conversationId,
                    workspaceCwd = workspaceCwd,
                    stepIndex = stepIndex,
                    usageKind = usageKind,
                )
                messages = messages.visualTransforms(
                    transformers = outputTransformers,
                    context = context,
                    model = model,
                    assistant = assistant,
                    settings = settings
                )
                messages = messages.onGenerationFinish(
                    transformers = outputTransformers,
                    context = context,
                    model = model,
                    assistant = assistant,
                    settings = settings
                )
                messages = messages.slice(0 until messages.lastIndex) + messages.last().copy(
                    finishedAt = Clock.System.now()
                        .toLocalDateTime(TimeZone.currentSystemDefault())
                )
                emit(GenerationChunk.Messages(messages))
            } else {
                Log.i(TAG, "generateText: resuming with ${pendingBatchTools.size} unexecuted tools")
            }

            // 整批决策：本轮最后一个 assistant 消息中的未执行工具是一个最小执行单元。
            // 有任意 Pending（含 Auto 且 needsApproval 新转的）→ 整批不执行，等用户；
            // 无 Pending → 按 parts 原顺序执行全部未执行工具（含 Auto / Approved / Denied / Answered）。
            val batchTools = messages.last().getTools().filter { !it.isExecuted }
            // 子智能体没有用户可弹审批：把「需要审批」的调用直接标为 Denied，而不是让他 Pending
            // 后整批卡住。这样它可以使用只读/无需审批的工具，并把需要用户批准的动作报告回来。
            val approvalTools = if (subagentDepth > 0) {
                val deniedTools = batchTools.map { tool ->
                    val needs = runtimeTools.find { it.name == tool.toolName }?.needsApproval(tool.inputAsJson()) == true
                    if (needs && tool.approvalState is ToolApprovalState.Auto) {
                        tool.copy(
                            approvalState = ToolApprovalState.Denied(
                                "子智能体不能执行需要用户审批的操作（${tool.toolName}）；请把这件事报告给主智能体，由主智能体请求用户批准。"
                            )
                        )
                    } else tool
                }
                if (deniedTools != batchTools) {
                    messages = messages.withToolBatchStates(deniedTools)
                }
                deniedTools
            } else {
                batchTools
            }
            val decision = decideToolBatch(approvalTools) { tool ->
                runtimeTools.find { it.name == tool.toolName }?.needsApproval(tool.inputAsJson()) == true
            }
            val toolsToProcess: List<UIMessagePart.Tool> = when (decision) {
                is ToolBatchDecision.WaitForApproval -> {
                    // 把 Auto → Pending 的状态写回消息后等待用户；批内 Auto 工具也不提前执行
                    if (decision.updatedTools != batchTools) {
                        messages = messages.withToolBatchStates(decision.updatedTools)
                        emit(
                            GenerationChunk.Messages(
                                if (generatedThisStep) {
                                    messages
                                } else {
                                    messages.transforms(
                                        transformers = outputTransformers,
                                        context = context,
                                        model = model,
                                        assistant = assistant,
                                        settings = settings,
                                    )
                                }
                            )
                        )
                    }
                    Log.i(TAG, "generateText: waiting for tool approval")
                    break
                }

                is ToolBatchDecision.Execute -> decision.tools

                ToolBatchDecision.ContinueGeneration -> {
                    // 没有未执行工具：本轮生成结束（或恢复后已无待处理工具）
                    break
                }
            }

            // 执行阶段：Denied 生成统一 error 结果、Answered 使用答案、Auto/Approved 真正执行。
            val executionPlan = planToolBatchExecution(toolsToProcess, json)
            if (executionPlan.pendingTools.isNotEmpty()) {
                // 防御：决策层已保证不会放行 Pending；真出现说明状态有竞态，停下等用户而不是跳过
                Log.w(TAG, "generateText: ${executionPlan.pendingTools.size} pending tools slipped into execution batch")
                break
            }
            val executedTools = executionPlan.immediateResults.toMutableList()
            val executableTools = executionPlan.executableTools

            val hasShellAccess = runtimeTools.any { it.name == "workspace_shell" }
            suspend fun executeToolPart(part: UIMessagePart.Tool): UIMessagePart.Tool = try {
                val toolDef = runtimeTools.find { def -> def.name == part.toolName }
                    ?: error("Tool " + part.toolName + " not found")
                val args = runCatching {
                    json.parseToJsonElement(part.input.ifBlank { "{}" })
                }.getOrElse {
                    error("Invalid tool arguments JSON for " + part.toolName + ": " + it.message)
                }
                Log.i(TAG, "generateText: executing tool " + toolDef.name + " with args: " + args)
                val result = toolDef.execute(args)
                part.copy(output = maybeTruncateToolOutput(part, result, hasShellAccess, toolOutputLimit))
            } catch (it: CancellationException) {
                throw it
            } catch (it: Throwable) {
                it.printStackTrace()
                part.copy(
                    output = listOf(
                        UIMessagePart.Text(
                            json.encodeToString(
                                buildJsonObject {
                                    put("error", JsonPrimitive(it.toToolErrorText()))
                                }
                            )
                        )
                    )
                )
            }

            if (executableTools.isNotEmpty()) {
                // 只读工具（搜索/读文件/查会话等）互相独立：同一轮多个时并行执行，减少串行等待。
                // 写文件/执行命令/设备操作仍严格按模型给出的顺序串行，避免副作用竞争。
                val canRunParallel = executableTools.size > 1 && executableTools.all { part ->
                    runtimeTools.find { def -> def.name == part.toolName }?.concurrencySafe == true
                }
                if (canRunParallel) {
                    val results = coroutineScope {
                        executableTools.map { part ->
                            async(Dispatchers.IO) { executeToolPart(part) }
                        }.awaitAll()
                    }
                    executedTools += results
                } else {
                    executableTools.forEach { part -> executedTools += executeToolPart(part) }
                }
            }

            if (executedTools.isEmpty()) {
                // No results to add (all tools were pending)
                break
            }

            // 把整批结果按原位置写回最后一条消息（不创建 TOOL 消息；已执行工具不会重跑）
            messages = messages.withToolBatchResults(executedTools)
            emit(
                GenerationChunk.Messages(
                    messages.transforms(
                        transformers = outputTransformers,
                        context = context,
                        model = model,
                        assistant = assistant,
                        settings = settings
                    )
                )
            )
            stepIndex++
        }

    }.flowOn(Dispatchers.IO)

    private suspend fun generateInternal(
        assistant: Assistant,
        settings: Settings,
        messages: List<UIMessage>,
        onUpdateMessages: suspend (List<UIMessage>) -> Unit,
        transformers: List<MessageTransformer>,
        model: Model,
        providerImpl: Provider<ProviderSetting>,
        provider: ProviderSetting,
        tools: List<Tool>,
        memories: List<MemoryFile>,
        pluginPrompt: String,
        extraSystemPrompt: String = "",
        stream: Boolean,
        processingStatus: MutableStateFlow<String?> = MutableStateFlow(null),
        conversationSystemPrompt: String? = null,
        conversationId: Uuid? = null,
        workspaceCwd: String? = null,
        stepIndex: Int = 0,
        usageKind: String = "chat",
    ) {
        val transformedMessages = buildList {
            val system = buildString {
                val effectiveSystemPrompt =
                    if (assistant.allowConversationSystemPrompt && !conversationSystemPrompt.isNullOrBlank()) {
                        conversationSystemPrompt
                    } else {
                        assistant.systemPrompt
                    }
                if (effectiveSystemPrompt.isNotBlank()) {
                    append(effectiveSystemPrompt)
                }

                // 记忆
                if (assistant.enableMemory) {
                    appendLine()
                    append(buildMemoryPrompt(memories))
                }
                // 工具prompt
                tools.forEach { tool ->
                    appendLine()
                    append(tool.systemPrompt(model, messages))
                }
                // 插件提示词：空 prompt / 坏文件已在 buildPromptSection 里跳过
                if (pluginPrompt.isNotBlank()) {
                    append(pluginPrompt)
                }
                if (extraSystemPrompt.isNotBlank()) {
                    appendLine()
                    append(extraSystemPrompt)
                }
            }
            if (system.isNotBlank()) {
                add(UIMessage.system(prompt = system).copy(isSynthetic = true))
            }
            addAll(messages.limitContext(assistant.contextMessageLimit))
        }.transforms(
            transformers = transformers,
            context = context,
            model = model,
            assistant = assistant,
            settings = settings,
            processingStatus = processingStatus,
            workspaceCwd = workspaceCwd,
        )
        // token 预算：Auto 用模型 contextLength 自动推导（给输出和系统提示留 20%+1024 余量）；
        // 显式数字直接使用（仅保证最低 256），不再夹取到 model.contextLength。预算裁剪与条数裁剪叠加。
        val harness = settings.harness
        val autoBudget = model.contextLength * 4 / 5 - (assistant.maxTokens ?: 0) - 1024
        val tokenBudget = harness.contextBudgetOverride ?: autoBudget.coerceAtLeast(1024)
        // system（人设/记忆/工具提示/插件/注入）与 checkpoint 永不参与裁剪：
        // 先扣除 system 的估算 token，剩余预算只裁普通历史，避免一触发预算就把 system 整条丢掉。
        val systemTokens = transformedMessages
            .filter { it.role == MessageRole.SYSTEM }
            .sumOf { it.estimateTokens() }
        val internalMessages = transformedMessages.trimContextPreservingSystem(tokenBudget)
        if (systemTokens > tokenBudget) {
            Log.w(
                TAG,
                "generateInternal: system tokens ($systemTokens) exceed token budget ($tokenBudget); " +
                    "keeping all system messages and minimal history",
            )
        }
        if (transformedMessages.any { it.role == MessageRole.SYSTEM } &&
            internalMessages.none { it.role == MessageRole.SYSTEM }
        ) {
            // 理论上不可达：trimContextPreservingSystem 保证 system 永不丢失。留作显式告警。
            Log.e(TAG, "generateInternal: system messages lost during context trimming")
        }

        var messages: List<UIMessage> = messages
        val retryLimit = settings.harness.effectiveNetworkRetries
        val params = TextGenerationParams(
            model = model,
            temperature = assistant.temperature,
            topP = assistant.topP,
            maxTokens = assistant.maxTokens,
            tools = tools,
            reasoningLevel = assistant.reasoningLevel,
            customHeaders = buildList {
                addAll(assistant.customHeaders)
                addAll(model.customHeaders)
            },
            customBody = buildList {
                addAll(assistant.customBodies)
                addAll(model.customBodies)
            },
            sessionId = (conversationId ?: Uuid.random()).toString(),
        )
        try {
            if (stream) {
                // 每次重试都从本次模型调用开始前的消息快照重新合并，避免将重试响应
                // 追加到已经展示的半截回复后面。预先创建助手消息可让所有尝试复用同一 ID，
                // ChatService 因而会覆盖当前分支，而不是创建新的候选消息。
                val responseBaseMessages =
                    if (messages.lastOrNull()?.role == MessageRole.ASSISTANT) {
                        messages
                    } else {
                        messages + UIMessage(
                            role = MessageRole.ASSISTANT,
                            parts = emptyList(),
                            modelId = model.id,
                        )
                    }
                var retryCount = 0

                while (true) {
                    val streamChunkHandler = StreamChunkHandler(model)
                    var attemptMessages = responseBaseMessages
                    // 已经开始产出 token 就不能重放：再请求一次会让用户看到内容回退，也会重复计费
                    var receivedChunk = false
                    try {
                        providerImpl.streamText(
                            providerSetting = provider,
                            messages = internalMessages,
                            params = params
                        ).collect { chunk ->
                            try {
                                receivedChunk = true
                                if (retryCount > 0) {
                                    processingStatus.value = null
                                }
                                attemptMessages = streamChunkHandler.handle(attemptMessages, chunk)
                                onUpdateMessages(attemptMessages)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Throwable) {
                                // 下游消息转换或 UI 更新失败不属于网络故障，不能重放模型请求。
                                throw StreamChunkHandlingException(error)
                            }
                        }
                        messages = attemptMessages
                        runCatching {
                            UsageLedger.record(
                                kind = usageKind,
                                usage = attemptMessages.lastOrNull()?.usage,
                                model = model,
                                providerName = provider.name,
                                conversationId = conversationId?.toString(),
                                messageId = attemptMessages.lastOrNull()?.id?.toString(),
                                step = stepIndex,
                                attempt = retryCount,
                                note = if (retryCount > 0) "retry" else null,
                            )
                        }.onFailure { Log.w(TAG, "usage ledger record failed", it) }
                        break
                    } catch (error: Throwable) {
                        if (error is StreamChunkHandlingException) {
                            throw error.cause ?: error
                        }
                        retryCount = awaitNetworkRetryOrThrow(
                            error = error,
                            retryCount = retryCount,
                            processingStatus = processingStatus,
                            enabled = settings.networkSetting.enableAutoRetry,
                            maxRetries = retryLimit,
                            allowRetry = { !receivedChunk },
                        )
                    }
                }
            } else {
                val result = executeProviderRequestWithRetry(
                    processingStatus = processingStatus,
                    enabled = settings.networkSetting.enableAutoRetry,
                    maxRetries = retryLimit,
                ) {
                    providerImpl.generateText(
                        providerSetting = provider,
                        messages = internalMessages,
                        params = params,
                    )
                }
                messages = messages.handleTextGenerationResult(result = result, model = model)
                runCatching {
                    UsageLedger.record(
                        kind = usageKind,
                        usage = result.usage,
                        model = model,
                        providerName = provider.name,
                        conversationId = conversationId?.toString(),
                        messageId = result.message.id.toString(),
                        step = stepIndex,
                        attempt = 0,
                    )
                }.onFailure { Log.w(TAG, "usage ledger record failed", it) }
                onUpdateMessages(messages)
            }
        } finally {
            processingStatus.value = null
        }
    }

    private suspend fun <T> executeProviderRequestWithRetry(
        processingStatus: MutableStateFlow<String?>,
        enabled: Boolean,
        maxRetries: Int = MAX_PROVIDER_NETWORK_RETRIES,
        block: suspend () -> T,
    ): T {
        var retryCount = 0
        while (true) {
            try {
                return block()
            } catch (error: Throwable) {
                retryCount = awaitNetworkRetryOrThrow(
                    error = error,
                    retryCount = retryCount,
                    processingStatus = processingStatus,
                    enabled = enabled,
                    maxRetries = maxRetries,
                )
            }
        }
    }

    private suspend fun awaitNetworkRetryOrThrow(
        error: Throwable,
        retryCount: Int,
        processingStatus: MutableStateFlow<String?>,
        enabled: Boolean,
        maxRetries: Int = MAX_PROVIDER_NETWORK_RETRIES,
        allowRetry: () -> Boolean = { true },
    ): Int {
        // 用户主动停止生成时，底层连接也可能以 IOException("canceled") 收尾；
        // 先检查协程状态，确保取消不会被当作网络波动重新拉起。
        currentCoroutineContext().ensureActive()
        // 可重试：IOException，或异常自身/cause 链中的 HttpStatusException 属于可重试状态码集合
        // （429/5xx 等）。流式 onFailure 已通过 resolveStreamingFailure 保留下状态码与 Retry-After。
        if (!enabled || !error.isRetryableProviderFailure() || retryCount >= maxRetries || !allowRetry()) {
            throw error
        }

        val nextRetryCount = retryCount + 1
        // 指数退避 + 抖动，避免多个并发会话在同一秒一起重试
        val baseDelay = (INITIAL_PROVIDER_RETRY_DELAY_MS shl retryCount)
            .coerceAtMost(MAX_PROVIDER_RETRY_DELAY_MS)
        // 供应商要求等待（429/503 的 Retry-After）时不要抢跑；上限 60s，避免卡死
        val retryAfter = error.retryAfterMillisFromChain()
            ?.coerceIn(0L, MAX_RETRY_AFTER_MS)
            ?: 0L
        val retryDelay = maxOf(baseDelay, retryAfter) + kotlin.random.Random.nextLong(0L, 250L)
        processingStatus.value = context.getString(
            R.string.chat_generation_network_retrying,
            getNetworkErrorMessage(error),
            nextRetryCount,
            maxRetries,
        )
        Log.w(
            TAG,
            "Provider connection failed, retrying in ${retryDelay}ms " +
                    "($nextRetryCount/$maxRetries)",
            error,
        )
        delay(retryDelay)
        return nextRetryCount
    }

    private fun getNetworkErrorMessage(error: Throwable): String {
        val messageRes = when (error) {
            is UnknownHostException -> R.string.chat_generation_network_unknown_host
            is SocketTimeoutException -> R.string.chat_generation_network_timeout
            is ConnectException, is NoRouteToHostException -> R.string.chat_generation_network_unreachable
            else -> R.string.chat_generation_network_disconnected
        }
        return context.getString(messageRes)
    }

    private fun maybeTruncateToolOutput(
        tool: UIMessagePart.Tool,
        output: List<UIMessagePart>,
        hasShellAccess: Boolean,
        limitChars: Int? = MAX_TOOL_OUTPUT_CHARS,
    ): List<UIMessagePart> {
        // Auto（null）= 不截断，直接把完整结果交还给模型。
        if (limitChars == null) return output
        if (tool.toolName in TOOLS_WITHOUT_OUTPUT_TRUNCATION) return output

        val toolCallId = tool.toolCallId
        val textParts = output.filterIsInstance<UIMessagePart.Text>()
        val nonTextParts = output.filter { it !is UIMessagePart.Text }
        val totalChars = textParts.sumOf { it.text.length }

        if (totalChars <= limitChars) return output

        Log.i(TAG, "maybeTruncateToolOutput: truncating tool $toolCallId output ($totalChars chars)")

        val fullText = textParts.joinToString("\n") { it.text }
        // 头 + 尾：只留头部会把命令末尾的报错/退出信息切掉，模型容易误判成功
        val headChars = TOOL_OUTPUT_PREVIEW_CHARS * 3 / 4
        val tailChars = TOOL_OUTPUT_PREVIEW_CHARS - headChars
        val preview = buildString {
            append(fullText.take(headChars))
            append("\n… (truncated) …\n")
            append(fullText.takeLast(tailChars))
        }

        val savedFileName = if (hasShellAccess) {
            val fileName = toolCallId + ".txt"
            val outputDir = File(context.filesDir, FileFolders.TOOL_OUTPUTS).apply { mkdirs() }
            File(outputDir, fileName).writeText(fullText)
            fileName
        } else {
            null
        }

        return listOf(
            UIMessagePart.Text(
                buildString {
                    appendLine("[Tool output truncated: " + totalChars + " characters total]")
                    if (savedFileName != null) {
                        appendLine("Full output saved to: /tool_outputs/" + savedFileName)
                        appendLine("Use shell to read: cat /tool_outputs/" + savedFileName)
                        appendLine("Use shell to search: grep in /tool_outputs/" + savedFileName)
                    } else {
                        appendLine("Truncated because this conversation has no shell tool to read the full output.")
                    }
                    appendLine()
                    append(preview)
                }
            )
        ) + nonTextParts
    }

    /**
     * Rebind the four subagent control tools with the current generation context.
     *
     * The child is a real recursive GenerationLoop call (same model/assistant/tools/workspace,
     * fresh message list). It never sees the parent transcript unless the parent passes context
     * in `task`. Depth is enforced here with `subagentDepth`; concurrent runs are capped via
     * SubagentRegistry and settings.harness.subagentMaxActive. A child cannot obtain user
     * approval (needsApproval tools become Denied results), so delegation cannot bypass the
     * device/workspace approval model.
     */
    private suspend fun bindSubagentTools(
        tools: List<Tool>,
        settings: Settings,
        model: Model,
        assistant: Assistant,
        memories: List<MemoryFile>?,
        conversationId: Uuid?,
        workspaceCwd: String?,
        depth: Int,
    ): List<Tool> {
        if (tools.none { it.name in SubagentTools.NAMES }) return tools
        // Auto 解析为 DSH 默认 1 层 / 8 个；0 = 禁止；数字不再硬卡 8 / 32。
        val maxDepth = settings.harness.effectiveSubagentMaxDepth
        val maxActive = settings.harness.effectiveSubagentMaxActive

        suspend fun runChild(task: String, title: String): String =
            runSubagentGeneration(
                settings = settings,
                model = model,
                assistant = assistant,
                memories = memories,
                conversationId = conversationId,
                workspaceCwd = workspaceCwd,
                depth = depth,
                tools = tools,
                task = task,
                title = title,
            )

        return tools.map { tool ->
            when (tool.name) {
                SubagentTools.SPAWN -> tool.copy(
                    // 保留传入工具的 needsApproval：ChatToolFactory / GlobalApprovalPolicy 的
                    // “全部审查/全部放行”覆盖必须对 subagent_spawn 同样生效；这里不能再无条件抹成 false。
                    // 子智能体自身不能审批——子级调用若需审批会在下方 approvalTools 里被标为 Denied。
                    execute = spawn@{ args ->
                        val params = args.jsonObject
                        val task = params["task"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (task.isEmpty()) {
                            return@spawn listOf(UIMessagePart.Text("""{"ok":false,"error":"task is required"}"""))
                        }
                        if (depth >= maxDepth) {
                            return@spawn listOf(
                                UIMessagePart.Text(
                                    """{"ok":false,"error":"subagent depth limit reached (current=$depth, max=$maxDepth); handle the task yourself or ask the user to raise Settings -> Harness -> subagent max depth"}"""
                                )
                            )
                        }
                        val active = SubagentRegistry.snapshot().count { it.status == SubagentStatus.RUNNING }
                        if (maxActive <= 0 || active >= maxActive) {
                            return@spawn listOf(
                                UIMessagePart.Text(
                                    """{"ok":false,"error":"subagent concurrency limit reached (active=$active, max=$maxActive)"}"""
                                )
                            )
                        }
                        val title = params["title"]?.jsonPrimitive?.contentOrNull?.trim()?.take(60)?.ifBlank { null }
                            ?: task.take(28).replace('\n', ' ')
                        val background = params["background"]?.jsonPrimitive?.booleanOrNull ?: false
                        val id = Uuid.random().toString()
                        SubagentRegistry.register(id, task, title, background, depth + 1, conversationId?.toString())
                        if (background) {
                            SubagentRegistry.launchBackground(id) { runChild(task, title) }
                            return@spawn listOf(
                                UIMessagePart.Text(
                                    json.encodeToString(
                                        buildJsonObject {
                                            put("ok", JsonPrimitive(true))
                                            put("status", JsonPrimitive("running"))
                                            put("id", JsonPrimitive(id))
                                            put("title", JsonPrimitive(title))
                                            put("hint", JsonPrimitive("Subagent is running in background. Continue other work, then call subagent_result with this id before ending the turn."))
                                        }
                                    )
                                )
                            )
                        }
                        try {
                            val result = runChild(task, title)
                            SubagentRegistry.complete(id, result)
                            listOf(
                                UIMessagePart.Text(
                                    json.encodeToString(
                                        buildJsonObject {
                                            put("ok", JsonPrimitive(true))
                                            put("status", JsonPrimitive("done"))
                                            put("id", JsonPrimitive(id))
                                            put("title", JsonPrimitive(title))
                                            put("result", JsonPrimitive(result))
                                        }
                                    )
                                )
                            )
                        } catch (e: CancellationException) {
                            SubagentRegistry.markCancelled(id)
                            throw e
                        } catch (e: Throwable) {
                            SubagentRegistry.fail(id, e)
                            listOf(
                                UIMessagePart.Text(
                                    json.encodeToString(
                                        buildJsonObject {
                                            put("ok", JsonPrimitive(false))
                                            put("id", JsonPrimitive(id))
                                            put("error", JsonPrimitive(e.message ?: e.javaClass.simpleName))
                                        }
                                    )
                                )
                            )
                        }
                    },
                )

                SubagentTools.RESULT -> tool.copy(
                    execute = result@{ args ->
                        val params = args.jsonObject
                        val id = params["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (id.isEmpty()) return@result listOf(UIMessagePart.Text("""{"ok":false,"error":"id is required"}"""))
                        val run = SubagentRegistry.get(id)
                            ?: return@result listOf(UIMessagePart.Text("""{"ok":false,"error":"unknown subagent id: $id"}"""))
                        val wait = params["wait"]?.jsonPrimitive?.booleanOrNull ?: true
                        if (!wait) {
                            return@result listOf(UIMessagePart.Text(subagentStatusJson(run)))
                        }
                        val timeout = params["timeout_ms"]?.jsonPrimitive?.intOrNull?.coerceIn(1_000, 3_600_000)?.toLong()
                        try {
                            val result = if (timeout != null) withTimeoutOrNull(timeout) { SubagentRegistry.await(id) } else SubagentRegistry.await(id)
                            if (result == null) {
                                val latest = SubagentRegistry.get(id)
                                return@result listOf(UIMessagePart.Text(subagentStatusJson(latest ?: run, extraError = "wait timed out after ${timeout}ms")))
                            }
                            listOf(
                                UIMessagePart.Text(
                                    json.encodeToString(
                                        buildJsonObject {
                                            put("ok", JsonPrimitive(true))
                                            put("id", JsonPrimitive(id))
                                            put("status", JsonPrimitive("done"))
                                            put("result", JsonPrimitive(result))
                                        }
                                    )
                                )
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            val latest = SubagentRegistry.get(id)
                            listOf(UIMessagePart.Text(subagentStatusJson(latest ?: run, extraError = e.message)))
                        }
                    },
                )

                SubagentTools.CANCEL -> tool.copy(
                    execute = cancel@{ args ->
                        val id = args.jsonObject["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (id.isEmpty()) return@cancel listOf(UIMessagePart.Text("""{"ok":false,"error":"id is required"}"""))
                        val cancelled = SubagentRegistry.cancel(id)
                        val run = SubagentRegistry.get(id)
                        listOf(
                            UIMessagePart.Text(
                                json.encodeToString(
                                    buildJsonObject {
                                        put("ok", JsonPrimitive(cancelled))
                                        put("id", JsonPrimitive(id))
                                        put("status", JsonPrimitive(run?.status?.name?.lowercase() ?: "unknown"))
                                    }
                                )
                            )
                        )
                    },
                )

                SubagentTools.LIST -> tool.copy(
                    execute = {
                        val runs = SubagentRegistry.snapshot()
                        val text = if (runs.isEmpty()) "(no subagents in this process)" else runs.joinToString("\n") {
                            "${it.id} [${it.status.name.lowercase()}] background=${it.background} depth=${it.depth} \"${it.title}\""
                        }
                        listOf(UIMessagePart.Text(text))
                    },
                )

                else -> tool
            }
        }
    }

    private fun subagentStatusJson(run: SubagentRun, extraError: String? = null): String =
        json.encodeToString(
            buildJsonObject {
                put("ok", JsonPrimitive(run.status == SubagentStatus.DONE))
                put("id", JsonPrimitive(run.id))
                put("status", JsonPrimitive(run.status.name.lowercase()))
                put("background", JsonPrimitive(run.background))
                put("title", JsonPrimitive(run.title))
                run.result?.let { put("result", JsonPrimitive(it)) }
                (run.error ?: extraError)?.let { put("error", JsonPrimitive(it)) }
            }
        )

    private suspend fun runSubagentGeneration(
        settings: Settings,
        model: Model,
        assistant: Assistant,
        memories: List<MemoryFile>?,
        conversationId: Uuid?,
        workspaceCwd: String?,
        depth: Int,
        tools: List<Tool>,
        task: String,
        title: String,
    ): String {
        val prompt = buildString {
            appendLine("你是主智能体派出的子智能体（深度 ${depth + 1}）。任务标题：$title")
            appendLine("你拥有与主智能体相同的模型、工作区与工具，但：")
            appendLine("- 任何需要用户审批的工具调用都会被拒绝；不要尝试绕过，也不要谎称执行成功。")
            appendLine("- 你不能向用户提问，也不能派发超过深度/并发限制的子智能体。")
            appendLine("- 请独立完成下面的任务，直接返回可交付的结果；信息不足时说明假设或需要主智能体补充什么。")
            appendLine("当你完成时，用简洁、可验证的文字给出结果（主智能体会读取你的最后一条回答）。")
            appendLine()
            append(task)
        }
        var last: UIMessage? = null
        val childTools = tools.filterNot { it.name == "ask_user" }
        generateText(
            settings = settings,
            model = model,
            messages = listOf(UIMessage.user(prompt = prompt)),
            assistant = assistant,
            memories = memories,
            tools = childTools,
            processingStatus = MutableStateFlow(null),
            conversationSystemPrompt = null,
            conversationId = conversationId,
            workspaceCwd = workspaceCwd,
            includePlugins = true,
            subagentDepth = depth + 1,
            usageKind = "subagent",
        ).collect { chunk ->
            if (chunk is GenerationChunk.Messages) last = chunk.messages.lastOrNull()
        }
        return last?.toText()?.trim()?.take(24_000)?.ifBlank { "（子智能体没有返回文本）" } ?: "（子智能体没有返回文本）"
    }

}

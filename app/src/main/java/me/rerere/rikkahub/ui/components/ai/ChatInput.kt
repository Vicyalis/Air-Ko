package me.rerere.rikkahub.ui.components.ai

import android.os.SystemClock
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.delete
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import me.rerere.ui.toast.ToastType
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ModelType
import me.rerere.ai.ui.UIMessagePart
import me.rerere.asr.ASRStatus
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowUp02
import me.rerere.hugeicons.stroke.AtSign
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.CommandLine
import me.rerere.hugeicons.stroke.Fullscreen
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.service.MessageQueueState
import me.rerere.rikkahub.service.QueuedMessage
import me.rerere.rikkahub.ui.components.ai.completion.ChatCompletionContext
import me.rerere.rikkahub.ui.components.ai.completion.ChatCompletionItem
import me.rerere.rikkahub.ui.components.ai.completion.ChatCompletionList
import me.rerere.rikkahub.ui.components.ai.completion.ChatCompletionProvider
import me.rerere.rikkahub.ui.components.ai.mentionui.MentionCapsule
import me.rerere.rikkahub.ui.components.ai.mentionui.MentionToken
import me.rerere.rikkahub.ui.components.ai.mentionui.PinnedMention
import me.rerere.rikkahub.ui.components.ai.mentionui.mentionKindForInserted
import me.rerere.rikkahub.ui.components.ai.mentionui.mentionRemovalRange
import me.rerere.rikkahub.ui.components.ai.mentionui.parseMentionTokens
import me.rerere.rikkahub.ui.components.ai.mentionui.rememberMentionOutputTransformation
import me.rerere.rikkahub.ui.components.ai.mentionui.rememberMentionVisuals
import me.rerere.rikkahub.ui.components.ui.KeepScreenOn
import me.rerere.rikkahub.ui.components.ui.permission.PermissionManager
import me.rerere.rikkahub.ui.components.ui.permission.PermissionRecordAudio
import me.rerere.rikkahub.ui.components.ui.permission.rememberPermissionState
import me.rerere.rikkahub.ui.context.LocalASRState
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.utils.SoundEffectPlayer
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.seconds
import me.rerere.rikkahub.ui.pages.chat.VoicePhase
import me.rerere.rikkahub.ui.pages.chat.VoiceSessionState
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import kotlin.uuid.Uuid

@Composable
fun ChatInput(
    state: ChatInputState,
    loading: Boolean,
    settings: Settings,
    // 会话视角下的助手和模型：会话开始后以会话上固定的配置为准
    assistant: Assistant,
    chatModel: Model?,
    hazeState: HazeState,
    onUpdateSearchMode: (SearchMode) -> Unit,
    modifier: Modifier = Modifier,
    inputFocusRequester: FocusRequester? = null,
    completionProviders: List<ChatCompletionProvider> = emptyList(),
    onUpdateChatModel: (Model) -> Unit,
    onUpdateAssistant: (Assistant) -> Unit,
    onUpdateSearchService: (Int) -> Unit,
    onMoreClick: () -> Unit,
    onCancelClick: () -> Unit,
    onSendClick: () -> Unit,
    onLongSendClick: () -> Unit,
    messageQueue: MessageQueueState = MessageQueueState(),
    onRemoveQueuedMessage: (Uuid) -> Unit = {},
    onBeginEditQueuedMessage: (Uuid) -> QueuedMessage? = { null },
    onFinishEditQueuedMessage: (Uuid, List<UIMessagePart>?) -> Unit = { _, _ -> },
    onResumeMessageQueue: () -> Unit = {},
    onStartVoiceMode: (() -> Unit)? = null,
    voiceState: VoiceSessionState = VoiceSessionState(),
    onStopVoiceMode: () -> Unit = {},
) {
    val toaster = LocalToaster.current
    val containerColor = MaterialTheme.colorScheme.surfaceContainerLow

    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    val themeShape = MaterialTheme.shapes.largeIncreased
    val containerShape = RoundedCornerShape(
        topStart = themeShape.topStart,
        topEnd = themeShape.topEnd,
        bottomEnd = themeShape.bottomEnd,
        bottomStart = themeShape.bottomStart,
    )
    val modelListState = rememberModelListState(
        modelId = chatModel?.id,
        providers = settings.providers,
        type = ModelType.CHAT,
    )

    fun sendMessage() {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        if (loading && state.isEmpty()) onCancelClick() else onSendClick()
    }

    fun sendMessageWithoutAnswer() {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        if (loading && state.isEmpty()) onCancelClick() else onLongSendClick()
    }

    val asr = LocalASRState.current
    val asrState by asr.state.collectAsState()
    val hapticFeedback = LocalHapticFeedback.current
    val soundEffectPlayer: SoundEffectPlayer = koinInject()
    LaunchedEffect(Unit) {
        soundEffectPlayer.preload(R.raw.asr_start, R.raw.asr_stop)
    }
    val asrPermission = rememberPermissionState(PermissionRecordAudio)
    PermissionManager(permissionState = asrPermission)
    var asrBaseText by remember { mutableStateOf("") }
    LaunchedEffect(asrState.status) {
        when (asrState.status) {
            ASRStatus.Listening -> {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                soundEffectPlayer.play(R.raw.asr_start)
            }

            ASRStatus.Stopping -> {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.GestureEnd)
                soundEffectPlayer.play(R.raw.asr_stop)
            }

            else -> {}
        }
    }
    LaunchedEffect(asrState.errorMessage) {
        asrState.errorMessage?.takeIf { it.isNotBlank() }?.let { message ->
            toaster.show(message = message, type = ToastType.Error)
        }
    }

    // 底部渐变遮罩：从输入区顶部一直过渡到屏幕底部（键盘弹出时到键盘上沿），避免消息透到系统导航栏
    val scrimColor = MaterialTheme.colorScheme.background
    val imeInsets = WindowInsets.ime
    Surface(
        color = Color.Transparent,
        modifier = Modifier.drawWithCache {
            val brush = Brush.verticalGradient(
                colors = listOf(scrimColor.copy(alpha = 0f), scrimColor),
                startY = 0f,
                endY = (size.height - imeInsets.getBottom(this)).coerceAtLeast(1f),
            )
            onDrawBehind { drawRect(brush) }
        },
    ) {
        Column(
            modifier = modifier
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 8.dp)
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MessageQueuePanel(
                state = messageQueue,
                onRemove = onRemoveQueuedMessage,
                onBeginEdit = onBeginEditQueuedMessage,
                onFinishEdit = onFinishEditQueuedMessage,
                onResume = onResumeMessageQueue,
            )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(containerShape)
                    .chatInputHaze(
                        hazeState = hazeState,
                        displaySetting = settings.displaySetting,
                        containerColor = containerColor,
                        shape = containerShape,
                    ),
                shape = containerShape,
                tonalElevation = 0.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                color = if (settings.displaySetting.enableBlurEffect) Color.Transparent else containerColor,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (voiceState.phase != VoicePhase.Off) {
                        VoiceModeRow(
                            state = voiceState,
                            onStop = onStopVoiceMode,
                            onRetry = { onStartVoiceMode?.invoke() },
                        )
                        androidx.compose.material3.HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                    }
                    if (state.messageContent.isNotEmpty()) {
                        MediaFileInputRow(state = state)
                    }

                    TextInputRow(
                        state = state,
                        assistant = assistant,
                        completionProviders = completionProviders,
                        onSendMessage = { sendMessage() },
                        inputFocusRequester = inputFocusRequester,
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            // Model Picker
                            ModelSelectorButton(
                                state = modelListState,
                                onlyIcon = true,
                                modifier = Modifier,
                            )

                            // Search
                            val enableSearchMsg = stringResource(R.string.web_search_enabled)
                            val disableSearchMsg = stringResource(R.string.web_search_disabled)
                            SearchPickerButton(
                                enableSearch = assistant.enableWebSearch,
                                settings = settings,
                                onUpdateSearchMode = { mode ->
                                    onUpdateSearchMode(mode)
                                    val enabled = mode != SearchMode.OFF
                                    toaster.show(
                                        message = if (enabled) enableSearchMsg else disableSearchMsg,
                                        duration = 1.seconds,
                                        type = if (enabled) {
                                            ToastType.Success
                                        } else {
                                            ToastType.Normal
                                        }
                                    )
                                },
                                onUpdateSearchService = onUpdateSearchService,
                                model = chatModel,
                            )

                            // Reasoning
                            if (chatModel?.abilities?.contains(ModelAbility.REASONING) == true) {
                                ReasoningButton(
                                    reasoningLevel = assistant.reasoningLevel,
                                    onUpdateReasoningLevel = {
                                        onUpdateAssistant(assistant.copy(reasoningLevel = it))
                                    },
                                    onlyIcon = true,
                                )
                            }

                        }

                        ActionIconButton(
                            onClick = onMoreClick
                        ) {
                            Icon(
                                imageVector = HugeIcons.Add01,
                                contentDescription = stringResource(R.string.more_options)
                            )
                        }

                        if (!voiceState.isActive && (asrState.isAvailable || asrState.isRecording)) {
                            AsrButton(
                                state = asrState,
                                onClick = {
                                    when (asrState.status) {
                                        ASRStatus.Listening -> asr.stop()
                                        ASRStatus.Idle, ASRStatus.Error -> {
                                            if (!asrPermission.allRequiredPermissionsGranted) {
                                                asrPermission.requestPermissions()
                                            } else {
                                                asrBaseText = state.textContent.text.toString()
                                                asr.start { transcript ->
                                                    val spacer =
                                                        if (asrBaseText.isBlank() || transcript.isBlank()) "" else " "
                                                    state.setMessageText(asrBaseText + spacer + transcript)
                                                }
                                            }
                                        }

                                        ASRStatus.Connecting, ASRStatus.Stopping -> {}
                                    }
                                }
                            )
                        }

                        if (loading) {
                            KeepScreenOn()
                        }

                        AnimatedVisibility(
                            visible = !asrState.isRecording,
                            enter = fadeIn() + scaleIn(),
                            exit = fadeOut() + scaleOut(),
                        ) {
                            SendButton(
                                loading = loading,
                                empty = state.isEmpty(),
                                onClick = { sendMessage() },
                                onLongClick = { sendMessageWithoutAnswer() },
                            )
                        }
                    }
                }
            }

        }
    }

    ModelListSheet(
        state = modelListState,
        onSelect = onUpdateChatModel,
    )
}

@Composable
private fun SendButton(
    loading: Boolean,
    empty: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val showStop = loading && empty
    val containerColor = when {
        showStop -> MaterialTheme.colorScheme.errorContainer
        empty -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.primary
    }
    val contentColor = when {
        showStop -> MaterialTheme.colorScheme.onErrorContainer
        empty -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        else -> MaterialTheme.colorScheme.onPrimary
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(30.dp)
            .testTag("chat_send_button")
            .clip(CircleShape)
            .combinedClickable(
                enabled = showStop || !empty,
                onClick = onClick,
                onLongClick = onLongClick,
            )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = CircleShape,
            color = containerColor,
            content = {},
        )
        Icon(
            imageVector = if (showStop) HugeIcons.Cancel01 else HugeIcons.ArrowUp02,
            contentDescription = stringResource(if (showStop) R.string.stop else R.string.send),
            tint = contentColor,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun ActionIconButton(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.size(30.dp),
        shape = CircleShape,
        tonalElevation = 0.dp,
        color = Color.Transparent,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

@Composable
private fun TextInputRow(
    state: ChatInputState,
    assistant: Assistant,
    completionProviders: List<ChatCompletionProvider>,
    onSendMessage: () -> Unit,
    inputFocusRequester: FocusRequester? = null,
) {
    val settings = LocalSettings.current
    val filesManager: FilesManager = koinInject()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (state.isEditing()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = stringResource(R.string.editing))
                    Spacer(Modifier.weight(1f))
                    Icon(
                        imageVector = HugeIcons.Cancel01,
                        contentDescription = stringResource(R.string.cancel_edit),
                        modifier = Modifier.clickable { state.clearInput() }
                    )
                }
            }
        }

        var isFocused by remember { mutableStateOf(false) }
        var isFullScreen by remember { mutableStateOf(false) }
        var completionList by remember { mutableStateOf<ChatCompletionList?>(null) }
        var completionSelection by remember { mutableStateOf(0) }
        val enterScope = rememberCoroutineScope()
        // 候选"选中 → await onSelected 副作用 → 发送"链路进行中：忽略重复 Enter，避免一次按键发两条
        var enterSending by remember { mutableStateOf(false) }
        var lastEnterSendAt by remember { mutableStateOf(0L) }
        // —— 提及 / 调用展示层：只读文本状态，不参与候选过滤、Enter 语义与发送决策 ——
        val mentionVisuals = rememberMentionVisuals()
        val pinnedMentionsState = remember { mutableStateOf(emptyList<PinnedMention>()) }
        var pinnedMentions by pinnedMentionsState
        val mentionText = state.textContent.text.toString()
        val mentionTokens = remember(mentionText, pinnedMentions) {
            parseMentionTokens(mentionText, pinnedMentions)
        }
        // 输入框内 token 变色：OutputTransformation 只影响显示，不改 TextFieldState / IME 组合 / 撤销栈
        val mentionOutputTransformation = rememberMentionOutputTransformation(pinnedMentionsState)
        LaunchedEffect(mentionText) {
            // 已从文本里删除的选中记录同步清理，避免之后手打同款文本时“复活”旧记录
            if (pinnedMentions.isNotEmpty()) {
                val pruned = if (mentionText.isBlank()) emptyList() else pinnedMentions.filter { it.text in mentionText }
                if (pruned != pinnedMentions) pinnedMentions = pruned
            }
        }
        LaunchedEffect(completionList) {
            completionSelection = 0
        }
        val receiveContentListener = remember(
            settings.displaySetting.pasteLongTextAsFile, settings.displaySetting.pasteLongTextThreshold
        ) {
            ReceiveContentListener { transferableContent ->
                when {
                    transferableContent.hasMediaType(MediaType.Image) -> {
                        transferableContent.consume { item ->
                            val uri = item.uri
                            if (uri != null) {
                                state.addImages(
                                    filesManager.createChatFilesByContents(
                                        listOf(uri)
                                    )
                                )
                            }
                            uri != null
                        }
                    }

                    settings.displaySetting.pasteLongTextAsFile && transferableContent.hasMediaType(MediaType.Text) -> {
                        transferableContent.consume { item ->
                            val text = item.text?.toString()
                            if (text != null && text.length > settings.displaySetting.pasteLongTextThreshold) {
                                val document = filesManager.createChatTextFile(text)
                                state.addFiles(listOf(document))
                                true
                            } else {
                                false
                            }
                        }
                    }

                    else -> transferableContent
                }
            }
        }

        LaunchedEffect(completionProviders, isFocused) {
            if (!isFocused || completionProviders.isEmpty()) {
                completionList = null
                return@LaunchedEffect
            }

            snapshotFlow {
                ChatCompletionContext(
                    text = state.textContent.text.toString(),
                    selection = state.textContent.selection,
                )
            }.collectLatest { context ->
                val lists = completionProviders.mapNotNull { provider ->
                    try {
                        provider.complete(context)
                            ?.takeIf { it.items.isNotEmpty() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                val primary = lists.firstOrNull()
                completionList = primary?.let { list ->
                    // 分组轮转而不是按分数混排：工作区文件的分数量级（500~2500）远大于
                    // 技能/快捷消息（10~30），混排后 take(8) 会把另一类完全挤掉。
                    // 轮转保证每个来源至少露出前几项，用户再输入即可继续过滤。
                    val compatible = lists.filter { it.replacementRange == list.replacementRange }
                    val mergedItems = buildList {
                        val seen = HashSet<String>(16)
                        var cursor = 0
                        while (size < MAX_COMPLETION_ITEMS &&
                            compatible.any { cursor < it.items.size }
                        ) {
                            compatible.forEach { candidate ->
                                val item = candidate.items.getOrNull(cursor) ?: return@forEach
                                val key = item.label + "\u0000" + item.insertText
                                if (size < MAX_COMPLETION_ITEMS && seen.add(key)) {
                                    add(item)
                                }
                            }
                            cursor++
                        }
                    }
                    list.copy(items = mergedItems)
                }
            }
        }

        // —— Enter / 候选的统一执行入口（7/8）：硬件键盘与 IME 动作都先过 decideChatInputEnter ——

        /** 应用候选文本 → await onSelected 副作用 → 若为"选中并发送"则发送（鼠标点选不发送）。 */
        fun applyCompletionItem(list: ChatCompletionList, index: Int, sendAfterSelect: Boolean) {
            val item = list.items.getOrNull(index) ?: return
            state.applyCompletion(list.replacementRange, item)
            // 选中后立刻记下完整 token（含空格的多词名称 / 工作区路径），输入框变色与下方胶囊即时出现；
            // 仅为展示层记录，不影响 onSelected await / 发送时序
            mentionKindForInserted(item.insertText)?.let { kind ->
                pinnedMentions = pinnedMentions + PinnedMention(kind, item.insertText.trimEnd())
            }
            completionList = null
            // 同步置位：同一次 Enter 的另一个事件（硬件 key / IME action）立刻到达时也能看到进行中状态
            if (sendAfterSelect) enterSending = true
            enterScope.launch {
                try {
                    try {
                        item.onSelected?.invoke()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // 副作用失败不阻塞发送；记录后继续（至少不让一次按键静默丢失）
                        Log.w(TAG, "completion onSelected failed", e)
                    }
                    if (sendAfterSelect) {
                        // 副作用已落地：走与发送按钮相同的 sendMessage 入口
                        lastEnterSendAt = SystemClock.uptimeMillis()
                        onSendMessage()
                    }
                } finally {
                    if (sendAfterSelect) enterSending = false
                }
            }
        }

        fun currentEnterAction(
            shiftPressed: Boolean,
            list: ChatCompletionList?,
        ): ChatInputEnterAction = decideChatInputEnter(
            text = state.textContent.text.toString(),
            selection = state.textContent.selection,
            compositionActive = state.textContent.composition != null,
            completionSize = list?.items?.size ?: 0,
            selectedIndex = completionSelection,
            sendOnEnter = settings.displaySetting.sendOnEnter,
            isEmpty = state.isEmpty(),
            isSending = enterSending,
            shiftPressed = shiftPressed,
        )

        /** 唯一发送入口：硬件 key event 与 IME action 对同一次 Enter 可能各触发一次，短窗口内只发一次。 */
        fun sendOnce() {
            val now = SystemClock.uptimeMillis()
            if (now - lastEnterSendAt < ENTER_DEDUP_WINDOW_MS) return
            lastEnterSendAt = now
            onSendMessage()
        }

        /** 执行统一的 Enter 动作；返回 true 表示事件已消费（不再交给 TextField/IME）。 */
        fun performEnterAction(action: ChatInputEnterAction, list: ChatCompletionList?): Boolean = when (action) {
            is ChatInputEnterAction.SelectOnly -> {
                list?.let { applyCompletionItem(it, action.index, sendAfterSelect = false) }
                true
            }

            is ChatInputEnterAction.SelectAndSend -> {
                list?.let { applyCompletionItem(it, action.index, sendAfterSelect = true) }
                true
            }

            ChatInputEnterAction.Send -> {
                sendOnce()
                true
            }

            // Newline：交还 TextField/IME 默认处理（插入换行）；None：交还 IME（组合文本）
            ChatInputEnterAction.Newline,
            ChatInputEnterAction.None,
                -> false
        }

        completionList?.takeIf { it.items.isNotEmpty() }?.let { list ->
            val completionTrigger = mentionText.getOrNull(list.replacementRange.min)
            val popupAccent = if (mentionVisuals.enabled) {
                mentionVisuals.accentForTrigger(completionTrigger)
            } else {
                MaterialTheme.colorScheme.primary
            }
            CompletionPopup(
                completionList = list,
                selectedIndex = completionSelection.coerceIn(0, list.items.lastIndex),
                accent = popupAccent,
                isMentionTrigger = completionTrigger == '@',
                onItemClick = { item ->
                    // 鼠标点选：沿用同一选择动作，但不自动发送
                    val index = list.items.indexOf(item)
                    if (index >= 0) applyCompletionItem(list, index, sendAfterSelect = false)
                },
            )
        }

        TextField(
            state = state.textContent,
            outputTransformation = mentionOutputTransformation,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("chat_input")
                .contentReceiver(receiveContentListener)
                .then(if (inputFocusRequester != null) Modifier.focusRequester(inputFocusRequester) else Modifier)
                .onFocusChanged {
                    isFocused = it.isFocused
                }
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val list = completionList?.takeIf { it.items.isNotEmpty() }
                    val composing = state.textContent.composition != null
                    when (event.key) {
                        Key.DirectionUp -> {
                            if (list == null || composing) false
                            else {
                                completionSelection =
                                    (completionSelection - 1 + list.items.size) % list.items.size
                                true
                            }
                        }

                        Key.DirectionDown -> {
                            if (list == null || composing) false
                            else {
                                completionSelection = (completionSelection + 1) % list.items.size
                                true
                            }
                        }

                        Key.Escape -> {
                            if (list == null) false
                            else {
                                completionList = null
                                true
                            }
                        }

                        Key.Enter, Key.NumPadEnter -> {
                            if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) {
                                false
                            } else if (enterSending ||
                                SystemClock.uptimeMillis() - lastEnterSendAt < ENTER_DEDUP_WINDOW_MS
                            ) {
                                // 候选"选中并发送"进行中 / 刚发送完：吞掉同一次 Enter 的重复事件，
                                // 避免把换行插进待发送文本或清空后的输入框
                                true
                            } else {
                                when (val action = currentEnterAction(event.isShiftPressed, list)) {
                                    // Shift+Enter 换行 / IME 组合中：交还 TextField / IME 默认处理
                                    ChatInputEnterAction.Newline,
                                    ChatInputEnterAction.None,
                                        -> false

                                    else -> performEnterAction(action, list)
                                }
                            }
                        }

                        else -> false
                    }
                },
            shape = MaterialTheme.shapes.largeIncreased,
            placeholder = {
                Text(stringResource(R.string.chat_input_placeholder))
            },
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = if (settings.displaySetting.sendOnEnter) ImeAction.Send else ImeAction.Default
            ),
            onKeyboardAction = { onEditCommand ->
                if (!enterSending &&
                    SystemClock.uptimeMillis() - lastEnterSendAt >= ENTER_DEDUP_WINDOW_MS
                ) {
                    val list = completionList?.takeIf { it.items.isNotEmpty() }
                    when (val action = currentEnterAction(shiftPressed = false, list = list)) {
                        is ChatInputEnterAction.SelectOnly ->
                            list?.let { applyCompletionItem(it, action.index, sendAfterSelect = false) }

                        is ChatInputEnterAction.SelectAndSend ->
                            list?.let { applyCompletionItem(it, action.index, sendAfterSelect = true) }

                        ChatInputEnterAction.Send -> sendOnce()

                        // sendOnEnter=false 且无候选：执行 IME 默认动作（换行）；空输入时不往输入框里塞换行
                        ChatInputEnterAction.Newline -> if (!state.isEmpty()) onEditCommand()

                        // IME 仍在组合文本：不发送、不选候选，也不触发默认编辑动作
                        ChatInputEnterAction.None -> Unit
                    }
                }
            },
            colors = TextFieldDefaults.colors().copy(
                unfocusedIndicatorColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
            trailingIcon = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isFocused) {
                        IconButton(
                            onClick = {
                                isFullScreen = !isFullScreen
                            }) {
                            Icon(HugeIcons.Fullscreen, null)
                        }
                    }
                }
            },
        )
        // 输入框下方的长圆角胶囊：把当前文本里的 / 调用与 @ 提及包住；点 chip 即移除该调用
        AnimatedVisibility(
            visible = mentionVisuals.enabled && mentionTokens.isNotEmpty(),
            enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
        ) {
            MentionCapsule(
                visuals = mentionVisuals,
                tokens = mentionTokens,
                onRemove = { token ->
                    pinnedMentions = removeMentionToken(state, token, pinnedMentions)
                },
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (isFullScreen) {
            FullScreenEditor(
                state = state,
                pinnedMentionsState = pinnedMentionsState,
                onDone = { isFullScreen = false },
            )
        }
    }
}

private const val MAX_COMPLETION_ITEMS = 8
private const val TAG = "ChatInput"

/** 同一次 Enter 可能同时触发硬件 key event 与 IME action；该窗口内只发送一次。 */
private const val ENTER_DEDUP_WINDOW_MS = 300L

@Composable
private fun CompletionPopup(
    completionList: ChatCompletionList,
    selectedIndex: Int,
    accent: Color,
    isMentionTrigger: Boolean,
    onItemClick: (ChatCompletionItem) -> Unit,
) {
    val listState = rememberLazyListState()
    val dark = LocalDarkMode.current
    LaunchedEffect(selectedIndex) {
        if (selectedIndex in completionList.items.indices) {
            listState.animateScrollToItem(selectedIndex)
        }
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 300.dp)
            .testTag("completion_popup"),
        shape = RoundedCornerShape(24.dp),
        tonalElevation = 2.dp,
        border = BorderStroke(1.dp, accent.copy(alpha = if (dark) 0.42f else 0.34f)),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column {
            // 与选中后的胶囊 / chip 同一套配色：/ 用调用色、@ 用提及色，并标出当前是“调用”还是“提及”
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = if (isMentionTrigger) HugeIcons.AtSign else HugeIcons.CommandLine,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = accent,
                )
                Text(
                    text = if (isMentionTrigger) "提及" else "调用",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "↑↓ 选择 · ↵ 确认",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(
                    items = completionList.items,
                    key = { _, item -> "${item.label}:${item.insertText}" },
                ) { index, item ->
                    val selected = index == selectedIndex
                    Surface(
                        onClick = { onItemClick(item) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = if (selected) {
                            accent.copy(alpha = if (dark) 0.22f else 0.13f)
                        } else {
                            Color.Transparent
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            item.icon?.let { icon ->
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(accent.copy(alpha = if (dark) 0.20f else 0.11f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(17.dp),
                                        tint = accent,
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(1.dp),
                            ) {
                                Text(
                                    text = item.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                item.detail?.let { detail ->
                                    Text(
                                        text = detail,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (selected) {
                                // 提示回车即可选中当前行；实心 accent 上按亮度选深 / 浅文字
                                Surface(
                                    shape = CircleShape,
                                    color = accent,
                                    contentColor = if (accent.luminance() > 0.52f) Color(0xFF10161F) else Color.White,
                                ) {
                                    Text(
                                        text = "↵",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun ChatInputState.applyCompletion(
    replacementRange: TextRange,
    item: ChatCompletionItem,
) {
    val textLength = textContent.text.length
    val start = replacementRange.min.coerceIn(0, textLength)
    val end = replacementRange.max.coerceIn(start, textLength)
    textContent.edit {
        replace(start, end, item.insertText)
        selection = TextRange(start + item.insertText.length)
    }
}

/**
 * 点击胶囊 chip 移除该调用：删除 token 文本（连同其后的一个空格，避免留下双空格），
 * 并同步清掉对应的选中记录。只改输入文本，不触碰发送中的状态。
 */
private fun removeMentionToken(
    state: ChatInputState,
    token: MentionToken,
    pinnedMentions: List<PinnedMention>,
): List<PinnedMention> {
    val currentText = state.textContent.text.toString()
    val range = mentionRemovalRange(currentText, token) ?: return pinnedMentions
    state.textContent.edit {
        delete(range.first, range.last + 1)
    }
    val index = pinnedMentions.indexOfFirst { it.text == token.raw }
    if (index < 0) return pinnedMentions
    return pinnedMentions.toMutableList().also { it.removeAt(index) }
}

@Composable
private fun FullScreenEditor(
    state: ChatInputState,
    pinnedMentionsState: MutableState<List<PinnedMention>>,
    onDone: () -> Unit,
) {
    val mentionVisuals = rememberMentionVisuals()
    val mentionText = state.textContent.text.toString()
    val pinnedMentions = pinnedMentionsState.value
    val mentionTokens = remember(mentionText, pinnedMentions) {
        parseMentionTokens(mentionText, pinnedMentions)
    }
    val mentionOutputTransformation = rememberMentionOutputTransformation(pinnedMentionsState)
    BasicAlertDialog(
        onDismissRequest = {
            onDone()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
            verticalArrangement = Arrangement.Bottom
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 800.dp)
                    .fillMaxHeight(0.9f),
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .padding(8.dp)
                        .fillMaxSize(),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row {
                        TextButton(
                            onClick = {
                                onDone()
                            }) {
                            Text(stringResource(R.string.chat_page_save))
                        }
                    }
                    TextField(
                        state = state.textContent,
                        outputTransformation = mentionOutputTransformation,
                        modifier = Modifier
                            .padding(bottom = 2.dp)
                            .weight(1f)
                            .fillMaxWidth(),
                        shape = RoundedCornerShape(32.dp),
                        placeholder = {
                            Text(stringResource(R.string.chat_input_placeholder))
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                        ),
                        colors = TextFieldDefaults.colors().copy(
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                        ),
                    )
                    AnimatedVisibility(
                        visible = mentionVisuals.enabled && mentionTokens.isNotEmpty(),
                        enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                        exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
                    ) {
                        MentionCapsule(
                            visuals = mentionVisuals,
                            tokens = mentionTokens,
                            onRemove = { token ->
                                pinnedMentionsState.value = removeMentionToken(
                                    state = state,
                                    token = token,
                                    pinnedMentions = pinnedMentionsState.value,
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

package me.rerere.rikkahub.ui.pages.extensions.workspace

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebSettings
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ComputerDesk01
import me.rerere.hugeicons.stroke.Earth
import me.rerere.hugeicons.stroke.Fullscreen
import me.rerere.hugeicons.stroke.Keyboard
import me.rerere.hugeicons.stroke.Minimize01
import me.rerere.hugeicons.stroke.MessageAdd01
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Stop
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import org.json.JSONObject
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.getActivity
import me.rerere.ui.toast.ToastType
import me.rerere.workspace.WorkspaceDesktopCatalog
import me.rerere.workspace.WorkspaceDesktop
import org.koin.compose.koinInject

/**
 * 工作区桌面页: 把 rootfs 里跑着的 code-server / noVNC / JupyterLab / 自定义服务直接内嵌到 App 里。
 *
 * WebView 只允许停在回环地址: 页面背后是一个能读写 /workspace 的本机服务, 一旦跟随链接跳到公网,
 * 等于把一个可执行的浏览器交给外部站点, 所以外链一律转交系统浏览器。
 */
@Composable
fun WorkspaceDesktopPage(id: String, conversationId: String = "") {
    val manager: WorkspaceDesktopManager = koinInject()
    val repository: WorkspaceRepository = koinInject()
    val uriHandler = LocalUriHandler.current
    val toaster = LocalToaster.current
    val state by manager.observe(id).collectAsStateWithLifecycle(
        initialValue = WorkspaceDesktopState(workspaceId = id),
    )
    val settings = LocalSettings.current

    val noBrowserMessage = stringResource(R.string.wp5_desktop_page_no_browser)

    var workspaceName by remember(id) { mutableStateOf<String?>(null) }
    var webView by remember(id) { mutableStateOf<WebView?>(null) }
    var loading by remember(id) { mutableStateOf(false) }
    var loadFailed by remember(id) { mutableStateOf(false) }
    var fullscreen by remember(id) {
        mutableStateOf(settings.displaySetting.desktopFullscreenByDefault)
    }
    // 桌面上的下拉悬浮聊天（类似 PC QQ）：默认不 Pin，点桌面即收起
    var chatPanelVisible by remember(id) { mutableStateOf(false) }
    var chatPinned by remember(id) { mutableStateOf(false) }

    // 全屏时返回键先退出全屏, 而不是直接离开页面
    BackHandler(enabled = fullscreen) { fullscreen = false }
    // 悬浮聊天打开时，返回键先收起聊天
    BackHandler(enabled = chatPanelVisible) { chatPanelVisible = false }

    // 全屏 = 连系统栏一起藏起来; 退出全屏或离开页面时都要放回来
    val view = LocalView.current
    val activity = view.context.getActivity()
    DisposableEffect(view, activity, fullscreen) {
        val controller = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        if (fullscreen && controller != null) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    // 进页面先把自己的状态对一遍; 页面在安装/启动完成前被打开时, 探测结果会自行刷新
    LaunchedEffect(id) {
        workspaceName = runCatching { repository.getById(id)?.name }.getOrNull()
        manager.refresh(id)
    }

    // 点击即开：桌面已安装但没在运行时，进页面自动启动一次
    var autoStarted by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id, state.loaded, state.installed, state.running, state.busy, state.desktop) {
        if (!autoStarted && state.loaded && state.desktop != WorkspaceDesktop.NONE &&
            state.installed != false && !state.running && state.busy == null
        ) {
            autoStarted = true
            manager.start(id)
        }
    }

    fun openExternal(target: String) {
        runCatching { uriHandler.openUri(target) }.onFailure {
            toaster.show(noBrowserMessage, type = ToastType.Warning)
        }
    }

    val webUrl = state.plan?.url?.takeIf { state.loaded && state.running }
    val isVncDesktop = webUrl?.contains("vnc_lite.html") == true
    var keyboardVisible by remember(id) { mutableStateOf(false) }
    var keyboardText by remember(id) { mutableStateOf("") }
    fun sendKeyboardInput(withEnter: Boolean) {
        val view = webView ?: return
        // noVNC 的 Keyboard 监听挂在 canvas 上，且不校验 isTrusted；把文字在 canvas 上
        // 合成 keydown/keyup 才能真正送到远端（document 上派发不会冒泡到 canvas）。
        val payload = JSONObject.quote(keyboardText)
        view.evaluateJavascript(
            "window.__airkoSendText && window.__airkoSendText(" + payload + ", " + withEnter + ")",
            null,
        )
        keyboardText = ""
        keyboardVisible = false
    }

    Scaffold(
        topBar = {
            // 全屏时连应用栏一起让位, 桌面视图铺满整个页面
            if (!fullscreen) {
                TopAppBar(
                    title = {
                        Text(
                            text = workspaceName ?: stringResource(R.string.wp5_desktop_page_title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = { BackButton() },
                    actions = {
                        // 下拉悬浮聊天：半全屏时和其他按钮放在一起
                        IconButton(onClick = { chatPanelVisible = true }) {
                            Icon(
                                HugeIcons.MessageAdd01,
                                contentDescription = stringResource(R.string.desktop_floating_chat),
                            )
                        }
                        if (webUrl != null) {
                            IconButton(
                                onClick = {
                                    loadFailed = false
                                    webView?.reload()
                                }
                            ) {
                                Icon(
                                    HugeIcons.Refresh01,
                                    contentDescription = stringResource(R.string.wp5_desktop_page_reload),
                                )
                            }
                            IconButton(onClick = { openExternal(webUrl) }) {
                                Icon(
                                    HugeIcons.Earth,
                                    contentDescription = stringResource(R.string.wp5_desktop_page_open_browser),
                                )
                            }
                            // 停掉桌面进程: 复用工作区详情页同一条停止流程 (发信号 + 等端口不再响应)
                            IconButton(
                                onClick = { manager.stop(id) },
                                enabled = state.busy == null,
                            ) {
                                Icon(
                                    HugeIcons.Stop,
                                    contentDescription = stringResource(R.string.wp5_desktop_action_stop),
                                )
                            }
                            IconButton(onClick = { fullscreen = true }) {
                                Icon(
                                    HugeIcons.Fullscreen,
                                    contentDescription = stringResource(R.string.wp5_desktop_page_fullscreen),
                                )
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    loadFailed = false
                                    manager.refresh(id)
                                }
                            ) {
                                Icon(
                                    HugeIcons.Refresh01,
                                    contentDescription = stringResource(R.string.wp5_desktop_page_refresh_state),
                                )
                            }
                        }
                    },
                    colors = CustomColors.topBarColors,
                )
            }
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
        ) {
            webUrl?.let { url ->
                DesktopWebView(
                    url = url,
                    onWebViewReady = { webView = it },
                    onWebViewReleased = { released -> if (webView === released) webView = null },
                    onLoadingChange = { loading = it },
                    onLoadFailed = { loadFailed = true },
                    onExternalUrl = ::openExternal,
                )
                if (loading) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter),
                    )
                }
            }

            if (webUrl == null || loadFailed) {
                DesktopPlaceholder(
                    state = state,
                    failedToLoad = loadFailed,
                    onStart = { manager.start(id) },
                    onReload = {
                        loadFailed = false
                        webView?.reload()
                    },
                    onRefresh = {
                        loadFailed = false
                        manager.refresh(id)
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .background(CustomColors.topBarColors.containerColor),
                )
            }

            // 全屏里没有顶栏, 留一个退出全屏的悬浮按钮 (返回键同样先退全屏)
            if (fullscreen) {
                FilledTonalIconButton(
                    onClick = { fullscreen = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                ) {
                    Icon(
                        HugeIcons.Minimize01,
                        contentDescription = stringResource(R.string.wp5_desktop_page_exit_fullscreen),
                    )
                }
            }

            // 全屏时聊天按钮放左上角，和退出全屏按钮正好对应
            if (fullscreen) {
                FilledTonalIconButton(
                    onClick = { chatPanelVisible = true },
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                ) {
                    Icon(
                        HugeIcons.MessageAdd01,
                        contentDescription = stringResource(R.string.desktop_floating_chat),
                    )
                }
            }

            // 未 Pin 时，点桌面任意位置收起聊天
            if (chatPanelVisible && !chatPinned) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { chatPanelVisible = false }
                )
            }

            AnimatedVisibility(
                visible = chatPanelVisible,
                enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                DesktopFloatingChatPanel(
                    conversationId = conversationId,
                    pinned = chatPinned,
                    onPinnedChange = { chatPinned = it },
                    onDismiss = { chatPanelVisible = false },
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(0.62f),
                )
            }

            // noVNC 桌面没有可聚焦的输入框，软键盘打不出字：给一个键盘按钮 + 文本框桥接
            if (isVncDesktop) {
                FilledTonalIconButton(
                    onClick = { keyboardVisible = true },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp),
                ) {
                    Icon(
                        HugeIcons.Keyboard,
                        contentDescription = stringResource(R.string.desktop_keyboard_input),
                    )
                }
            }

            if (keyboardVisible) {
                AlertDialog(
                    onDismissRequest = { keyboardVisible = false },
                    title = { Text(stringResource(R.string.desktop_keyboard_title)) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = keyboardText,
                                onValueChange = { keyboardText = it },
                                singleLine = true,
                                label = { Text(stringResource(R.string.desktop_keyboard_hint)) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(onClick = { sendKeyboardInput(withEnter = false) }) {
                                    Text(stringResource(R.string.desktop_keyboard_send))
                                }
                                FilledTonalButton(onClick = { sendKeyboardInput(withEnter = true) }) {
                                    Text(stringResource(R.string.desktop_keyboard_send_enter))
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { keyboardVisible = false }) {
                            Text(stringResource(R.string.desktop_keyboard_cancel))
                        }
                    },
                )
            }
        }
    }

    DesktopFailureDialog(
        failure = state.failure,
        onDismiss = { manager.dismissFailure(id) },
    )
}

/**
 * 桌面没在运行 / 页面打不开时的占位。
 *
 * 文案按「先解决哪一步」排序: 没探测完 → 页面加载失败 → 缺 rootfs → 没配方案 → 没启动。
 */
@Composable
private fun DesktopPlaceholder(
    state: WorkspaceDesktopState,
    failedToLoad: Boolean,
    onStart: () -> Unit,
    onReload: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val probing = !state.loaded
    val busy = state.busy
    val plan = state.plan
    val notConfigured = plan == null || plan.url == null || plan.startScript == null

    val icon: ImageVector
    val title: String
    val description: String?
    when {
        probing -> {
            icon = HugeIcons.ComputerDesk01
            title = stringResource(R.string.wp5_desktop_page_probing)
            description = null
        }

        failedToLoad -> {
            icon = HugeIcons.Alert02
            title = stringResource(R.string.wp5_desktop_page_load_failed_title)
            description = stringResource(R.string.wp5_desktop_page_load_failed_desc)
        }

        !state.rootfsReady -> {
            icon = HugeIcons.ComputerDesk01
            title = stringResource(R.string.wp5_desktop_page_rootfs_missing)
            description = stringResource(R.string.wp5_desktop_page_rootfs_missing_desc)
        }

        notConfigured -> {
            icon = HugeIcons.ComputerDesk01
            title = stringResource(R.string.wp5_desktop_page_not_configured)
            description = stringResource(R.string.wp5_desktop_page_not_configured_desc)
        }

        else -> {
            icon = HugeIcons.ComputerDesk01
            title = stringResource(R.string.wp5_desktop_page_not_running)
            description = stringResource(R.string.wp5_desktop_page_not_running_desc)
        }
    }

    Column(
        modifier = modifier.padding(horizontal = 32.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        description?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }

        when {
            busy != null -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(desktopBusyLabel(busy), style = MaterialTheme.typography.bodyMedium)
                }
                // 安装的下载阶段把百分比也摊开, 不然看不出是不是卡住了
                if (busy == WorkspaceDesktopAction.INSTALL) {
                    state.download?.let { download ->
                        DesktopDownloadProgress(
                            progress = download,
                            modifier = Modifier.fillMaxWidth(0.8f),
                        )
                    }
                }
            }

            probing -> CircularProgressIndicator(modifier = Modifier.size(24.dp))

            else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // 页面打不开多半是桌面进程已经退了, 重新拉起来才是有效的下一步
                val canStart = state.rootfsReady && plan?.startScript != null
                if (canStart) {
                    Button(onClick = onStart) {
                        Text(stringResource(R.string.wp5_desktop_action_start))
                    }
                }
                if (failedToLoad && state.running) {
                    Button(onClick = onReload) {
                        Text(stringResource(R.string.wp5_desktop_page_reload))
                    }
                }
                FilledTonalButton(onClick = onRefresh) {
                    Text(stringResource(R.string.wp5_desktop_page_refresh_state))
                }
            }
        }
    }
}

private const val JUPYTER_FIT_SCRIPT =
    "(function(){var H=window.innerHeight;" +
        "var h=document.documentElement,b=document.body;" +
        "if(h){h.style.height=H+'px';h.style.minHeight=H+'px';}" +
        "if(b){b.style.height=H+'px';b.style.minHeight=H+'px';}" +
        "var s=document.getElementById('airko-jupyter-fit');" +
        "if(!s){s=document.createElement('style');s.id='airko-jupyter-fit';document.head.appendChild(s);}" +
        "s.textContent='html,body{height:'+H+'px!important;min-height:'+H+'px!important} " +
        ".jp-LabShell{height:'+H+'px!important;width:100%!important}';" +
        "window.dispatchEvent(new Event('resize'));" +
        "try{if(!window.__airkoJpDismiss){" +
        "var __airkoJpTries=0;" +
        "window.__airkoJpDismiss=setInterval(function(){" +
        "__airkoJpTries++;" +
        "var toasts=document.querySelectorAll('.Toastify__toast');" +
        "for(var i=0;i<toasts.length;i++){var t=toasts[i];var txt=(t.textContent||'');" +
        "if(txt.indexOf('Jupyter news')>=0||txt.indexOf('notified about')>=0){" +
        "var btns=t.querySelectorAll('button');var clicked=false;" +
        "for(var j=0;j<btns.length;j++){var label=(btns[j].textContent||'').trim();" +
        "if(label==='No'||label==='否'||label==='不用'){btns[j].click();clicked=true;break;}}" +
        "if(!clicked){var c=t.querySelector('.Toastify__close-button');if(c)c.click();}" +
        "clearInterval(window.__airkoJpDismiss);window.__airkoJpDismiss=null;return;}}" +
        "if(__airkoJpTries>75){clearInterval(window.__airkoJpDismiss);window.__airkoJpDismiss=null;}" +
        "},800);}}catch(e){}" +
        "})()"

/**
 * noVNC 页面的软键盘桥：WebView 里没有可聚焦的输入元素，Android 软键盘打不出字。
 * 把文字在 noVNC 的 canvas 上合成 keydown/keyup（其 Keyboard 处理器挂在 canvas，
 * 且不检查 isTrusted），这样键盘输入能真正送到远端桌面。
 */
private const val VNC_KEYBOARD_SCRIPT =
    "(function(){" +
        "if(window.__airkoSendText)return;" +
        "function cv(){return document.querySelector('#screen canvas')||document.querySelector('canvas');}" +
        "function dispatchKey(c, code, keyCode, key, shift){" +
        "var o={key:key,code:code,keyCode:keyCode,which:keyCode,shiftKey:!!shift,bubbles:true,cancelable:true};" +
        "c.dispatchEvent(new KeyboardEvent('keydown',o));c.dispatchEvent(new KeyboardEvent('keyup',o));}" +
        "function codeFor(ch){" +
        "if(ch>='a'&&ch<='z')return ['Key'+ch.toUpperCase(),65+(ch.charCodeAt(0)-97),ch,false];" +
        "if(ch>='A'&&ch<='Z')return ['Key'+ch,65+(ch.charCodeAt(0)-65),ch,true];" +
        "if(ch>='0'&&ch<='9')return ['Digit'+ch,48+(ch.charCodeAt(0)-48),ch,false];" +
        "if(ch===' ')return ['Space',32,' ',false];" +
        "var m={'.':['Period',190],',':['Comma',188],'/':['Slash',191],'-':['Minus',189],'=':['Equal',187],';':['Semicolon',186],'[':['BracketLeft',219],']':['BracketRight',221],'\\\\':['Backslash',220]};" +
        "if(m[ch])return [m[ch][0],m[ch][1],ch,false];return null;}" +
        "window.__airkoSendText=function(text,enter){" +
        "var c=cv();if(!c)return false;c.focus();" +
        "for(var i=0;i<text.length;i++){var ch=text[i];" +
        "if(ch==='\\n'||ch==='\\r'){dispatchKey(c,'Enter',13,'Enter',false);continue;}" +
        "var k=codeFor(ch);if(k)dispatchKey(c,k[0],k[1],k[2],k[3]);}" +
        "if(enter)dispatchKey(c,'Enter',13,'Enter',false);return true;};" +
        "})()"

private const val VNC_FIT_SCRIPT = "(function(){" +
    "var H=window.innerHeight,W=window.innerWidth;" +
    "var h=document.documentElement,b=document.body;" +
    "if(h){h.style.height=H+'px';h.style.width=W+'px';}" +
    "if(b){b.style.height=H+'px';b.style.width=W+'px';b.style.minHeight=H+'px';}" +
    "var s=document.getElementById('screen');" +
    "if(s){var tb=document.getElementById('top_bar');" +
    "var top=tb?tb.getBoundingClientRect().height:0;" +
    "var sh=H-top;s.style.height=sh+'px';s.style.width=W+'px';s.style.flex='0 0 auto';" +
    "for(var i=0;i<s.children.length;i++){var c=s.children[i];c.style.height=sh+'px';c.style.width=W+'px';}" +
    "var cv=document.querySelector('canvas');" +
    "if(cv){var cw=cv.width||1280,ch=cv.height||800,sc=W/cw;" +
    "cv.style.width=W+'px';cv.style.height=(ch*sc)+'px';cv.style.maxWidth='100%';}}" +
    "window.dispatchEvent(new Event('resize'));" +
    "})()"


/**
 * 只认回环地址的内嵌浏览器。
 *
 * - JS / DOM storage 打开: code-server 和 JupyterLab 都依赖它们;
 * - 不允许读本地文件: 页面来自本机服务, 没有理由让它能碰 App 沙箱;
 * - 外链转交系统浏览器, 内嵌视图不跟着离开 127.0.0.1。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun DesktopWebView(
    url: String,
    onWebViewReady: (WebView) -> Unit,
    onWebViewReleased: (WebView) -> Unit,
    onLoadingChange: (Boolean) -> Unit,
    onLoadFailed: () -> Unit,
    onExternalUrl: (String) -> Unit,
) {
    val currentOnLoadingChange by rememberUpdatedState(onLoadingChange)
    val currentOnLoadFailed by rememberUpdatedState(onLoadFailed)
    val currentOnExternalUrl by rememberUpdatedState(onExternalUrl)

    // 网页里的 <input type=file>（VS Code 上传文件、Jupyter 上传 notebook）默认没有处理器，
    // 点上传按钮毫无反应；这里桥到系统文件选择器，选完把 Uri 交给 WebView。
    var fileChooserCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val fileChooserLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val callback = fileChooserCallback
        fileChooserCallback = null
        callback?.onReceiveValue(
            WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data),
        )
    }
    val chromeClient = remember(fileChooserLauncher) {
        object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?,
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    type = "*/*"
                }
                return try {
                    fileChooserLauncher.launch(intent)
                    android.util.Log.i("AirKoDesktop", "file chooser launched: " + intent)
                    true
                } catch (e: Exception) {
                    android.util.Log.w("AirKoDesktop", "file chooser launch failed", e)
                    fileChooserCallback = null
                    false
                }
            }
        }
    }

    val client = remember {
        object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url.toString()
                if (WorkspaceDesktopCatalog.isLocalUrl(target)) return false
                currentOnExternalUrl(target)
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                currentOnLoadingChange(true)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                currentOnLoadingChange(false)
                // noVNC 的 vnc_lite.html 没有 viewport meta，WebView 里 html/body 高度会被算成 0，
                // #screen 高度 0 + overflow hidden 会把 canvas 整个裁掉（页面只剩底色）。
                // 用 innerHeight 显式给 html/body/#screen 及其子容器设置像素高度，再触发 resize。
                if (url?.contains("vnc_lite.html") == true) {
                    view?.evaluateJavascript(VNC_KEYBOARD_SCRIPT, null)
                    view?.evaluateJavascript(VNC_FIT_SCRIPT, null)
                    view?.postDelayed({ view.evaluateJavascript(VNC_FIT_SCRIPT, null) }, 1200)
                    view?.postDelayed({ view.evaluateJavascript(VNC_FIT_SCRIPT, null) }, 3500)
                } else if (url?.contains(":8888") == true) {
                    // JupyterLab 的布局宿主 .jp-LabShell 是 absolute + Lumino 写死的 height；
                    // WebView 里 html/body 高度为 0 时 shell 只有 ~217px，页面下半屏是灰的。
                    // 按 innerHeight 撑满 html/body 并强制 shell 高度，再触发 resize。
                    view?.evaluateJavascript(JUPYTER_FIT_SCRIPT, null)
                    view?.postDelayed({ view.evaluateJavascript(JUPYTER_FIT_SCRIPT, null) }, 1200)
                    view?.postDelayed({ view.evaluateJavascript(JUPYTER_FIT_SCRIPT, null) }, 3500)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                super.onReceivedError(view, request, error)
                // 字体/图标之类的子资源失败不该把整页判死, 只有主文档打不开才算失败
                if (request?.isForMainFrame == true) {
                    currentOnLoadingChange(false)
                    currentOnLoadFailed()
                }
            }
        }
    }

    AndroidView(
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                // 不同工作区/桌面都跑在 127.0.0.1:6080 同一 origin 上，但各自的 noVNC 版本可能不同
                // （Alpine 1.5 与 Ubuntu 1.4 的 core/*.js 不兼容）。WebView 的 HTTP 缓存会把上一个
                // 工作区的模块缓存后混用，导致 noVNC 停在 Loading 或 import 报错，这里禁用缓存。
                settings.cacheMode = WebSettings.LOAD_NO_CACHE
                clearCache(true)
                // VS Code / JupyterLab 按桌面视口设计；手机 dpr 高，默认 CSS 视口只有 ~400px，
                // 字体和工具栏巨大且横向溢出。对这两个桌面型 Web UI 用初始缩放换更完整的布局。
                when {
                    url.contains(":8081") -> setInitialScale(75)
                    url.contains(":8888") -> setInitialScale(50)
                }
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                webViewClient = client
                webChromeClient = chromeClient
                loadUrl(url)
            }
        },
        modifier = Modifier.fillMaxSize(),
        update = onWebViewReady,
        onRelease = { view ->
            onWebViewReleased(view)
            view.stopLoading()
            view.loadUrl("about:blank")
            view.removeAllViews()
            view.destroy()
        },
    )
}

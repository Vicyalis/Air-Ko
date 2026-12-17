package me.rerere.rikkahub.ui.components.ui

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.petterp.floatingx.app.appHost
import com.petterp.floatingx.compose.compose
import com.petterp.floatingx.core.FloatingX
import com.petterp.floatingx.core.FxControl
import com.petterp.floatingx.core.animation.FxAnimations
import com.petterp.floatingx.core.layout.FxGravity
import me.rerere.rikkahub.ui.theme.RikkahubTheme

@Composable
fun FloatingWindow(
    tag: String,
    visibility: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val currentContent by rememberUpdatedState(content)
    var window: FxControl? by remember { mutableStateOf(null) }

    LaunchedEffect(window, visibility) {
        val control = window ?: return@LaunchedEffect
        // 页面销毁/重组时 DisposableEffect 可能已 cancel 控件；此时 hide() 会抛
        // IllegalStateException("FxControl 已被 cancel")。悬浮控件只是 TTS 小窗的装饰，
        // 任何展示/隐藏失败都不能让整个 Activity 崩溃。
        runCatching { if (visibility) control.show() else control.hide() }
    }

    DisposableEffect(context, tag) {
        val control = FloatingX.install(tag) {
            appHost(context.applicationContext as Application)
            anchor(FxGravity.BOTTOM_START, dx = 20f, dy = 20f)
            animation(FxAnimations.fade())
            compose {
                RikkahubTheme {
                    currentContent()
                }
            }
        }
        window = control
        runCatching { if (visibility) control.show() else control.hide() }
        onDispose {
            if (window === control) window = null
            runCatching { control.cancel() }
        }
    }
}

package me.rerere.rikkahub.ui.pages.call

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.agentcontrol.AgentControlHub
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.theme.ColorMode
import me.rerere.rikkahub.ui.theme.RikkahubTheme
import me.rerere.tts.provider.TTSManager
import okhttp3.OkHttpClient
import org.koin.android.ext.android.inject
import kotlin.uuid.Uuid

/**
 * Standalone realtime voice / video call screen for one existing conversation.
 *
 * Entry point:
 * ```
 * RealtimeCallActivity.start(context, conversationId, video = false) // 语音通话
 * RealtimeCallActivity.start(context, conversationId, video = true)  // 视频通话
 * ```
 *
 * The screen requests its own microphone (and camera for video) runtime permission, runs the
 * continuous ASR -> chat -> TTS loop in [RealtimeCallSession], renders the local camera preview
 * through Camera1 in [RealtimeCallCamera], and ends the call (releasing everything) on hang-up,
 * back press, or when the activity goes to the background. It is a new, self-contained page; the
 * chat page only needs to call [start].
 */
class RealtimeCallActivity : ComponentActivity() {
    companion object {
        private const val EXTRA_CONVERSATION_ID = "me.rerere.rikkahub.extra.REALTIME_CALL_CONVERSATION_ID"
        private const val EXTRA_VIDEO = "me.rerere.rikkahub.extra.REALTIME_CALL_VIDEO"

        /**
         * Starts a realtime call for [conversationId].
         *
         * @param video true for a video call (attaches the latest camera frame to each spoken
         * user message); false for a voice-only call.
         */
        fun start(context: Context, conversationId: Uuid, video: Boolean) {
            val intent = Intent(context, RealtimeCallActivity::class.java).apply {
                putExtra(EXTRA_CONVERSATION_ID, conversationId.toString())
                putExtra(EXTRA_VIDEO, video)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
        }
    }

    private val chatService: ChatService by inject()
    private val settingsStore: SettingsStore by inject()
    private val ttsManager: TTSManager by inject()
    private val okHttpClient: OkHttpClient by inject()

    private val conversationId: Uuid? by lazy {
        intent.getStringExtra(EXTRA_CONVERSATION_ID)?.let { raw ->
            runCatching { Uuid.parse(raw) }.getOrNull()
        }
    }
    private val video: Boolean by lazy { intent.getBooleanExtra(EXTRA_VIDEO, false) }

    private var permissionDenied by mutableStateOf(false)
    private var callStarted by mutableStateOf(false)

    private var session: RealtimeCallSession? = null
    private var camera: RealtimeCallCamera? = null
    private var ending = false

    private val requiredPermissions: List<String>
        get() = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (video) add(Manifest.permission.CAMERA)
        }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasRequiredPermissions()) {
            permissionDenied = false
            startCall()
        } else {
            permissionDenied = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (conversationId == null) {
            Toast.makeText(this, "无法发起通话：会话参数无效。", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // The call screen is always dark, so keep system bar icons light regardless of app theme.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                endCall()
            }
        })

        setContent {
            RikkahubTheme(colorMode = ColorMode.DARK) {
                when {
                    callStarted -> CallContent()
                    permissionDenied -> RealtimeCallPermissionScreen(
                        video = video,
                        onRequest = { permissionLauncher.launch(requiredPermissions.toTypedArray()) },
                        onOpenSettings = ::openAppSettings,
                        onHangUp = { endCall() },
                    )
                    else -> RealtimeCallPreparingScreen()
                }
            }
        }

        if (hasRequiredPermissions()) {
            startCall()
        } else {
            permissionLauncher.launch(requiredPermissions.toTypedArray())
        }
    }

    override fun onResume() {
        super.onResume()
        // Coming back from system settings after granting the permission resumes the call setup.
        if (!callStarted && !ending && hasRequiredPermissions()) {
            permissionDenied = false
            startCall()
        }
    }

    override fun onStop() {
        super.onStop()
        // A realtime call is intentionally foreground-only: leaving the app hangs up and releases
        // the microphone / camera, avoiding background microphone access without a foreground service.
        if (!isChangingConfigurations && callStarted) {
            endCall()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        camera?.onDisplayChanged()
    }

    override fun onDestroy() {
        if (!ending) endCall(finishActivity = false)
        super.onDestroy()
    }

    @Composable
    private fun CallContent() {
        val currentSession = session
        if (currentSession == null) {
            RealtimeCallPreparingScreen()
            return
        }
        val state by currentSession.state.collectAsStateWithLifecycle()
        val currentCamera = camera
        if (video && currentCamera != null) {
            val cameraState by currentCamera.state.collectAsStateWithLifecycle()
            RealtimeCallScreen(
                state = state,
                video = true,
                camera = currentCamera,
                cameraState = cameraState,
                onToggleMute = { currentSession.toggleMute() },
                onSwitchCamera = { currentCamera.switchCamera() },
                onToggleCamera = { currentCamera.setEnabled(!cameraState.enabled) },
                onRetry = {
                    currentCamera.recover()
                    currentSession.retry()
                },
                onHangUp = { endCall() },
            )
        } else {
            RealtimeCallScreen(
                state = state,
                video = false,
                camera = null,
                cameraState = RealtimeCameraState(enabled = false),
                onToggleMute = { currentSession.toggleMute() },
                onSwitchCamera = {},
                onToggleCamera = {},
                onRetry = { currentSession.retry() },
                onHangUp = { endCall() },
            )
        }
    }

    private fun startCall() {
        if (callStarted || ending) return
        val id = conversationId ?: return
        callStarted = true
        val cam = if (video) RealtimeCallCamera(this).also { camera = it } else null
        val newSession = RealtimeCallSession(
            context = applicationContext,
            conversationId = id,
            video = video,
            chatService = chatService,
            settingsStore = settingsStore,
            ttsManager = ttsManager,
            httpClient = okHttpClient,
            captureFrame = { cam?.captureJpeg() },
            isCameraEnabled = { cam?.state?.value?.enabled == true },
        )
        session = newSession
        newSession.start()
    }

    /**
     * Ends the call and releases microphone / camera / TTS / conversation reference. Safe to call
     * from the back handler, hang-up button, onStop and onDestroy (idempotent).
     */
    private fun endCall(finishActivity: Boolean = true) {
        if (ending) return
        ending = true
        runCatching { session?.end() }
        runCatching { camera?.release() }
        AgentControlHub.setMicrophoneActive(false)
        AgentControlHub.setCameraActive(false)
        conversationId?.let { RealtimeCallRuntime.markEnded(it) }
        if (finishActivity && !isFinishing) finish()
    }

    private fun hasRequiredPermissions(): Boolean = requiredPermissions.all { permission ->
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun openAppSettings() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                )
            )
        }.onFailure {
            Toast.makeText(this, "无法打开系统设置", Toast.LENGTH_SHORT).show()
        }
    }
}

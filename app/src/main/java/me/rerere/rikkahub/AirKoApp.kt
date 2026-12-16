package me.rerere.rikkahub

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.runtime.Composer
import androidx.compose.runtime.tooling.ComposeStackTraceMode
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import me.rerere.rikkahub.data.ai.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.model.ModelPricing
import me.rerere.rikkahub.device.ShizukuSupport
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.security.LegacySshCleanup
import me.rerere.rikkahub.ui.hooks.applySavedAppLanguage
import me.rerere.rikkahub.ui.hooks.withAppLanguage
import java.io.File
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import me.rerere.common.android.appTempFolder
import me.rerere.rikkahub.di.appModule
import me.rerere.rikkahub.di.dataSourceModule
import me.rerere.rikkahub.di.repositoryModule
import me.rerere.rikkahub.di.viewModelModule
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.sync.BackupManager
import me.rerere.rikkahub.data.sync.RestoreFailedException
import me.rerere.rikkahub.device.DeviceControlPrefs
import me.rerere.rikkahub.device.DeviceControlWatchdogService
import me.rerere.rikkahub.device.isDeviceControlAuthorized
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.service.MediaCreationService
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.WebServerService
import me.rerere.rikkahub.service.WorkspaceTerminalService
import me.rerere.rikkahub.utils.CrashHandler
import me.rerere.rikkahub.agentcontrol.AgentControlHub
import me.rerere.rikkahub.proactive.ProactiveService
import me.rerere.rikkahub.usage.UsageLedger
import me.rerere.rikkahub.virtualscreen.VirtualDisplayManager
import me.rerere.rikkahub.utils.DatabaseUtil
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.workspace.WorkspaceManager
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.androidx.workmanager.koin.workManagerFactory
import org.koin.core.context.startKoin

private const val TAG = "AirKoApp"

const val CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID = "chat_completed"
const val CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID = "chat_live_update"
const val WEB_SERVER_NOTIFICATION_CHANNEL_ID = "web_server"
const val MEDIA_CREATION_NOTIFICATION_CHANNEL_ID = "media_creation"
const val MEMORY_DREAM_NOTIFICATION_CHANNEL_ID = "memory_dream"
const val WORKSPACE_TERMINAL_NOTIFICATION_CHANNEL_ID = "workspace_terminal"
const val DEVICE_CONTROL_NOTIFICATION_CHANNEL_ID = "device_control"

class AirKoApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base.withAppLanguage())
    }

    override fun onCreate() {
        super.onCreate()
        // 仅 debug 包开启 WebView 远程调试：桌面/网页排障时可用 chrome://inspect 看控制台
        if (BuildConfig.DEBUG) {
            android.webkit.WebView.setWebContentsDebuggingEnabled(true)
        }
        applySavedAppLanguage(this)
        // 价格表很小，启动时读一次并常驻，聊天/统计里查价就不用碰 IO
        ModelPricing.load(this)
        // Shizuku 支持层只需要一个 application context（绑定 UserService 用）
        ShizukuSupport.init(this)
        // Restore files and settings before eager Koin singletons or workers can access them.
        try {
            val restored = runBlocking(Dispatchers.IO) {
                BackupManager.applyPendingRestore(this@AirKoApp, JsonInstant)
            }
            if (restored) {
                Toast.makeText(this, R.string.backup_page_restore_success, Toast.LENGTH_LONG).show()
            }
        } catch (e: RestoreFailedException) {
            Log.e(TAG, "Backup restore rolled back", e)
            Toast.makeText(this, "备份恢复失败，已保留原数据。请重新导入备份。", Toast.LENGTH_LONG).show()
        }
        startKoin {
            androidLogger()
            androidContext(this@AirKoApp)
            workManagerFactory()
            modules(appModule, viewModelModule, dataSourceModule, repositoryModule)
        }
        // W0: 彻底删除 SSH 远程主机后, 清掉旧版本留在设备上的本地凭据 (prefs + Keystore alias)
        cleanupLegacySshSecrets()
        initRuntimeServices()

        this.createNotificationChannel()

        // set cursor window size to 32MB
        DatabaseUtil.setCursorWindowSize(32 * 1024 * 1024)

        // install crash handler
        CrashHandler.install(this)

        // delete temp files
        deleteTempFiles()

        // cleanup stale tool output files
        cleanupToolOutputs()

        // cleanup workspace temp dirs (proot + rootfs /tmp)
        cleanupWorkspaceTempDirs()

        // check workspace integrity (mark workspaces with missing files as broken after backup restore)
        checkWorkspaceIntegrity()

        // sync upload files to DB
        syncManagedFiles()

        // Extract builtin skills from assets after install/update
        extractBuiltinSkills()

        // Start WebServer if enabled in settings
        startWebServerIfEnabled()

        // 设备控制看门狗：已授权且开关开着才拉起（普通聊天用户不会多一条常驻通知）
        startDeviceControlWatchdogIfEligible()

        // Resume media generations interrupted by the last process death
        resumeMediaCreations()
        resumeMemoryConsolidation()

        // Increment launch count
        incrementLaunchCount()

        // 价格覆盖随设置推给计价引擎
        watchModelPrices()

        // Composer.setDiagnosticStackTraceMode(ComposeStackTraceMode.Auto)
    }

    private fun cleanupLegacySshSecrets() {
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching { LegacySshCleanup.cleanup(this@AirKoApp) }
                .onFailure { Log.w(TAG, "cleanupLegacySshSecrets failed", it) }
        }
    }

    /**
     * W2/W3/W4 runtime wiring: usage ledger, virtual-screen manager, the overlay's force-stop
     * handler, and restart of the opt-in proactive loop when the process/application restarts.
     */
    private fun initRuntimeServices() {
        UsageLedger.init(this)
        VirtualDisplayManager.init(this)
        AgentControlHub.stopAllHandler = {
            get<AppScope>().launch(Dispatchers.IO) {
                runCatching {
                    val chatService = get<ChatService>()
                    val activeIds = chatService.getConversationJobs().first().keys
                    activeIds.forEach { id ->
                        runCatching { chatService.stopGeneration(id) }
                            .onFailure { Log.w(TAG, "force stop generation $id failed", it) }
                    }
                }.onFailure { Log.w(TAG, "force stop all generations failed", it) }
            }
        }
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                val settings = get<SettingsStore>().awaitLoaded()
                if (settings.proactive.enabled) ProactiveService.start(this@AirKoApp)
            }.onFailure { Log.w(TAG, "restart proactive service failed", it) }
        }
    }

    private fun resumeMediaCreations() {
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                get<MediaCreationService>().resumePending()
            }.onFailure {
                Log.e(TAG, "resumeMediaCreations failed", it)
            }
        }
    }

    private fun resumeMemoryConsolidation() {
        // 应用被切走后进程随时可能被冻结，等不到空闲计时结束，这时直接开始整理
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) get<MemoryConsolidationScheduler>().onAppHidden()
            }
        )
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                get<MemoryConsolidationScheduler>().resumePending()
            }.onFailure {
                Log.e(TAG, "resumeMemoryConsolidation failed", it)
            }
        }
    }

    private fun incrementLaunchCount() {
        get<AppScope>().launch {
            runCatching {
                val count = get<SettingsStore>().incrementLaunchCount()
                Log.i(TAG, "incrementLaunchCount: $count")
            }.onFailure {
                Log.e(TAG, "incrementLaunchCount failed", it)
            }
        }
    }

    /**
     * 把「模型价格覆盖」推给 [ModelPricing]。
     *
     * 计价引擎是单例（聊天消息、抽屉、统计页都直接读），设置变化时统一从这一处同步，
     * 改完价格统计立刻用新价重算。
     */
    private fun watchModelPrices() {
        get<AppScope>().launch {
            get<SettingsStore>().settingsFlow
                .map { it.modelPriceOverrides }
                .distinctUntilChanged()
                .collect { ModelPricing.setOverrides(it) }
        }
    }

    private fun cleanupWorkspaceTempDirs() {
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                val manager = get<WorkspaceManager>()
                // 先回收上次运行遗留的 proot 进程，再清理它们的临时目录/socket
                manager.killOrphanedProotProcesses()
                manager.cleanupAllTempDirs()
            }.onFailure {
                Log.e(TAG, "cleanupWorkspaceTempDirs failed", it)
            }
        }
    }

    private fun checkWorkspaceIntegrity() {
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                get<WorkspaceRepository>().checkIntegrity()
            }.onFailure {
                Log.e(TAG, "checkWorkspaceIntegrity failed", it)
            }
        }
    }

    private fun deleteTempFiles() {
        get<AppScope>().launch(Dispatchers.IO) {
            val dir = appTempFolder
            if (dir.exists()) {
                dir.deleteRecursively()
            }
        }
    }

    private fun cleanupToolOutputs() {
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                val dir = File(filesDir, FileFolders.TOOL_OUTPUTS)
                if (dir.exists()) {
                    dir.deleteRecursively()
                }
            }
        }
    }

    private fun extractBuiltinSkills() {
        get<AppScope>().launch(Dispatchers.IO) {
            get<SkillManager>().ensureBuiltinSkillsExtracted()
        }
    }

    private fun syncManagedFiles() {
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                get<FilesManager>().syncFolder()
            }.onFailure {
                Log.e(TAG, "syncManagedFiles failed", it)
            }
        }
    }

    private fun startWebServerIfEnabled() {
        get<AppScope>().launch {
            runCatching {
                delay(500)
                val settings = get<SettingsStore>().awaitLoaded()
                if (settings.webServerEnabled) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            this@AirKoApp,
                            android.Manifest.permission.POST_NOTIFICATIONS
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        Log.w(TAG, "startWebServerIfEnabled: notification permission not granted, skipping")
                        return@launch
                    }
                    if (Build.VERSION.SDK_INT >= 37 &&
                        !settings.webServerLocalhostOnly &&
                        ContextCompat.checkSelfPermission(
                            this@AirKoApp,
                            android.Manifest.permission.ACCESS_LOCAL_NETWORK
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        Log.w(TAG, "startWebServerIfEnabled: local network permission not granted, skipping")
                        return@launch
                    }
                    val intent = Intent(this@AirKoApp, WebServerService::class.java).apply {
                        action = WebServerService.ACTION_START
                        putExtra(WebServerService.EXTRA_PORT, settings.webServerPort)
                        putExtra(WebServerService.EXTRA_LOCALHOST_ONLY, settings.webServerLocalhostOnly)
                    }
                    startForegroundService(intent)
                }
            }.onFailure {
                Log.e(TAG, "startWebServerIfEnabled failed", it)
            }
        }
    }

    private fun startDeviceControlWatchdogIfEligible() {
        get<AppScope>().launch {
            runCatching {
                delay(1_000)
                if (this@AirKoApp.isDeviceControlAuthorized() &&
                    DeviceControlPrefs.watchdogEnabled(this@AirKoApp) &&
                    !DeviceControlPrefs.userStopped(this@AirKoApp)
                ) {
                    DeviceControlWatchdogService.ensure(this@AirKoApp)
                }
            }.onFailure {
                Log.e(TAG, "startDeviceControlWatchdogIfEligible failed", it)
            }
        }
    }

    private fun createNotificationChannel() {
        val notificationManager = NotificationManagerCompat.from(this)
        val chatCompletedChannel = NotificationChannelCompat
            .Builder(
                CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID,
                NotificationManagerCompat.IMPORTANCE_HIGH
            )
            .setName(getString(R.string.notification_channel_chat_completed))
            .setVibrationEnabled(true)
            .build()
        notificationManager.createNotificationChannel(chatCompletedChannel)

        val chatLiveUpdateChannel = NotificationChannelCompat
            .Builder(
                CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID,
                NotificationManagerCompat.IMPORTANCE_LOW
            )
            .setName(getString(R.string.notification_channel_chat_live_update))
            .setVibrationEnabled(false)
            .build()
        notificationManager.createNotificationChannel(chatLiveUpdateChannel)

        val webServerChannel = NotificationChannelCompat
            .Builder(WEB_SERVER_NOTIFICATION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.notification_channel_web_server))
            .setVibrationEnabled(false)
            .setShowBadge(false)
            .build()
        notificationManager.createNotificationChannel(webServerChannel)

        val mediaCreationChannel = NotificationChannelCompat
            .Builder(MEDIA_CREATION_NOTIFICATION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName(getString(R.string.media_creation_title))
            .build()
        notificationManager.createNotificationChannel(mediaCreationChannel)

        val memoryDreamChannel = NotificationChannelCompat
            .Builder(MEMORY_DREAM_NOTIFICATION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.memory_dream_title))
            .setVibrationEnabled(false)
            .setShowBadge(false)
            .build()
        notificationManager.createNotificationChannel(memoryDreamChannel)

        val workspaceTerminalChannel = NotificationChannelCompat
            .Builder(WORKSPACE_TERMINAL_NOTIFICATION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.notification_channel_workspace_terminal))
            .setVibrationEnabled(false)
            .setShowBadge(false)
            .build()
        notificationManager.createNotificationChannel(workspaceTerminalChannel)

        val deviceControlChannel = NotificationChannelCompat
            .Builder(DEVICE_CONTROL_NOTIFICATION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.notification_channel_device_control))
            .setVibrationEnabled(false)
            .setShowBadge(false)
            .build()
        notificationManager.createNotificationChannel(deviceControlChannel)
    }

    override fun onTerminate() {
        super.onTerminate()
        get<AppScope>().cancel()
        stopService(Intent(this, WebServerService::class.java))
        stopService(Intent(this, WorkspaceTerminalService::class.java))
    }
}

class AppScope : CoroutineScope by CoroutineScope(
    SupervisorJob()
        + Dispatchers.Main
        + CoroutineName("AppScope")
        + CoroutineExceptionHandler { _, e ->
        Log.e(TAG, "AppScope exception", e)
    }
)

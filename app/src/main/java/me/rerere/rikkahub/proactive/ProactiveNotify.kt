package me.rerere.rikkahub.proactive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.IconCompat
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.data.model.Assistant
import kotlin.uuid.Uuid

/**
 * 主动通知：与 Air-Ko 的 Agent 控制通知（系统流体云 Live Update、虚拟屏/强制打断）完全分开。
 *
 * - 每个助手有独立通知渠道："<助手名> · 主动提醒"，标题为助手名，large icon 为助手头像；
 * - 每条主动消息先创建/写入一个**新对话**，再发通知；点击通知直接用该新对话 id 打开，
 *   不会再去猜 "lastConversationId"（旧实现点开有时找不到会话的根因）；
 * - 通知按新对话 id 作 tag，多条主动通知互不覆盖，每条都能打开自己对应的新对话。
 */
object ProactiveNotify {
    private const val TAG = "AirKoProactive"

    const val NOTIFICATION_ID = 2022
    const val SERVICE_NOTIFICATION_ID = 2021
    private const val LEGACY_MESSAGE_CHANNEL = "proactive_messages"
    private const val LEGACY_SERVICE_CHANNEL = "proactive_service"

    fun channelId(assistant: Assistant): String =
        "assistant_proactive_" + assistant.id.toString().replace("-", "").take(12)

    /** 常驻前台服务通知单独用低优先级渠道，避免与"主动消息"平级、聚成 Air-Ko 一组。 */
    private fun serviceChannelId(assistant: Assistant): String =
        "assistant_proactive_service_" + assistant.id.toString().replace("-", "").take(12)

    private fun assistantName(assistant: Assistant): String = assistant.name.trim().ifEmpty { "助手" }

    fun ensureChannel(context: Context, assistant: Assistant): String {
        val nm = context.getSystemService(NotificationManager::class.java)
        val id = channelId(assistant)
        if (nm.getNotificationChannel(id) == null) {
            nm.createNotificationChannel(
                NotificationChannel(id, "${assistantName(assistant)} · 主动提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "${assistantName(assistant)} 主动发来的消息与提醒（独立于 Air-Ko 的控制通知）"
                    setShowBadge(true)
                }
            )
        }
        // 清掉旧版挂在 Air-Ko 名下、可能已无法正确打开对话的通知与渠道（升级后只做一次，无害）。
        runCatching {
            if (nm.getNotificationChannel(LEGACY_MESSAGE_CHANNEL) != null) nm.deleteNotificationChannel(LEGACY_MESSAGE_CHANNEL)
            if (nm.getNotificationChannel(LEGACY_SERVICE_CHANNEL) != null) nm.deleteNotificationChannel(LEGACY_SERVICE_CHANNEL)
        }
        return id
    }

    private fun ensureServiceChannel(context: Context, assistant: Assistant): String {
        val nm = context.getSystemService(NotificationManager::class.java)
        val id = serviceChannelId(assistant)
        if (nm.getNotificationChannel(id) == null) {
            nm.createNotificationChannel(
                NotificationChannel(id, "${assistantName(assistant)} · 主动提醒后台", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "保持主动助手后台检查的常驻服务通知（可静默收纳）"
                    setShowBadge(false)
                }
            )
        }
        return id
    }

    /** 主动助手的常驻前台服务通知：同样用助手名字/头像，不显示成 "Air-Ko 主动助手"。 */
    fun buildServiceNotification(context: Context, assistant: Assistant, avatar: Bitmap?): Notification {
        // 先确保消息渠道（默认优先级）存在，再单独创建低优先级服务渠道。
        ensureChannel(context, assistant)
        val channel = ensureServiceChannel(context, assistant)
        return NotificationCompat.Builder(context, channel)
            .setSmallIcon(smallIcon(context, avatar))
            .setLargeIcon(avatar)
            .setContentTitle(assistantName(assistant))
            .setContentText("主动提醒已开启 · 只在需要时发消息")
            .setSubText("主动提醒")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppPendingIntent(context, 2099))
            .addExtras(Bundle().apply { putBoolean("oplus_smallicon_use_app_icon", false) })
            .build()
    }

    /**
     * 发布一条主动消息通知。conversationId 是新对话的真实 id（保存失败时为 null，此时点开只打开
     * App 首页，不会带着不存在的会话 id 去 ChatPage）。
     */
    suspend fun post(
        context: Context,
        assistant: Assistant,
        message: String,
        conversationId: Uuid?,
        force: Boolean = false,
    ) {
        val avatar = AssistantAvatarLoader.load(context, assistant)
        val channel = ensureChannel(context, assistant)
        val name = assistantName(assistant)
        val open = Intent(context, RouteActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (conversationId != null) {
                // data 让每条通知的 PendingIntent 都不同，避免旧通知的 extras 被 FLAG_UPDATE_CURRENT 覆盖。
                data = Uri.parse("airko://proactive/${conversationId}")
                putExtra("conversationId", conversationId.toString())
                putExtra("proactive_message", message)
            }
        }
        val requestCode = 2022 + ((conversationId?.hashCode() ?: message.hashCode()) and 0x7fff)
        val pi = PendingIntent.getActivity(
            context,
            requestCode,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = message.trim()
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(smallIcon(context, avatar))
            .setLargeIcon(avatar)
            .setContentTitle(name)
            .setContentText(text)
            .setSubText("主动提醒")
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setOnlyAlertOnce(false)
            .addAction(0, "回复", pi)
            .addExtras(Bundle().apply { putBoolean("oplus_smallicon_use_app_icon", false) })
        val notification = builder.build()
        runCatching {
            // tag = 对话 id：多条主动通知互不覆盖，每条都能打开自己对应的新对话。
            NotificationManagerCompat.from(context).notify(
                conversationId?.toString() ?: "proactive-${System.currentTimeMillis()}",
                NOTIFICATION_ID,
                notification,
            )
            if (force) Log.i(TAG, "manual proactive notification posted (conversation=$conversationId)")
        }.onFailure { Log.w(TAG, "post proactive notification failed", it) }
    }

    fun cancel(context: Context, conversationId: Uuid?) {
        runCatching {
            if (conversationId != null) {
                NotificationManagerCompat.from(context).cancel(conversationId.toString(), NOTIFICATION_ID)
            }
        }
    }

    private fun openAppPendingIntent(context: Context, requestCode: Int): PendingIntent {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, RouteActivity::class.java)
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, requestCode, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /**
     * ColorOS 会优先用通知的 smallIcon 作为通知左/状态栏图标（并支持位图图标）。用助手头像生成
     * 96px 的 smallIcon，使通知栏里不再出现 "Air-Ko" 的 Air 图标，而是与助手一致的头像；
     * 如果某系统只把位图小图标当作 alpha 蒙版，largeIcon 仍然是同一头像。
     */
    private fun smallIcon(context: Context, avatar: Bitmap?): IconCompat {
        if (avatar == null) return IconCompat.createWithResource(context, R.drawable.ic_stat_airko)
        val size = 96
        val small = if (avatar.width == size && avatar.height == size) avatar else Bitmap.createScaledBitmap(avatar, size, size, true)
        return IconCompat.createWithBitmap(small)
    }
}

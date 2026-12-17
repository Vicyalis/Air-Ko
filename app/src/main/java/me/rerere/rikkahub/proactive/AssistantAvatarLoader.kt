package me.rerere.rikkahub.proactive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.min

/**
 * 主动通知需要显示"助手的头像"——而不仅是一个静态 App 图标。这里脱离 Compose 加载
 * [Avatar.Image]（本地/远程）或 [Avatar.Emoji]，失败时按与聊天页一致的名字哈希渐变生成
 * 一个带首字的圆形头像；任何异常都不会阻塞通知（最终一定返回一个可用 Bitmap）。
 */
object AssistantAvatarLoader {
    private const val TAG = "AirKoProactive"
    private const val SIZE = 256
    private const val MAX_DOWNLOAD_BYTES = 2 * 1024 * 1024

    suspend fun load(context: Context, assistant: Assistant): Bitmap {
        val decoded = withContext(Dispatchers.IO) {
            withTimeoutOrNull(1800) {
                runCatching { decode(context, assistant.avatar) }
                    .onFailure { Log.w(TAG, "avatar decode failed; using generated avatar", it) }
                    .getOrNull()
            }
        }
        return decoded?.let { circle(it) } ?: generated(assistant.name)
    }

    private fun decode(context: Context, avatar: Avatar): Bitmap? = when (avatar) {
        is Avatar.Image -> decodeImageUrl(context, avatar.url.trim())
        is Avatar.Emoji -> drawTextAvatar(avatar.content.ifBlank { "AI" }, generatedColors("emoji"))
        Avatar.Dummy -> null
    }

    private fun decodeImageUrl(context: Context, url: String): Bitmap? {
        if (url.isEmpty()) return null
        if (url.startsWith("http://") || url.startsWith("https://")) {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 1500
            connection.readTimeout = 1500
            connection.instanceFollowRedirects = true
            return try {
                connection.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (out.size() > MAX_DOWNLOAD_BYTES) return null
                    }
                    BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
                }
            } finally {
                connection.disconnect()
            }
        }
        if (url.startsWith("data:image")) {
            val comma = url.indexOf(',')
            if (comma < 0) return null
            val payload = url.substring(comma + 1)
            val bytes = android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
        val stream: java.io.InputStream? = when {
            url.startsWith("content://") || url.startsWith("file://") || url.startsWith("android.resource://") ->
                context.contentResolver.openInputStream(Uri.parse(url))
            else -> {
                val candidate = File(url).takeIf { it.isFile } ?: File(context.filesDir, url).takeIf { it.isFile }
                candidate?.inputStream()
            }
        }
        return stream?.use { BitmapFactory.decodeStream(it) } ?: runCatching {
            context.contentResolver.openInputStream(Uri.parse(url))?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }

    private fun generated(name: String): Bitmap = drawTextAvatar(
        name.trim().ifEmpty { "AI" }.let { it.substring(0, it.offsetByCodePoints(0, 1)) },
        generatedColors(name.ifBlank { "AI" }),
    )

    private fun generatedColors(name: String): Pair<Int, Int> {
        val bytes = MessageDigest.getInstance("SHA-1").digest(name.toByteArray(Charsets.UTF_8))
        val sum = bytes.fold(0) { acc, b -> acc + (b.toInt() and 0xFF) }
        val hue = (sum % 360).toFloat()
        return Pair(hslToColor(hue, 0.65f, 0.55f), hslToColor((hue + 120f) % 360f, 0.65f, 0.55f))
    }

    private fun hslToColor(h: Float, s: Float, l: Float): Int {
        val c = (1f - abs(2f * l - 1f)) * s
        val hPrime = h / 60f
        val x = c * (1f - abs(hPrime % 2f - 1f))
        val (r1, g1, b1) = when {
            hPrime < 1f -> Triple(c, x, 0f)
            hPrime < 2f -> Triple(x, c, 0f)
            hPrime < 3f -> Triple(0f, c, x)
            hPrime < 4f -> Triple(0f, x, c)
            hPrime < 5f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val m = l - c / 2f
        return Color.rgb(
            ((r1 + m) * 255f).toInt().coerceIn(0, 255),
            ((g1 + m) * 255f).toInt().coerceIn(0, 255),
            ((b1 + m) * 255f).toInt().coerceIn(0, 255),
        )
    }

    private fun drawTextAvatar(text: String, colors: Pair<Int, Int>): Bitmap {
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, SIZE.toFloat(), SIZE.toFloat(),
                colors.first, colors.second, Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(SIZE / 2f, SIZE / 2f, SIZE / 2f, bg)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = if (text.codePointCount(0, text.length) <= 2) SIZE * 0.43f else SIZE * 0.22f
        }
        val metrics = paint.fontMetrics
        val baseline = SIZE / 2f - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(text, SIZE / 2f, baseline, paint)
        return out
    }

    private fun circle(source: Bitmap): Bitmap {
        val outSize = min(SIZE, 256).coerceAtLeast(64)
        val side = min(source.width, source.height).coerceAtLeast(1)
        val out = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val clip = Path().apply { addCircle(outSize / 2f, outSize / 2f, outSize / 2f, Path.Direction.CW) }
        canvas.clipPath(clip)
        val src = Rect(
            (source.width - side) / 2,
            (source.height - side) / 2,
            (source.width - side) / 2 + side,
            (source.height - side) / 2 + side,
        )
        canvas.drawBitmap(source, src, Rect(0, 0, outSize, outSize), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }
}

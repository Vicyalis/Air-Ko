package me.rerere.rikkahub.ui.pages.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import me.rerere.asr.ASRController
import me.rerere.asr.ASRProviderSetting
import me.rerere.asr.providers.DashScopeASRController
import me.rerere.asr.providers.OpenAIRealtimeASRController
import me.rerere.asr.providers.VolcengineASRController
import okhttp3.OkHttpClient

/**
 * Builds the same streaming (server-VAD) ASR controllers the existing voice mode uses.
 *
 * The speech module's controllers are single-utterance state machines, so a realtime call creates
 * one controller per spoken turn and disposes it as soon as the final transcript arrives. Audio
 * still streams to the provider while the user speaks (partial transcripts are shown live); only
 * the WebSocket handshake is repeated per turn. Reusing one socket across turns would need the
 * single-turn `ASRVoiceTurn` handling in the speech module to change, which is outside this task.
 */
internal object RealtimeAsrFactory {
    /** Returns a user-facing reason when [provider] cannot drive a realtime call. */
    fun validate(provider: ASRProviderSetting?): String? {
        if (provider == null) {
            return "尚未配置语音识别（ASR）。请先在设置中选择 OpenAI Realtime、DashScope 或火山引擎 ASR，并填写 API Key。"
        }
        if (!provider.supportsServerVadVoiceMode) {
            return "当前语音识别服务不支持实时通话，请改用 OpenAI Realtime、DashScope 或火山引擎 ASR。"
        }
        val apiKey = when (provider) {
            is ASRProviderSetting.OpenAIRealtime -> provider.apiKey
            is ASRProviderSetting.DashScope -> provider.apiKey
            is ASRProviderSetting.Volcengine -> provider.apiKey
            else -> ""
        }
        if (apiKey.isBlank()) {
            return "语音识别（ASR）的 API Key 尚未填写，请先在设置中补全。"
        }
        return null
    }

    fun create(context: Context, client: OkHttpClient, provider: ASRProviderSetting): ASRController {
        validate(provider)?.let { error(it) }
        val delegate = when (provider) {
            is ASRProviderSetting.OpenAIRealtime -> OpenAIRealtimeASRController(context, client, provider)
            is ASRProviderSetting.DashScope -> DashScopeASRController(context, client, provider)
            is ASRProviderSetting.Volcengine -> VolcengineASRController(context, client, provider)
            else -> error("Unsupported ASR provider for a realtime call")
        }
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
        return object : ASRController by delegate {
            override fun start(onTranscriptChange: (String) -> Unit) {
                check(audioManager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    "无法获取麦克风音频焦点，请关闭其他正在使用麦克风或音频的应用后重试。"
                }
                delegate.start(onTranscriptChange)
            }

            override fun dispose() {
                try {
                    delegate.dispose()
                } finally {
                    audioManager.abandonAudioFocusRequest(focus)
                }
            }
        }
    }
}

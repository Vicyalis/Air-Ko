package me.rerere.ai.provider.providers.openai

import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.Modality

/**
 * ChatGPT / Codex 账号模式下可选的模型预设。
 *
 * 来源：openai/codex main 的 `codex-rs/models-manager/models.json`（2026-12-17 查阅，Codex CLI
 * 版本目录 rust-v0.178.0）。只收录 `visibility=list`、`supported_in_api=true` 的条目，顺序按
 * catalog 的 priority 排列。
 *
 * 注意：
 * - 实际能否使用由 ChatGPT 套餐、账号所属 workspace 与 OpenAI 后端决定；部分模型有
 *   `minimal_client_version` 要求（例如 gpt-6.3-astra 要求 0.177.0+），未登录真实账号无法验证；
 * - 模型 id 可能随 OpenAI 调整而变化，因此 UI 始终允许手动填写任意 model id。
 */
object OpenAICodexModels {
    data class Preset(
        val modelId: String,
        val displayName: String,
        val contextLength: Int = 272_000,
    )

    val presets: List<Preset> = listOf(
        Preset("gpt-6.3-astra", "GPT-6.3-Astra"),
        Preset("gpt-6.2-sol", "GPT-6.2-Sol", contextLength = 500_000),
        Preset("gpt-6.2-astra", "GPT-6.2-Astra"),
        Preset("gpt-6.1-terra", "GPT-6.1-Terra", contextLength = 500_000),
        Preset("gpt-6.1-sol", "GPT-6.1-Sol", contextLength = 500_000),
        Preset("gpt-6-astra", "GPT-6-Astra"),
        Preset("gpt-6-sol", "GPT-6-Sol"),
        Preset("gpt-6-luna", "GPT-6-Luna"),
        Preset("gpt-5.6-sol", "GPT-5.6-Sol"),
        Preset("gpt-5.6-terra", "GPT-5.6-Terra"),
        Preset("gpt-5.6-luna", "GPT-5.6-Luna"),
        Preset("gpt-5.5", "GPT-5.5"),
    )

    val presetIds: List<String> get() = presets.map { it.modelId }

    /** 构造可直接加入 provider 的 [Model]；每次生成新的 model id，避免与既有模型冲突。 */
    fun presetModels(): List<Model> = presets.map { preset ->
        Model(
            modelId = preset.modelId,
            displayName = preset.displayName,
            type = me.rerere.ai.provider.ModelType.CHAT,
            inputModalities = listOf(Modality.TEXT, Modality.IMAGE),
            outputModalities = listOf(Modality.TEXT),
            abilities = listOf(ModelAbility.TOOL, ModelAbility.REASONING),
            tools = emptySet(),
            contextLength = preset.contextLength,
        )
    }

    /**
     * 把 Codex 预设合并进现有模型列表：保留已有模型（含用户编辑），只追加缺失的 modelId。
     * 返回新列表，不修改入参。
     */
    fun mergeInto(existing: List<Model>): List<Model> {
        val existingIds = existing.mapTo(HashSet()) { it.modelId }
        return existing + presetModels().filter { it.modelId !in existingIds }
    }
}

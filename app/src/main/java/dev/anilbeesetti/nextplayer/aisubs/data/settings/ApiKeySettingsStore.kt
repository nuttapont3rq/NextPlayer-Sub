package dev.anilbeesetti.nextplayer.aisubs.data.settings

import android.content.Context
import dev.anilbeesetti.nextplayer.feature.player.ai.AI_CONTEXT_PRESETS
import dev.anilbeesetti.nextplayer.feature.player.ai.DEFAULT_AI_PROMPT
import dev.anilbeesetti.nextplayer.feature.player.ai.DEFAULT_GROQ_MODEL

data class FallbackConfig(val apiKeys: List<String>, val endpointUrl: String, val modelId: String)

class ApiKeySettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences(
        "subx_ai_settings",
        Context.MODE_PRIVATE,
    )

    fun getRawGroqKeysText(): String = prefs.getString(
        "groq_keys",
        null,
    )?.takeIf { it.isNotBlank() } ?: ""

    fun getRawFallbackKeysText(): String = prefs.getString(
        "fallback_keys",
        null,
    )?.takeIf { it.isNotBlank() } ?: ""

    fun getGroqModel(): String = prefs.getString(
        "groq_model",
        null,
    )?.takeIf { it.isNotBlank() } ?: DEFAULT_GROQ_MODEL

    fun getRawCustomPrompt(): String = prefs.getString(
        "custom_prompt",
        null,
    ) ?: ""

    /** Extra instructions appended to every preset (always-editable field in the UI). */
    fun getExtraPrompt(): String = prefs.getString(
        "extra_prompt",
        null,
    ) ?: ""

    fun getContextPreset(): String = prefs.getString(
        "context_preset",
        null,
    ) ?: "GENERAL_MEDIA"

    fun getGlossaryText(): String = prefs.getString(
        "glossary",
        null,
    ) ?: ""

    /** Final instruction sent to the model: preset (or custom prompt) + forced glossary. */
    fun getCustomPrompt(): String {
        val preset = getContextPreset()
        val base = if (preset == "CUSTOM") {
            getRawCustomPrompt().takeIf { it.isNotBlank() } ?: DEFAULT_AI_PROMPT
        } else {
            AI_CONTEXT_PRESETS[preset]?.second ?: DEFAULT_AI_PROMPT
        }
        val pairs = getGlossaryText().lines()
            .mapNotNull { line ->
                val i = line.indexOf('=')
                if (i <= 0) {
                    null
                } else {
                    line.substring(
                        0,
                        i,
                    ).trim() to line.substring(i + 1).trim()
                }
            }
            .filter { it.first.isNotEmpty() && it.second.isNotEmpty() }
        val withExtra =
            getExtraPrompt().takeIf { it.isNotBlank() }?.let { base + "\n" + it } ?: base
        return if (pairs.isEmpty()) {
            withExtra
        } else {
            withExtra + "\nGlossary - always translate these terms exactly as given:\n" +
                pairs.joinToString("\n") { "${it.first} -> ${it.second}" }
        }
    }

    fun getFallbackModel(): String = prefs.getString(
        "fallback_model",
        null,
    )?.takeIf { it.isNotBlank() }
        ?: "qwen/qwen-2.5-72b-instruct"

    fun getFallbackEndpoint(): String = prefs.getString(
        "fallback_url",
        null,
    )?.takeIf { it.isNotBlank() }
        ?: "https://openrouter.ai/api/v1/chat/completions"

    fun getParsedGroqKeys(): List<String> = parseKeyList(getRawGroqKeysText())

    fun getFallbackConfig(): FallbackConfig = FallbackConfig(
        apiKeys = parseKeyList(getRawFallbackKeysText()),
        endpointUrl = getFallbackEndpoint(),
        modelId = getFallbackModel(),
    )

    fun saveSettings(
        groqKeysRaw: String,
        groqModel: String,
        fallbackKeysRaw: String,
        fallbackModel: String,
        fallbackUrl: String,
        customPrompt: String,
        contextPreset: String,
        glossary: String,
        extraPrompt: String,
    ) {
        prefs.edit()
            .putString(
                "groq_keys",
                groqKeysRaw.trim(),
            )
            .putString(
                "groq_model",
                groqModel.trim(),
            )
            .putString(
                "custom_prompt",
                customPrompt.trim(),
            )
            .putString(
                "context_preset",
                contextPreset,
            )
            .putString(
                "glossary",
                glossary.trim(),
            )
            .putString(
                "extra_prompt",
                extraPrompt.trim(),
            )
            .putString(
                "fallback_keys",
                fallbackKeysRaw.trim(),
            )
            .putString(
                "fallback_model",
                fallbackModel.trim(),
            )
            .putString(
                "fallback_url",
                fallbackUrl.trim(),
            )
            .apply()
    }

    private fun parseKeyList(raw: String): List<String> = raw.split(
        ',',
        '\n',
        '\r',
        ';',
        ' ',
    )
        .map { it.trim() }
        .filter { it.length >= 12 }
        .distinct()
}

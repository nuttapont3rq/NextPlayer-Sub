package dev.anilbeesetti.nextplayer.feature.player.ai

import android.net.Uri
import kotlinx.coroutines.flow.StateFlow

/** One AI-generated subtitle line (source language + optional Thai translation). */
data class AiCue(
    val startMs: Long,
    val endMs: Long,
    val sourceText: String,
    val translatedText: String?,
)

/** API keys, model names and the translation prompt. Stored by the engine in :app. */
data class AiKeySettings(
    val groqKeys: String,
    val groqModel: String,
    val fallbackKeys: String,
    val fallbackModel: String,
    val fallbackUrl: String,
    val customPrompt: String,
    /** One of [AI_CONTEXT_PRESETS] keys; CUSTOM uses [customPrompt]. */
    val contextPreset: String = "GENERAL_MEDIA",
    /** One pair per line: `source=translation`. Forced into the translation prompt. */
    val glossary: String = "",
    /** Always-on instructions added on top of the selected preset. */
    val extraPrompt: String = "",
)

/** How the AI subtitle is drawn on screen. Changes apply immediately. */
data class AiDisplaySettings(
    val showSource: Boolean = true,
    val showTranslated: Boolean = true,
    val sourceSizeSp: Float = 14f,
    val translatedSizeSp: Float = 18f,
    val backgroundAlpha: Float = 0.55f,
    val bottomPaddingDp: Float = 48f,
    /** Positive = show the AI subtitle later; negative = earlier. */
    val delayMs: Long = 0L,
    val bold: Boolean = false,
    /** true = original (CJK) line on top, Thai below; false = Thai on top. */
    val sourceOnTop: Boolean = false,
    /** true = outline + shadow text (no box); false = background box. */
    val outlineMode: Boolean = false,
)

/**
 * Default translation instruction. The engine always appends the JSON-format rules after it, so a
 * custom prompt only needs to describe tone/style (e.g. "casual spoken Thai, keep names in kana").
 */
const val DEFAULT_AI_PROMPT: String =
    "Translate each CJK subtitle JSON value into natural spoken Thai accurately " +
        "without omitting or censoring dialogue."

/** Translation style presets (label shown in the UI -> instruction sent to the model). */
val AI_CONTEXT_PRESETS: Map<String, Pair<String, String>> = linkedMapOf(
    "GENERAL_MEDIA" to ("ภาพยนตร์/ซีรีส์ทั่วไป" to DEFAULT_AI_PROMPT),
    "ANIME_SLANG" to (
        "อนิเมะ" to
            "Translate each subtitle JSON value into lively, casual Thai " +
            "suited to anime dialogue. " +
            "Keep honorifics and character names natural; do not omit or censor dialogue."
        ),
    "TECHNICAL_DOCUMENTARY" to (
        "สารคดี/ไอที" to
            "Translate each subtitle JSON value into precise, neutral Thai " +
            "suited to documentaries " +
            "and technical talks. Keep technical terms and proper nouns accurate."
        ),
    "NATURAL_SPOKEN" to (
        "ภาษาพูดธรรมชาติ" to
            "Translate each subtitle JSON value into natural, colloquial spoken Thai, " +
            "faithful to tone and intent, without omitting or censoring dialogue."
        ),
    "CUSTOM" to ("Custom prompt" to ""),
)

const val DEFAULT_GROQ_MODEL: String = "qwen/qwen3.8-27b"

/**
 * Bridge between the player UI (this module) and the AI subtitle engine (lives in :app, because it
 * needs the sherpa-onnx AAR). All calls come from the main thread; implementations must not touch
 * the Player themselves.
 */
interface AiSubtitleProvider {
    val cues: StateFlow<List<AiCue>>
    val status: StateFlow<String>
    val enabled: StateFlow<Boolean>
    val display: StateFlow<AiDisplaySettings>

    fun setEnabled(value: Boolean)

    fun updateDisplay(value: AiDisplaySettings)

    /** Called when the playing video changes (null = nothing playing). */
    fun onMediaChanged(uri: Uri?)

    /** Called when the user jumps to another position. */
    fun onSeek(positionMs: Long)

    /** Called ~10x/second with the current playback position (main thread). */
    fun onPosition(positionMs: Long)

    /** Drops cached subtitles of the current video and transcribes/translates it again. */
    fun retranslate()

    /**
     * Adds the current video to the background queue (whole file, keeps running after leaving the
     * player).
     */
    fun enqueueCurrentInBackground()

    /** Tries a one-line translation with the saved keys; returns a multi-line report. */
    suspend fun testConnection(): String

    fun loadSettings(): AiKeySettings

    fun saveSettings(settings: AiKeySettings)

    /**
     * Whether the user agreed that recognized subtitle text (the spoken dialogue of the video) may
     * be sent to the cloud translation providers configured in [loadSettings]. The engine refuses to
     * start until this is true, so a fresh install never uploads content silently.
     */
    val networkConsent: StateFlow<Boolean>

    /** Records the user's agreement and starts the engine if it was already switched on. */
    fun grantNetworkConsent()
}

/** Set once from Application.onCreate; stays null if the AI engine is not installed. */
object AiSubtitleHook {
    @Volatile
    var provider: AiSubtitleProvider? = null
}

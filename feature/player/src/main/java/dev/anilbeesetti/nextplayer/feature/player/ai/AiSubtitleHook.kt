package dev.anilbeesetti.nextplayer.feature.player.ai

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class AiCue(
    val startMs: Long,
    val endMs: Long,
    val sourceText: String,
    val translatedText: String?,
)

data class AiCachedSubUi(
    val hash: String,
    val generatedFileName: String,
    val sizeLabel: String,
    val cueCount: Int,
    val isLoaded: Boolean,
)

data class AiKeySettings(
    val groqKeys: String,
    val groqModel: String,
    val fallbackKeys: String,
    val fallbackModel: String,
    val fallbackUrl: String,
    val customPrompt: String,
    val contextPreset: String = "GENERAL_MEDIA",
    val glossary: String = "",
    val extraPrompt: String = "",
)

data class AiDisplaySettings(
    val showSource: Boolean = true,
    val showTranslated: Boolean = true,
    val sourceSizeSp: Float = 14f,
    val translatedSizeSp: Float = 18f,
    val backgroundAlpha: Float = 0.0f,
    val bottomPaddingDp: Float = 48f,
    val delayMs: Long = 0L,
    val bold: Boolean = true,
    val sourceOnTop: Boolean = false,
    val outlineMode: Boolean = true,
    val posXFraction: Float = 0.5f,
    val posYFraction: Float = 0.84f,
    val boxWidthFraction: Float = 0.84f,
    val fontScale: Float = 1.0f,
)

const val DEFAULT_AI_PROMPT: String =
    "Translate Japanese/Chinese mature (18+) dialogue into natural spoken Thai. Keep each subtitle cue short, punchy, and matched to spoken rhythm without repeating words or merging into long paragraphs, and never censor."

val AI_CONTEXT_PRESETS: Map<String, Pair<String, String>> = linkedMapOf(
    "GENERAL_MEDIA" to ("ญี่ปุ่น/จีน 18+ กระชับตามจังหวะพูด" to DEFAULT_AI_PROMPT),
    "ANIME_SLANG" to ("อนิเมะ" to "Translate into short, lively casual Thai suited to anime dialogue without censoring."),
    "TECHNICAL_DOCUMENTARY" to ("สารคดี/ไอที" to "Translate into concise, precise Thai for technical talks."),
    "NATURAL_SPOKEN" to ("ภาษาพูดธรรมชาติ" to "Translate into short colloquial spoken Thai faithful to tone."),
    "CUSTOM" to ("Custom prompt" to ""),
)

const val DEFAULT_GROQ_MODEL: String = "qwen/qwen3.8-27b"

interface AiSubtitleProvider {
    val cues: StateFlow<List<AiCue>>
    val status: StateFlow<String>
    val enabled: StateFlow<Boolean>
    val display: StateFlow<AiDisplaySettings>
    val networkConsent: StateFlow<Boolean>

    fun setEnabled(value: Boolean)
    fun updateDisplay(value: AiDisplaySettings)
    fun onMediaChanged(uri: Uri?)
    fun onSeek(positionMs: Long)
    fun onPosition(positionMs: Long)
    fun retranslate()
    fun enqueueCurrentInBackground()
    suspend fun testConnection(): String
    fun loadSettings(): AiKeySettings
    fun saveSettings(settings: AiKeySettings)
    fun grantNetworkConsent()
}

object AiSubtitleHook {
    @Volatile
    var provider: AiSubtitleProvider? = null

    val progressPercent: MutableStateFlow<Int> = MutableStateFlow(0)
    val livePreviewLine: MutableStateFlow<String> = MutableStateFlow("")
    val subxSheetOpen: MutableStateFlow<Boolean> = MutableStateFlow(false)

    @Volatile
    var listCached: (() -> List<AiCachedSubUi>)? = null

    @Volatile
    var loadCached: ((String) -> Unit)? = null

    @Volatile
    var deleteCached: ((String) -> Unit)? = null

    @Volatile
    var exportSubtitle: ((String) -> Triple<Boolean, String, Long>)? = null
}

package dev.anilbeesetti.nextplayer.aisubs

import android.content.Context
import android.net.Uri
import dev.anilbeesetti.nextplayer.aisubs.asr.SenseVoicePipeline
import dev.anilbeesetti.nextplayer.aisubs.batch.AiBatchManager
import dev.anilbeesetti.nextplayer.aisubs.data.model.ModelDownloadManager
import dev.anilbeesetti.nextplayer.aisubs.data.settings.ApiKeySettingsStore
import dev.anilbeesetti.nextplayer.aisubs.data.translation.HybridGroqTranslator
import dev.anilbeesetti.nextplayer.aisubs.data.translation.MlKitOfflineTranslator
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SrtCacheRepository
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SubtitleCue
import dev.anilbeesetti.nextplayer.feature.player.ai.AiCue
import dev.anilbeesetti.nextplayer.feature.player.ai.AiDisplaySettings
import dev.anilbeesetti.nextplayer.feature.player.ai.AiKeySettings
import dev.anilbeesetti.nextplayer.feature.player.ai.AiSubtitleHook
import dev.anilbeesetti.nextplayer.feature.player.ai.AiSubtitleProvider
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * AI subtitle engine behind [AiSubtitleProvider]. Thread rules:
 * - UI calls arrive on the main thread and only pass plain numbers/URIs (never a Player).
 * - Heavy work (model load, ASR, translation) runs on background dispatchers.
 * - Background code reads the playback position only through [posMs].
 */
class AiSubtitleProviderImpl(context: Context) : AiSubtitleProvider {

    private val appContext = context.applicationContext

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e ->
                _status.value =
                    "ข้อผิดพลาด: ${e.message ?: e.javaClass.simpleName}"
            },
    )

    private val settingsStore = ApiKeySettingsStore(appContext)
    private val modelDir = File(
        appContext.filesDir,
        "sensevoice",
    ).apply { mkdirs() }
    private val downloader = ModelDownloadManager(modelDir)
    private val translator = HybridGroqTranslator(
        settingsStore = settingsStore,
        offlineTranslator = MlKitOfflineTranslator(),
    )
    private val prefs = appContext.getSharedPreferences(
        "ai_subs_ui",
        Context.MODE_PRIVATE,
    )

    private val _enabled = MutableStateFlow(
        prefs.getBoolean(
            KEY_ENABLED,
            false,
        ),
    )
    private val _cues = MutableStateFlow<List<AiCue>>(emptyList())
    private val _status = MutableStateFlow("พร้อม")
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private val _networkConsent = MutableStateFlow(
        prefs.getBoolean(
            KEY_CONSENT,
            false,
        ),
    )
    override val networkConsent: StateFlow<Boolean> = _networkConsent.asStateFlow()
    override val cues: StateFlow<List<AiCue>> = _cues.asStateFlow()
    override val status: StateFlow<String> = _status.asStateFlow()

    init {
        AiSubtitleHook.listCached =
            {
                SubxCacheHelper.listUi(
                    appContext,
                    currentUri,
                    _cues.value.size,
                )
            }
        AiSubtitleHook.loadCached = { h ->
            val loaded = SubxCacheHelper.loadByHash(
                appContext,
                h,
            )
            if (loaded.isNotEmpty()) {
                _cues.value = loaded.map {
                    AiCue(
                        it.startMs,
                        it.endMs,
                        it.sourceText,
                        it.translatedText,
                    )
                }
                AiSubtitleHook.progressPercent.value = 100
            }
        }
        AiSubtitleHook.deleteCached = { h ->
            SubxCacheHelper.deleteByHash(
                appContext,
                h,
            )
        }
        AiSubtitleHook.exportSubtitle = { fmt ->
            val snap = _cues.value.mapIndexed { i, c ->
                SubtitleCue(
                    i + 1,
                    c.startMs,
                    c.endMs,
                    c.sourceText,
                    c.translatedText,
                )
            }
            SubxCacheHelper.export(
                appContext,
                currentUri,
                snap,
                fmt,
            )
        }
        // Every status change (incl. HTTP/translation errors) goes to the log screen.
        scope.launch {
            _status.collect { st ->
                if (st.contains("HTTP") || st.contains("ผิดพลาด") ||
                    st.contains("ไม่ครบ")
                ) {
                    AiLog.e("player: $st")
                } else {
                    AiLog.i("player: $st")
                }
            }
        }
    }

    private val _display = MutableStateFlow(loadDisplay())
    override val display: StateFlow<AiDisplaySettings> = _display.asStateFlow()

    private val posMs = AtomicLong(0L)

    @Volatile
    private var currentUri: Uri? = null
    private var pipeline: SenseVoicePipeline? = null
    private var startJob: Job? = null
    private var downloadJob: Job? = null
    private var seekJob: Job? = null
    private var detachJob: Job? = null

    override fun grantNetworkConsent() {
        if (_networkConsent.value) return
        _networkConsent.value = true
        prefs.edit().putBoolean(
            KEY_CONSENT,
            true,
        ).apply()
        AiLog.i("network consent granted for AI subtitle translation")
        if (_enabled.value) startForCurrent()
    }

    override fun setEnabled(value: Boolean) {
        if (value && !_networkConsent.value) {
            _status.value = "ยังไม่ได้ยอมรับการส่งข้อความซับไปยังผู้ให้บริการ AI"
            return
        }
        _enabled.value = value
        prefs.edit().putBoolean(
            KEY_ENABLED,
            value,
        ).apply()
        if (value) {
            startForCurrent()
        } else {
            startJob?.cancel()
            pipeline?.resetForNewVideo()
            _cues.value = emptyList()
            _status.value = "ปิดอยู่"
        }
    }

    override fun updateDisplay(value: AiDisplaySettings) {
        _display.value = value
        prefs.edit()
            .putBoolean(
                "d_show_source",
                value.showSource,
            )
            .putBoolean(
                "d_show_translated",
                value.showTranslated,
            )
            .putFloat(
                "d_source_size",
                value.sourceSizeSp,
            )
            .putFloat(
                "d_translated_size",
                value.translatedSizeSp,
            )
            .putFloat(
                "d_bg_alpha",
                value.backgroundAlpha,
            )
            .putFloat(
                "d_bottom_padding",
                value.bottomPaddingDp,
            )
            .putLong(
                "d_delay_ms",
                value.delayMs,
            )
            .putBoolean(
                "d_bold",
                value.bold,
            )
            .putBoolean(
                "d_source_top",
                value.sourceOnTop,
            )
            .putBoolean(
                "d_outline",
                value.outlineMode,
            )
            .apply()
    }

    private fun loadDisplay(): AiDisplaySettings {
        val d = AiDisplaySettings()
        return AiDisplaySettings(
            showSource = prefs.getBoolean(
                "d_show_source",
                d.showSource,
            ),
            showTranslated = prefs.getBoolean(
                "d_show_translated",
                d.showTranslated,
            ),
            sourceSizeSp = prefs.getFloat(
                "d_source_size",
                d.sourceSizeSp,
            ),
            translatedSizeSp = prefs.getFloat(
                "d_translated_size",
                d.translatedSizeSp,
            ),
            backgroundAlpha = prefs.getFloat(
                "d_bg_alpha",
                d.backgroundAlpha,
            ),
            bottomPaddingDp = prefs.getFloat(
                "d_bottom_padding",
                d.bottomPaddingDp,
            ),
            delayMs = prefs.getLong(
                "d_delay_ms",
                d.delayMs,
            ),
            bold = prefs.getBoolean(
                "d_bold",
                d.bold,
            ),
            sourceOnTop = prefs.getBoolean(
                "d_source_top",
                d.sourceOnTop,
            ),
            outlineMode = prefs.getBoolean(
                "d_outline",
                d.outlineMode,
            ),
        )
    }

    override fun retranslate() {
        val uri = currentUri ?: run {
            _status.value = "ยังไม่มีวิดีโอที่กำลังเล่น"
            return
        }
        startJob?.cancel()
        pipeline?.resetForNewVideo()
        _cues.value = emptyList()
        SrtCacheRepository.invalidate(
            appContext,
            uri,
        )
        if (_enabled.value) {
            startForCurrent()
        } else {
            _status.value =
                "ล้างแคชแล้ว (เปิดซับ AI เพื่อแปลใหม่)"
        }
    }

    override fun enqueueCurrentInBackground() {
        val uri = currentUri ?: run {
            _status.value = "ยังไม่มีวิดีโอที่กำลังเล่น"
            return
        }
        if (!_networkConsent.value) {
            _status.value = "ต้องยอมรับการส่งข้อความซับไปแปลบนคลาวด์ก่อน"
            return
        }
        if (uri.scheme != "content" && uri.scheme != "file") {
            _status.value = "รองรับเฉพาะไฟล์ในเครื่อง"
            return
        }
        AiBatchManager.get(appContext).enqueue(uri)
        _status.value = "เพิ่มเข้าคิวแปลเบื้องหลังแล้ว (ดูที่ Settings → AI subtitles → คิวแปล)"
    }

    override fun onMediaChanged(uri: Uri?) {
        if (uri == null) {
            // The player screen is being torn down (rotation, PiP switch, leaving the screen). Wait a
            // moment: a quick recomposition re-registers the same video and the work in progress stays.
            scheduleDetach()
            return
        }
        detachJob?.cancel()
        detachJob = null
        if (uri == currentUri) return
        currentUri = uri
        startJob?.cancel()
        pipeline?.resetForNewVideo()
        _cues.value = emptyList()
        if (_enabled.value) startForCurrent()
    }

    private fun scheduleDetach() {
        if (_enabled.value) return
        if (currentUri == null) return
        detachJob?.cancel()
        detachJob = scope.launch {
            delay(DETACH_GRACE_MS)
            currentUri = null
            startJob?.cancel()
            pipeline?.resetForNewVideo()
            _cues.value = emptyList()
            if (_enabled.value) _status.value = "เปิดแล้ว จะเริ่มเมื่อเล่นวิดีโอ"
        }
    }

    override fun onSeek(positionMs: Long) {
        posMs.set(positionMs)
        if (!_enabled.value) return
        // Scrubbing fires many discontinuities; restart the look-ahead once it settles.
        startJob?.cancel()
        seekJob?.cancel()
        seekJob = scope.launch {
            delay(SEEK_DEBOUNCE_MS)
            startForCurrent()
        }
    }

    override fun onPosition(positionMs: Long) {
        posMs.set(positionMs)
    }

    override fun loadSettings() = AiKeySettings(
        groqKeys = settingsStore.getRawGroqKeysText(),
        groqModel = settingsStore.getGroqModel(),
        fallbackKeys = settingsStore.getRawFallbackKeysText(),
        fallbackModel = settingsStore.getFallbackModel(),
        fallbackUrl = settingsStore.getFallbackEndpoint(),
        customPrompt = settingsStore.getRawCustomPrompt(),
        contextPreset = settingsStore.getContextPreset(),
        glossary = settingsStore.getGlossaryText(),
        extraPrompt = settingsStore.getExtraPrompt(),
    )

    override suspend fun testConnection(): String =
        runCatching { translator.testConnection() }.getOrElse { "ผิดพลาด: ${it.message}" }
            .also {
                AiLog.i(
                    "test connection: ${it.replace(
                        "\n",
                        " | ",
                    )}",
                )
            }

    override fun saveSettings(settings: AiKeySettings) {
        settingsStore.saveSettings(
            groqKeysRaw = settings.groqKeys,
            groqModel = settings.groqModel,
            fallbackKeysRaw = settings.fallbackKeys,
            fallbackModel = settings.fallbackModel,
            fallbackUrl = settings.fallbackUrl,
            customPrompt = settings.customPrompt,
            contextPreset = settings.contextPreset,
            glossary = settings.glossary,
            extraPrompt = settings.extraPrompt,
        )
    }

    private fun startForCurrent() {
        val uri = currentUri ?: run {
            _status.value = "เปิดแล้ว จะเริ่มเมื่อเล่นวิดีโอ"
            return
        }
        if (uri.scheme != "content" && uri.scheme != "file") {
            _status.value = "รองรับเฉพาะไฟล์ในเครื่อง"
            return
        }
        if (!downloader.checkInstalled()) {
            startDownload()
            return
        }
        val startMs = posMs.get()
        startJob?.cancel()
        startJob = scope.launch {
            val p = ensurePipeline()
            p.startOrSeek(
                uri,
                startMs,
                srtFileFor(uri),
            ) { posMs.get() }
        }
    }

    @Synchronized
    private fun ensurePipeline(): SenseVoicePipeline {
        pipeline?.let { return it }
        val p = SenseVoicePipeline(
            appContext,
            modelDir,
            translator,
            scope,
        )
        pipeline = p
        scope.launch {
            p.cues.collect { list ->
                _cues.value = list.map {
                    AiCue(
                        it.startMs,
                        it.endMs,
                        it.sourceText,
                        it.translatedText,
                    )
                }
            }
        }
        scope.launch { p.statusText.collect { _status.value = it } }
        return p
    }

    private fun startDownload() {
        if (downloadJob?.isActive == true) return
        _status.value = "กำลังดาวน์โหลดโมเดล..."
        downloadJob = scope.launch {
            val watcher = launch {
                downloader.state.collect { st ->
                    if (st.isDownloading) {
                        _status.value = "ดาวน์โหลดโมเดล ${st.progressPercent}%"
                    } else if (st.errorMessage != null) {
                        _status.value = st.errorMessage
                    }
                }
            }
            downloader.downloadSenseVoiceModel(
                onComplete = {
                    ensurePipeline().reloadModelIfAvailable()
                    if (_enabled.value) startForCurrent()
                },
            )
            watcher.cancel()
        }
    }

    private fun srtFileFor(uri: Uri): File = SrtCacheRepository.fileFor(
        appContext,
        uri,
    )

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val DETACH_GRACE_MS = 1_500L
        const val SEEK_DEBOUNCE_MS = 400L
        const val KEY_CONSENT = "cloud_consent_ok"
    }
}

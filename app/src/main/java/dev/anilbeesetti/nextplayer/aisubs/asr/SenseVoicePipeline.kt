package dev.anilbeesetti.nextplayer.aisubs.asr

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import dev.anilbeesetti.nextplayer.aisubs.SubxCacheHelper
import dev.anilbeesetti.nextplayer.aisubs.data.translation.HybridGroqTranslator
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SubtitleCue
import dev.anilbeesetti.nextplayer.feature.player.ai.AiSubtitleHook
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_TRANSLATE_BATCH = 6
private const val SRT_SAVE_INTERVAL_MS = 4_000L
private val SENSE_TAGS = Regex("<\\|[^|]+\\|>")

class SenseVoicePipeline(
    private val context: Context,
    private val modelDir: File,
    private val translator: HybridGroqTranslator,
    private val scope: CoroutineScope,
) {
    private val extractor = Mp4PcmLookAheadExtractor(
        context,
        maxLookAheadMs = 60_000L,
    )
    private var recognizer: OfflineRecognizer? = null
    private var activeJob: Job? = null
    private var lastSaveMs = 0L
    private var currentUri: Uri? = null

    private val _cues = MutableStateFlow<List<SubtitleCue>>(emptyList())
    val cues: StateFlow<List<SubtitleCue>> = _cues.asStateFlow()

    private val _statusText = MutableStateFlow("Ready")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    init {
        reloadModelIfAvailable()
    }

    @Synchronized
    fun isModelReady(): Boolean = recognizer != null

    @Synchronized
    fun reloadModelIfAvailable(): Boolean {
        val modelFile = File(
            modelDir,
            "model.int8.onnx",
        )
        val tokensFile = File(
            modelDir,
            "tokens.txt",
        )
        if (!modelFile.exists() || !tokensFile.exists() || modelFile.length() < 100_000_000L) {
            _statusText.value = "SenseVoice model required"
            return false
        }
        return runCatching {
            recognizer?.release()
            val senseConfig = OfflineSenseVoiceModelConfig(
                model = modelFile.absolutePath,
                language = "auto",
                useInverseTextNormalization = true,
            )
            val modelConfig = OfflineModelConfig(
                senseVoice = senseConfig,
                tokens = tokensFile.absolutePath,
                numThreads = 4,
                debug = false,
                provider = "cpu",
            )
            recognizer = OfflineRecognizer(
                assetManager = null,
                config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(
                        sampleRate = 16000,
                        featureDim = 80,
                    ),
                    modelConfig = modelConfig,
                ),
            )
            _statusText.value = "Ready"
            true
        }.getOrElse {
            _statusText.value = "Model load failed"
            false
        }
    }

    fun startOrSeek(
        videoUri: Uri,
        startPosMs: Long,
        srtCacheFile: File,
        positionProvider: () -> Long,
    ) {
        flushCacheSync()
        activeJob?.cancel()
        currentUri = videoUri
        lastSaveMs = 0L

        val cached = SubxCacheHelper.readBest(
            context,
            videoUri,
        )
        if (_cues.value.isEmpty() && cached.isNotEmpty()) {
            _cues.value = cached
            val allTranslated = cached.all { !it.translatedText.isNullOrBlank() }
            AiSubtitleHook.progressPercent.value = if (allTranslated) 100 else 60
            _statusText.value = "Loaded (${cached.size})"
            if (allTranslated) return
        }

        if (recognizer == null && !reloadModelIfAvailable()) {
            _statusText.value = "Download SenseVoice in Settings"
            return
        }

        activeJob = scope.launch(Dispatchers.Default) {
            val totalDurMs = probeDurationMs(videoUri)
            var streamCompleted = false
            var firstSaved = false

            val translateChannel = Channel<SubtitleCue>(Channel.UNLIMITED)
            val translateJob = launch(Dispatchers.IO) {
                val history = ArrayDeque<String>(6)
                while (true) {
                    val first = translateChannel.receiveCatching().getOrNull() ?: break
                    val batch = mutableListOf(first)
                    withTimeoutOrNull(750L) {
                        while (batch.size < MAX_TRANSLATE_BATCH) {
                            val next = translateChannel.receiveCatching().getOrNull() ?: break
                            batch.add(next)
                        }
                    }
                    flushBatch(
                        videoUri,
                        batch.toList(),
                        history,
                        !firstSaved,
                    )
                    firstSaved = true
                }
            }

            if (_cues.value.isEmpty()) {
                AiSubtitleHook.progressPercent.value = 1
                _statusText.value = "Analyzing audio..."
            }

            _cues.value.filter { it.translatedText.isNullOrBlank() }.forEach {
                translateChannel.trySend(it)
            }

            try {
                extractor.extractSpeechSegments(
                    videoUri,
                    startPosMs,
                    positionProvider,
                ).collect { seg ->
                    val rec = recognizer ?: return@collect
                    if (totalDurMs > 0L) {
                        val pct = ((seg.endMs * 100L) / totalDurMs).toInt().coerceIn(
                            1,
                            99,
                        )
                        if (pct > AiSubtitleHook.progressPercent.value) {
                            AiSubtitleHook.progressPercent.value = pct
                        }
                    }

                    val covered = _cues.value.any {
                        abs(it.startMs - seg.startMs) < 600L && !it.translatedText.isNullOrBlank()
                    }
                    if (covered) return@collect

                    val stream = rec.createStream()
                    val raw = try {
                        stream.acceptWaveform(
                            seg.pcm16kMono,
                            16000,
                        )
                        rec.decode(stream)
                        rec.getResult(stream).text
                    } finally {
                        stream.release()
                    }
                    val cleanText = raw.replace(
                        SENSE_TAGS,
                        "",
                    ).trim()
                    if (cleanText.isNotEmpty()) {
                        AiSubtitleHook.livePreviewLine.value = cleanText
                        _statusText.value = "Recognizing speech..."
                        val cue = SubtitleCue(
                            seg.startMs.toInt(),
                            seg.startMs,
                            seg.endMs,
                            cleanText,
                        )
                        upsertCue(cue)
                        translateChannel.trySend(cue)
                    }
                }
                streamCompleted = true
            } finally {
                translateChannel.close()
                withContext(NonCancellable) {
                    runCatching { translateJob.join() }
                    val finalCues = _cues.value
                    if (finalCues.isNotEmpty()) {
                        if (streamCompleted) {
                            AiSubtitleHook.progressPercent.value = 100
                            AiSubtitleHook.livePreviewLine.value = ""
                            _statusText.value = "Subtitle generation complete"
                        }
                        SubxCacheHelper.saveSnapshot(
                            context = context,
                            uri = videoUri,
                            cues = finalCues,
                            pct = AiSubtitleHook.progressPercent.value.coerceAtLeast(1),
                            done = streamCompleted,
                        )
                    }
                }
            }
        }
    }

    suspend fun awaitFinish() {
        activeJob?.join()
    }

    fun resetForNewVideo() {
        flushCacheSync()
        activeJob?.cancel()
        currentUri = null
        _cues.value = emptyList()
        AiSubtitleHook.progressPercent.value = 0
        AiSubtitleHook.livePreviewLine.value = ""
    }

    private fun flushCacheSync() {
        val u = currentUri ?: return
        val snap = _cues.value
        if (snap.isNotEmpty()) {
            SubxCacheHelper.saveSnapshot(
                context = context,
                uri = u,
                cues = snap,
                pct = AiSubtitleHook.progressPercent.value.coerceAtLeast(1),
                done = AiSubtitleHook.progressPercent.value >= 100,
            )
        }
    }

    private suspend fun flushBatch(
        videoUri: Uri,
        batch: List<SubtitleCue>,
        history: ArrayDeque<String>,
        forceSave: Boolean,
    ) {
        _statusText.value = "Translation in progress"
        val translatedMap = translator.translateBatchWithFallback(
            batch,
            history.toList(),
        )
        _cues.update { list ->
            list.map { c -> translatedMap[c.id]?.let { t -> c.copy(translatedText = t) } ?: c }
        }
        batch.forEach { c ->
            val tr = translatedMap[c.id]
            if (!tr.isNullOrBlank()) AiSubtitleHook.livePreviewLine.value = tr
            if (history.size >= 4) history.removeFirst()
            history.addLast("${c.sourceText} -> ${tr ?: ""}")
        }
        val now = System.currentTimeMillis()
        if (forceSave || now - lastSaveMs >= SRT_SAVE_INTERVAL_MS) {
            lastSaveMs = now
            SubxCacheHelper.saveSnapshot(
                context = context,
                uri = videoUri,
                cues = _cues.value,
                pct = AiSubtitleHook.progressPercent.value.coerceIn(
                    1,
                    99,
                ),
                done = false,
            )
        }
    }

    private fun probeDurationMs(uri: Uri): Long = runCatching {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(
                context,
                uri,
            )
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            runCatching { mmr.release() }
        }
    }.getOrDefault(0L)

    private fun upsertCue(cue: SubtitleCue) {
        _cues.update { cur -> (cur.filterNot { it.id == cue.id } + cue).sortedBy { it.startMs } }
    }

    @Synchronized
    fun release() {
        flushCacheSync()
        activeJob?.cancel()
        recognizer?.release()
        recognizer = null
    }
}

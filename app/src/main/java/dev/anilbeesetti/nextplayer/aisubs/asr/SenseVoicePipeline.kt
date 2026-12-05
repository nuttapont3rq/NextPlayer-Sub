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
import java.util.Collections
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
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_TRANSLATE_BATCH = 10
private const val SRT_SAVE_INTERVAL_MS = 3_500L
private val SENSE_TAGS = Regex("<\\|[^|]+\\|>")
private val PUNCT_SPLIT_REGEX = Regex("(?<=[。！？!?…\\n])|(?<=[、，,])(?=[^、，,]{8,})")
private val REPEAT_DEDUP_REGEX = Regex("(.{3,20}?)\\1{2,}")

class SenseVoicePipeline(
    private val context: Context,
    private val modelDir: File,
    private val translator: HybridGroqTranslator,
    private val scope: CoroutineScope,
) {
    private val turboDecoder = SubxTurboAudioDecoder(context)
    private var recognizer: OfflineRecognizer? = null
    private var activeJob: Job? = null
    private var lastSaveMs = 0L
    private var currentUri: Uri? = null
    private val saveMutex = Mutex()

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
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(
                4,
                6,
            )
            val senseConfig = OfflineSenseVoiceModelConfig(
                model = modelFile.absolutePath,
                language = "auto",
                useInverseTextNormalization = true,
            )
            val modelConfig = OfflineModelConfig(
                senseVoice = senseConfig,
                tokens = tokensFile.absolutePath,
                numThreads = threads,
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
        if (videoUri == currentUri && activeJob?.isActive == true) {
            val maxDecoded = _cues.value.maxOfOrNull { it.endMs } ?: 0L
            if (startPosMs <= maxDecoded + 15_000L) {
                return
            }
        }

        if (currentUri != null && currentUri != videoUri) {
            flushCacheSync()
            activeJob?.cancel()
            _cues.value = emptyList()
        } else {
            activeJob?.cancel()
        }

        currentUri = videoUri
        lastSaveMs = 0L

        val cached = SubxCacheHelper.readBest(
            context,
            videoUri,
        )
        if (_cues.value.isEmpty() && cached.isNotEmpty()) {
            _cues.value = cached
            val allTranslated = cached.all { !it.translatedText.isNullOrBlank() }
            AiSubtitleHook.progressPercent.value = if (allTranslated) 100 else 65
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
            val history = Collections.synchronizedList(mutableListOf<String>())

            val translateChannel = Channel<SubtitleCue>(Channel.UNLIMITED)
            var firstBatchFlushed = false

            val workers = List(2) { workerIdx ->
                launch(Dispatchers.IO) {
                    while (true) {
                        val first = translateChannel.receiveCatching().getOrNull() ?: break
                        val batch = mutableListOf(first)
                        val waitWindow = if (!firstBatchFlushed && workerIdx == 0) 180L else 420L
                        val targetSize = if (!firstBatchFlushed &&
                            workerIdx == 0
                        ) {
                            3
                        } else {
                            MAX_TRANSLATE_BATCH
                        }
                        withTimeoutOrNull(waitWindow) {
                            while (batch.size < targetSize) {
                                val next = translateChannel.receiveCatching().getOrNull() ?: break
                                batch.add(next)
                            }
                        }
                        val forceNow = !firstBatchFlushed
                        firstBatchFlushed = true
                        flushBatch(
                            videoUri,
                            batch.toList(),
                            history,
                            forceNow,
                        )
                    }
                }
            }

            if (_cues.value.isEmpty()) {
                AiSubtitleHook.progressPercent.value = 1
                _statusText.value = "Analyzing audio (Turbo)..."
            }

            _cues.value.filter { it.translatedText.isNullOrBlank() }.forEach {
                translateChannel.trySend(it)
            }

            try {
                turboDecoder.extractSpeechChunks(
                    videoUri,
                    startPosMs,
                ).collect { seg ->
                    val rec = recognizer ?: return@collect
                    if (totalDurMs > 0L) {
                        val asrPct = ((seg.endMs * 85L) / totalDurMs).toInt().coerceIn(
                            1,
                            88,
                        )
                        if (asrPct > AiSubtitleHook.progressPercent.value) {
                            AiSubtitleHook.progressPercent.value = asrPct
                        }
                    }

                    val covered = _cues.value.any {
                        abs(it.startMs - seg.startMs) < 500L && !it.translatedText.isNullOrBlank()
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
                    val cleanText = raw
                        .replace(
                            SENSE_TAGS,
                            "",
                        )
                        .replace(
                            REPEAT_DEDUP_REGEX,
                            "$1",
                        )
                        .trim()

                    if (cleanText.isNotEmpty()) {
                        val subCues = splitIntoBiteSizeCues(
                            seg.startMs,
                            seg.endMs,
                            cleanText,
                        )
                        for (cue in subCues) {
                            AiSubtitleHook.livePreviewLine.value = cue.sourceText
                            _statusText.value = "Transcribing & Translating..."
                            upsertCue(cue)
                            translateChannel.trySend(cue)
                        }
                    }
                }
                streamCompleted = true
            } finally {
                translateChannel.close()
                withContext(NonCancellable) {
                    runCatching { workers.joinAll() }
                    val finalCues = _cues.value
                    if (finalCues.isNotEmpty()) {
                        if (streamCompleted) {
                            AiSubtitleHook.progressPercent.value = 100
                            AiSubtitleHook.livePreviewLine.value = ""
                            _statusText.value = "Subtitle generation complete (${finalCues.size})"
                        }
                        SubxCacheHelper.saveSnapshot(
                            context = context,
                            uri = videoUri,
                            cues = finalCues,
                            pct = if (streamCompleted) {
                                100
                            } else {
                                AiSubtitleHook.progressPercent.value.coerceAtLeast(
                                    1,
                                )
                            },
                            done = streamCompleted,
                        )
                    }
                }
            }
        }
    }

    private fun splitIntoBiteSizeCues(startMs: Long, endMs: Long, text: String): List<SubtitleCue> {
        val totalSpan = (endMs - startMs).coerceAtLeast(500L)
        val rawParts = text.split(PUNCT_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val chunks = mutableListOf<String>()
        var carry = ""
        for (p in rawParts) {
            val candidate = if (carry.isEmpty()) p else "$carry $p"
            if (candidate.length < 6) {
                carry = candidate
            } else if (candidate.length <= 36) {
                chunks.add(candidate)
                carry = ""
            } else {
                if (carry.isNotEmpty()) {
                    chunks.add(carry)
                    carry = ""
                }
                var rem = p
                while (rem.length > 36) {
                    chunks.add(
                        rem.substring(
                            0,
                            32,
                        ),
                    )
                    rem = rem.substring(32).trim()
                }
                if (rem.isNotEmpty()) carry = rem
            }
        }
        if (carry.isNotEmpty()) {
            if (chunks.isNotEmpty() && chunks.last().length + carry.length <= 38) {
                chunks[chunks.lastIndex] = chunks.last() + " " + carry
            } else {
                chunks.add(carry)
            }
        }

        if (chunks.size <= 1) {
            return listOf(
                SubtitleCue(
                    id = startMs.toInt(),
                    startMs = startMs,
                    endMs = (startMs + totalSpan).coerceAtMost(startMs + 4_200L),
                    sourceText = text,
                ),
            )
        }

        val totalChars = chunks.sumOf { it.length }.coerceAtLeast(1)
        var cursorMs = startMs
        return chunks.mapIndexed { idx, piece ->
            val shareMs = if (idx == chunks.lastIndex) {
                (endMs - cursorMs).coerceAtLeast(450L)
            } else {
                ((totalSpan * piece.length) / totalChars).coerceAtLeast(450L)
            }
            val cueStart = cursorMs
            val cueEnd = (cueStart + shareMs).coerceAtMost(endMs.coerceAtLeast(cueStart + 450L))
            cursorMs = cueEnd
            SubtitleCue(
                id = (cueStart + idx).toInt(),
                startMs = cueStart,
                endMs = cueEnd,
                sourceText = piece,
            )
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
        history: MutableList<String>,
        forceSave: Boolean,
    ) {
        _statusText.value = "Translation in progress"
        val ctxSnapshot = synchronized(history) { history.takeLast(3) }
        val translatedMap = translator.translateBatchWithFallback(
            batch,
            ctxSnapshot,
        )
        val cleanedMap = translatedMap.mapValues { (_, v) ->
            v.replace(
                REPEAT_DEDUP_REGEX,
                "$1",
            ).trim()
        }
        _cues.update { list ->
            list.map { c -> cleanedMap[c.id]?.let { t -> c.copy(translatedText = t) } ?: c }
        }
        synchronized(history) {
            batch.forEach { c ->
                val tr = cleanedMap[c.id]
                if (!tr.isNullOrBlank()) AiSubtitleHook.livePreviewLine.value = tr
                if (history.size >= 6) history.removeAt(0)
                history.add("${c.sourceText} -> ${tr ?: ""}")
            }
        }

        val curList = _cues.value
        if (curList.isNotEmpty()) {
            val trCount = curList.count { !it.translatedText.isNullOrBlank() }
            val ratioPct = ((trCount * 99) / curList.size).coerceIn(
                1,
                99,
            )
            if (ratioPct > AiSubtitleHook.progressPercent.value &&
                AiSubtitleHook.progressPercent.value < 100
            ) {
                AiSubtitleHook.progressPercent.value = ratioPct
            }
        }

        val now = System.currentTimeMillis()
        if (forceSave || now - lastSaveMs >= SRT_SAVE_INTERVAL_MS) {
            saveMutex.withLock {
                lastSaveMs = System.currentTimeMillis()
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

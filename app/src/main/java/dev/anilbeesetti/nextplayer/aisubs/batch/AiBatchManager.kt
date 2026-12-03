package dev.anilbeesetti.nextplayer.aisubs.batch

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import dev.anilbeesetti.nextplayer.aisubs.AiLog
import dev.anilbeesetti.nextplayer.aisubs.asr.SenseVoicePipeline
import dev.anilbeesetti.nextplayer.aisubs.data.model.ModelDownloadManager
import dev.anilbeesetti.nextplayer.aisubs.data.settings.ApiKeySettingsStore
import dev.anilbeesetti.nextplayer.aisubs.data.translation.HybridGroqTranslator
import dev.anilbeesetti.nextplayer.aisubs.data.translation.MlKitOfflineTranslator
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SrtCacheManager
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SrtCacheRepository
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class BatchStatus { QUEUED, RUNNING, DONE, FAILED, CANCELED }

data class BatchJob(
    val id: Long,
    val uri: Uri,
    val name: String,
    val status: BatchStatus = BatchStatus.QUEUED,
    val detail: String = "",
    val cueCount: Int = 0,
    val translatedCount: Int = 0,
    val progressMs: Long = 0L,
    val durationMs: Long = 0L,
    val savedTo: String? = null,
) {
    val progress: Float
        get() = when {
            status == BatchStatus.DONE -> 1f

            durationMs > 0 -> (progressMs.toFloat() / durationMs).coerceIn(
                0f,
                1f,
            )

            else -> 0f
        }
}

/**
 * Background queue that transcribes + translates whole videos one after another, independent of
 * the player. Own recognizer instance; never touches any Player. Results go to the same SRT cache
 * the player uses (so a finished video shows its AI subtitle instantly), and optionally to a real
 * .srt file (see [SrtSaver]).
 */
class AiBatchManager private constructor(private val context: Context) {

    companion object {
        /** Give up waiting for Wi-Fi after this long instead of holding a foreground service open. */
        private const val WIFI_WAIT_LIMIT_MS = 15 * 60_000L
        private const val WIFI_POLL_MS = 5_000L

        @Volatile
        private var instance: AiBatchManager? = null

        fun get(context: Context): AiBatchManager = instance ?: synchronized(this) {
            instance ?: AiBatchManager(context.applicationContext).also { instance = it }
        }
    }

    val prefs = BatchPrefs(context)

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e ->
                android.util.Log.e(
                    "AiBatch",
                    "unhandled",
                    e,
                )
            },
    )
    private val settingsStore = ApiKeySettingsStore(context)
    private val translator = HybridGroqTranslator(
        settingsStore,
        MlKitOfflineTranslator(),
    )
    private val modelDir = File(
        context.filesDir,
        "sensevoice",
    ).apply { mkdirs() }
    private val downloader = ModelDownloadManager(modelDir)
    private val ids = AtomicLong(1)

    private val _jobs = MutableStateFlow<List<BatchJob>>(emptyList())
    val jobs: StateFlow<List<BatchJob>> = _jobs.asStateFlow()

    private var pipeline: SenseVoicePipeline? = null
    private var worker: Job? = null
    private var currentRun: Pair<Long, Job>? = null

    fun displayName(uri: Uri): String = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment ?: "video"

    fun enqueue(uri: Uri, name: String = displayName(uri)) {
        if (uri.scheme != "content" && uri.scheme != "file") return
        val dup = _jobs.value.any {
            it.uri == uri && (it.status == BatchStatus.QUEUED || it.status == BatchStatus.RUNNING)
        }
        if (dup) return
        _jobs.update {
            it + BatchJob(
                id = ids.getAndIncrement(),
                uri = uri,
                name = name,
            )
        }
        startService()
        ensureWorker()
    }

    fun cancel(id: Long) {
        val job = _jobs.value.firstOrNull { it.id == id } ?: return
        when (job.status) {
            BatchStatus.QUEUED -> patch(id) {
                copy(
                    status = BatchStatus.CANCELED,
                    detail = "ยกเลิกแล้ว",
                )
            }

            BatchStatus.RUNNING -> {
                currentRun?.takeIf { it.first == id }?.second?.cancel()
                pipeline?.resetForNewVideo()
            }

            else -> Unit
        }
    }

    /** Re-run a failed/canceled/finished job. Drops its cache so it is transcribed + translated fresh. */
    fun retry(id: Long) {
        val job = _jobs.value.firstOrNull { it.id == id } ?: return
        if (job.status == BatchStatus.QUEUED || job.status == BatchStatus.RUNNING) return
        runCatching { cacheFileFor(job.uri).delete() }
        patch(id) {
            copy(
                status = BatchStatus.QUEUED,
                detail = "",
                cueCount = 0,
                translatedCount = 0,
                progressMs = 0L,
                savedTo = null,
            )
        }
        startService()
        ensureWorker()
    }

    private fun startService() {
        runCatching { AiBatchService.start(context) }
    }

    fun remove(id: Long) {
        _jobs.update { list -> list.filterNot { it.id == id && it.status != BatchStatus.RUNNING } }
    }

    /**
     * Called when Android's foreground-service budget runs out (Android 15+ limits `dataSync` to a
     * few hours per day). Stops the active job honestly instead of being killed mid-write.
     */
    fun stopForForegroundTimeout() {
        currentRun?.let { (id, job) ->
            job.cancel()
            patch(id) {
                copy(
                    status = BatchStatus.FAILED,
                    detail = "ระบบหยุดงานเบื้องหลังเพราะครบเวลา กลับมาเริ่มใหม่ได้",
                )
            }
        }
        worker?.cancel()
        AiLog.e("batch queue stopped: foreground service timeout")
    }

    fun clearFinished() {
        _jobs.update { list ->
            list.filter { it.status == BatchStatus.QUEUED || it.status == BatchStatus.RUNNING }
        }
    }

    /** Save the finished job's subtitles using the current format/location settings. */
    fun saveNow(id: Long) {
        val job = _jobs.value.firstOrNull { it.id == id } ?: return
        scope.launch {
            val cues = SrtCacheManager.loadFromSrt(cacheFileFor(job.uri))
            SrtSaver.save(
                context,
                job.uri,
                job.name,
                cues,
                prefs.format,
                prefs.saveMode,
                prefs.customTreeUri,
            )
                .onSuccess { path ->
                    patch(id) {
                        copy(
                            savedTo = path,
                            detail = "บันทึกแล้ว",
                        )
                    }
                }
                .onFailure { e -> patch(id) { copy(detail = "บันทึกไม่สำเร็จ: ${e.message}") } }
        }
    }

    private fun ensureWorker() {
        if (worker?.isActive == true) return
        worker = scope.launch {
            while (true) {
                val next = _jobs.value.firstOrNull { it.status == BatchStatus.QUEUED }
                if (next == null) {
                    // Last look: a job may have been added while we were deciding to stop.
                    if (_jobs.value.none { it.status == BatchStatus.QUEUED }) break else continue
                }
                val run = scope.launch { process(next) }
                currentRun = next.id to run
                run.join()
                currentRun = null
            }
            AiBatchService.stop(context)
        }
    }

    private suspend fun process(job: BatchJob) = coroutineScope {
        val id = job.id
        patch(id) {
            copy(
                status = BatchStatus.RUNNING,
                detail = "เริ่มทำงาน...",
            )
        }
        try {
            var waitedForWifiMs = 0L
            while (prefs.wifiOnly && !isUnmetered()) {
                if (waitedForWifiMs >= WIFI_WAIT_LIMIT_MS) {
                    patch(id) {
                        copy(
                            status = BatchStatus.FAILED,
                            detail = "รอ Wi-Fi นานเกินไป จึงหยุดงานนี้",
                        )
                    }
                    return@coroutineScope
                }
                patch(id) { copy(detail = "รอ Wi-Fi (ตั้งค่าให้ทำงานเฉพาะ Wi-Fi)") }
                kotlinx.coroutines.delay(WIFI_POLL_MS)
                waitedForWifiMs += WIFI_POLL_MS
            }
            if (!downloader.checkInstalled()) {
                patch(id) { copy(detail = "กำลังดาวน์โหลดโมเดล (~228 MB)...") }
                downloader.downloadSenseVoiceModel(onComplete = {})
                if (!downloader.checkInstalled()) {
                    patch(id) {
                        copy(
                            status = BatchStatus.FAILED,
                            detail = "ดาวน์โหลดโมเดลไม่สำเร็จ ตรวจอินเทอร์เน็ต",
                        )
                    }
                    return@coroutineScope
                }
            }
            val p = ensurePipeline()
            if (!p.isModelReady() && !p.reloadModelIfAvailable()) {
                patch(id) {
                    copy(
                        status = BatchStatus.FAILED,
                        detail = "โหลดโมเดลไม่สำเร็จ",
                    )
                }
                return@coroutineScope
            }
            p.resetForNewVideo()
            patch(id) { copy(durationMs = durationOf(job.uri)) }
            val cache = cacheFileFor(job.uri)

            val cueWatcher = launch {
                p.cues.collect { cues ->
                    patch(id) {
                        copy(
                            cueCount = cues.size,
                            translatedCount = cues.count { !it.translatedText.isNullOrBlank() },
                            progressMs = cues.maxOfOrNull { it.endMs } ?: 0L,
                        )
                    }
                }
            }
            val statusWatcher = launch {
                p.statusText.collect { s -> patch(id) { copy(detail = s) } }
            }

            // Position = Long.MAX_VALUE: the look-ahead limit never kicks in, so the whole file is read.
            p.startOrSeek(
                job.uri,
                0L,
                cache,
            ) { Long.MAX_VALUE }
            p.awaitFinish()
            cueWatcher.cancel()
            statusWatcher.cancel()

            val cues = SrtCacheManager.loadFromSrt(cache)
            if (cues.isEmpty()) {
                patch(id) {
                    copy(
                        status = BatchStatus.FAILED,
                        detail = "ไม่พบเสียงพูดในไฟล์นี้",
                    )
                }
                return@coroutineScope
            }
            var saved: String? = null
            var detail = "เสร็จแล้ว ${cues.size} ประโยค"
            if (prefs.autoSave) {
                SrtSaver.save(
                    context,
                    job.uri,
                    job.name,
                    cues,
                    prefs.format,
                    prefs.saveMode,
                    prefs.customTreeUri,
                )
                    .onSuccess { saved = it }
                    .onFailure { detail += " (บันทึก SRT ไม่สำเร็จ: ${it.message})" }
            }
            patch(id) {
                copy(
                    status = BatchStatus.DONE,
                    detail = detail,
                    savedTo = saved,
                )
            }
        } catch (e: CancellationException) {
            pipeline?.resetForNewVideo()
            patch(id) {
                copy(
                    status = BatchStatus.CANCELED,
                    detail = "ยกเลิกแล้ว",
                )
            }
            throw e
        } catch (e: Throwable) {
            patch(id) {
                copy(
                    status = BatchStatus.FAILED,
                    detail = "ผิดพลาด: ${e.message ?: e.javaClass.simpleName}",
                )
            }
        }
    }

    @Synchronized
    private fun ensurePipeline(): SenseVoicePipeline = pipeline ?: SenseVoicePipeline(
        context,
        modelDir,
        translator,
        scope,
    ).also { pipeline = it }

    private fun isUnmetered(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun patch(id: Long, change: BatchJob.() -> BatchJob) {
        val before = _jobs.value.firstOrNull { it.id == id }
        _jobs.update { list -> list.map { if (it.id == id) it.change() else it } }
        val after = _jobs.value.firstOrNull { it.id == id }
        if (after != null && (before?.status != after.status)) {
            val msg = "${after.name}: ${after.status} ${after.detail}"
            if (after.status == BatchStatus.FAILED) AiLog.e(msg) else AiLog.i(msg)
        }
    }

    private fun durationOf(uri: Uri): Long = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(
                context,
                uri,
            )
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        } finally {
            r.release()
        }
    }.getOrDefault(0L)

    /** Same cache file the player's engine uses for this video. */
    private fun cacheFileFor(uri: Uri): File = SrtCacheRepository.fileFor(
        context,
        uri,
    )
}

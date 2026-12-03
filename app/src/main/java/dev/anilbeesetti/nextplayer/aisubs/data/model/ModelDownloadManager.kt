package dev.anilbeesetti.nextplayer.aisubs.data.model

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class ModelDownloadState(
    val isInstalled: Boolean = false,
    val isDownloading: Boolean = false,
    val progressPercent: Int = 0,
    val downloadedMb: Float = 0f,
    val totalMb: Float = 228.5f,
    val errorMessage: String? = null,
)

class ModelDownloadManager(private val modelDir: File) {
    companion object {
        private const val BASE_HF =
            "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main"
        private const val MODEL_URL = "$BASE_HF/model.int8.onnx"
        private const val TOKENS_URL = "$BASE_HF/tokens.txt"

        private const val MODEL_FILE = "model.int8.onnx"
        private const val TOKENS_FILE = "tokens.txt"

        /** Pinned from the upstream files themselves; update size and hash together. */
        private const val MODEL_SIZE = 239_233_841L
        private const val MODEL_SHA256 =
            "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"
        private const val TOKENS_SIZE = 315_894L
        private const val TOKENS_SHA256 =
            "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"

        private const val BUFFER_BYTES = 64 * 1024
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(
            20,
            TimeUnit.SECONDS,
        )
        .readTimeout(
            120,
            TimeUnit.SECONDS,
        )
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _state = MutableStateFlow(ModelDownloadState(isInstalled = checkInstalled()))
    val state: StateFlow<ModelDownloadState> = _state.asStateFlow()

    /**
     * Cheap check used on every start: exact sizes only, the hash is verified while downloading.
     */
    fun checkInstalled(): Boolean {
        val model = File(
            modelDir,
            MODEL_FILE,
        )
        val tokens = File(
            modelDir,
            TOKENS_FILE,
        )
        return model.length() == MODEL_SIZE && tokens.length() == TOKENS_SIZE
    }

    suspend fun downloadSenseVoiceModel(onComplete: () -> Unit) = withContext(Dispatchers.IO) {
        if (_state.value.isDownloading) return@withContext
        modelDir.mkdirs()
        _state.value = ModelDownloadState(
            isInstalled = false,
            isDownloading = true,
            progressPercent = 1,
        )

        runCatching {
            downloadFile(
                url = TOKENS_URL,
                tmpFile = File(
                    modelDir,
                    "$TOKENS_FILE.tmp",
                ),
                finalFile = File(
                    modelDir,
                    TOKENS_FILE,
                ),
                expectedSize = TOKENS_SIZE,
                expectedSha256 = TOKENS_SHA256,
                trackProgress = false,
            )
            downloadFile(
                url = MODEL_URL,
                tmpFile = File(
                    modelDir,
                    "$MODEL_FILE.tmp",
                ),
                finalFile = File(
                    modelDir,
                    MODEL_FILE,
                ),
                expectedSize = MODEL_SIZE,
                expectedSha256 = MODEL_SHA256,
                trackProgress = true,
            )
        }.onSuccess {
            val installed = checkInstalled()
            _state.value = ModelDownloadState(
                isInstalled = installed,
                isDownloading = false,
                progressPercent = 100,
            )
            if (installed) onComplete()
        }.onFailure { err ->
            _state.value = ModelDownloadState(
                isInstalled = checkInstalled(),
                isDownloading = false,
                errorMessage = "ดาวน์โหลดไม่สำเร็จ: " +
                    (err.localizedMessage ?: "ตรวจสอบอินเทอร์เน็ต"),
            )
        }
    }

    /**
     * Streams [url] into [tmpFile] (resuming a partial file when the server supports it), verifies
     * the pinned size and SHA-256, and only then moves it into place. A corrupted or tampered file
     * never becomes visible to the recognizer.
     */
    private fun downloadFile(
        url: String,
        tmpFile: File,
        finalFile: File,
        expectedSize: Long,
        expectedSha256: String,
        trackProgress: Boolean,
    ) {
        val digest = MessageDigest.getInstance("SHA-256")
        var existingBytes = if (tmpFile.exists()) tmpFile.length() else 0L
        if (existingBytes > expectedSize) {
            tmpFile.delete()
            existingBytes = 0L
        }
        if (existingBytes > 0L) {
            // The resumed bytes are part of the hash, so feed them in first.
            tmpFile.inputStream().use { input ->
                val buffer = ByteArray(BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(
                        buffer,
                        0,
                        read,
                    )
                }
            }
        }

        val request = Request.Builder()
            .url(url)
            .apply {
                if (existingBytes > 0L) {
                    header(
                        "Range",
                        "bytes=$existingBytes-",
                    )
                }
            }
            .build()

        client.newCall(request).execute().use { resp ->
            if (resp.code != 200 && resp.code != 206) error("HTTP ${resp.code}")
            val serverResumed = resp.code == 206 && existingBytes > 0L
            if (!serverResumed && existingBytes > 0L) {
                // Server ignored the range request: start from scratch.
                tmpFile.delete()
                existingBytes = 0L
                digest.reset()
            }
            val body = resp.body ?: error("Empty response body")
            val totalBytes =
                if (serverResumed) {
                    expectedSize
                } else {
                    body.contentLength().takeIf { it > 0L } ?: expectedSize
                }

            body.byteStream().use { input ->
                FileOutputStream(
                    tmpFile,
                    serverResumed,
                ).use { output ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    var downloaded = existingBytes
                    var lastEmitMs = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(
                            buffer,
                            0,
                            read,
                        )
                        digest.update(
                            buffer,
                            0,
                            read,
                        )
                        downloaded += read
                        if (trackProgress) {
                            val now = System.currentTimeMillis()
                            if (now - lastEmitMs > 150L) {
                                lastEmitMs = now
                                val percent = ((downloaded * 100L) / totalBytes).toInt().coerceIn(
                                    1,
                                    99,
                                )
                                _state.value = _state.value.copy(
                                    progressPercent = percent,
                                    downloadedMb = downloaded / 1_048_576f,
                                    totalMb = totalBytes / 1_048_576f,
                                )
                            }
                        }
                    }
                    output.flush()
                }
            }
        }

        val actualSize = tmpFile.length()
        if (actualSize != expectedSize) {
            tmpFile.delete()
            error("ขนาดไฟล์ไม่ถูกต้อง ($actualSize/$expectedSize ไบต์) กรุณาลองใหม่")
        }
        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actualSha.equals(
                expectedSha256,
                ignoreCase = true,
            )
        ) {
            tmpFile.delete()
            error("ไฟล์โมเดลเสียหาย (SHA-256 ไม่ตรง) กรุณาลองใหม่")
        }

        if (finalFile.exists()) finalFile.delete()
        if (!tmpFile.renameTo(finalFile)) {
            tmpFile.copyTo(
                finalFile,
                overwrite = true,
            )
            tmpFile.delete()
        }
    }
}

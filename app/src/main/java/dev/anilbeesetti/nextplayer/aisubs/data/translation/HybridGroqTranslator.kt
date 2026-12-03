package dev.anilbeesetti.nextplayer.aisubs.data.translation

import dev.anilbeesetti.nextplayer.aisubs.data.settings.ApiKeySettingsStore
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SubtitleCue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

fun interface LocalOfflineTranslator {
    suspend fun translateLine(sourceText: String): String?
}

class HybridGroqTranslator(
    private val settingsStore: ApiKeySettingsStore,
    private val offlineTranslator: LocalOfflineTranslator? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mediaType = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(
            5,
            TimeUnit.SECONDS,
        )
        .readTimeout(
            12,
            TimeUnit.SECONDS,
        )
        .build()

    /** Last HTTP status from a translation API call (-1 = network/parse error). For diagnostics. */
    @Volatile var lastHttpCode: Int = 0
        private set

    private val groqRoundRobin = AtomicInteger(0)
    private val fallbackRoundRobin = AtomicInteger(0)
    private val keyCooldownUntilMs = ConcurrentHashMap<String, Long>()

    private companion object {
        const val MAX_RETRIES = 2
        const val RETRY_BASE_DELAY_MS = 400L
    }

    private val refusalMarkers = listOf(
        "cannot fulfill",
        "cannot translate",
        "i cannot",
        "as an ai",
        "inappropriate",
        "explicit content",
        "ขออภัย",
        "ไม่สามารถแปล",
    )

    suspend fun translateBatchWithFallback(
        batch: List<SubtitleCue>,
        previousContextLines: List<String> = emptyList(),
    ): Map<Int, String> = withContext(Dispatchers.IO) {
        if (batch.isEmpty()) return@withContext emptyMap()
        val result = mutableMapOf<Int, String>()

        // ชั้นที่ 1: หมุนเวียนคีย์ Groq (Multi-Key Round-Robin + สลับคีย์ทันทีเมื่อเจอ HTTP 429)
        val groqKeys = settingsStore.getParsedGroqKeys()
        if (groqKeys.isNotEmpty()) {
            val groqOut = callWithKeyRotation(
                keys = groqKeys,
                counter = groqRoundRobin,
                url = "https://api.groq.com/openai/v1/chat/completions",
                model = settingsStore.getGroqModel(),
                disableGroqReasoning = settingsStore.getGroqModel().contains(
                    "qwen",
                    ignoreCase = true,
                ),
                cues = batch,
                contextLines = previousContextLines,
            )
            result.putAll(groqOut)
        }

        val missingAfterGroq = batch.filter { !result.containsKey(it.id) }
        if (missingAfterGroq.isEmpty()) return@withContext result

        // ชั้นที่ 2: คีย์สำรอง 18+ Uncensored (เช่น OpenRouter)
        val fb = settingsStore.getFallbackConfig()
        if (fb.apiKeys.isNotEmpty() && fb.modelId.isNotBlank()) {
            val fbOut = callWithKeyRotation(
                keys = fb.apiKeys,
                counter = fallbackRoundRobin,
                url = fb.endpointUrl,
                model = fb.modelId,
                disableGroqReasoning = false,
                cues = missingAfterGroq,
                contextLines = previousContextLines,
            )
            result.putAll(fbOut)
        }

        // ชั้นที่ 3: Google ML Kit บนเครื่อง (ไม่มีการปฏิเสธคำแปล 100%)
        val stillMissing = batch.filter { !result.containsKey(it.id) }
        if (stillMissing.isNotEmpty() && offlineTranslator != null) {
            for (cue in stillMissing) {
                offlineTranslator.translateLine(cue.sourceText)?.takeIf { it.isNotBlank() }?.let {
                    result[cue.id] = it
                }
            }
        }
        result
    }

    /**
     * Sends one tiny request to Groq and (if configured) the fallback; returns a human-readable
     * report.
     */
    suspend fun testConnection(): String = withContext(Dispatchers.IO) {
        val sample = listOf(
            SubtitleCue(
                0,
                0L,
                1000L,
                "こんにちは",
            ),
        )
        val lines = mutableListOf<String>()
        val groqKeys = settingsStore.getParsedGroqKeys()
        if (groqKeys.isEmpty()) {
            lines += "Groq: ยังไม่ได้ใส่ key"
        } else {
            val model = settingsStore.getGroqModel()
            val (code, out) = executeSingleRequest(
                "https://api.groq.com/openai/v1/chat/completions",
                groqKeys.first(),
                model,
                model.contains(
                    "qwen",
                    ignoreCase = true,
                ),
                sample,
                emptyList(),
            )
            lines +=
                "Groq ($model): " +
                if (out.isNotEmpty()) "OK → ${out.values.first()}" else "ล้มเหลว HTTP $code"
        }
        val fb = settingsStore.getFallbackConfig()
        if (fb.apiKeys.isEmpty() || fb.modelId.isBlank()) {
            lines += "Fallback: ยังไม่ได้ตั้งค่า"
        } else {
            val (code, out) = executeSingleRequest(
                fb.endpointUrl,
                fb.apiKeys.first(),
                fb.modelId,
                false,
                sample,
                emptyList(),
            )
            lines +=
                "Fallback (${fb.modelId}): " +
                if (out.isNotEmpty()) "OK → ${out.values.first()}" else "ล้มเหลว HTTP $code"
        }
        lines.joinToString("\n")
    }

    private suspend fun callWithKeyRotation(
        keys: List<String>,
        counter: AtomicInteger,
        url: String,
        model: String,
        disableGroqReasoning: Boolean,
        cues: List<SubtitleCue>,
        contextLines: List<String>,
    ): Map<Int, String> {
        val now = System.currentTimeMillis()
        // Drop stale cooldowns so the map cannot grow forever when keys are replaced.
        if (keyCooldownUntilMs.size > 16) keyCooldownUntilMs.entries.removeIf { it.value < now }
        val total = keys.size
        val startIdx = (counter.getAndIncrement() and Int.MAX_VALUE) % total

        for (attempt in 0 until total) {
            val key = keys[(startIdx + attempt) % total]
            val cooldownUntil = keyCooldownUntilMs[key] ?: 0L
            if (now < cooldownUntil && total > 1) continue

            val (httpCode, parsedMap) = executeWithRetry(
                url,
                key,
                model,
                disableGroqReasoning,
                cues,
                contextLines,
            )
            lastHttpCode = httpCode
            if (httpCode == 429) {
                // พักคีย์ที่ติด Rate Limit 60 วินาที แล้ววนไปลองคีย์ตัวถัดไปทันที
                keyCooldownUntilMs[key] = System.currentTimeMillis() + 60_000L
                continue
            }
            if (parsedMap.isNotEmpty()) return parsedMap
        }
        return emptyMap()
    }

    /**
     * One retry ladder per key: network failures (-1) and 5xx are transient, so back off briefly
     * before giving up. 4xx (bad key, bad model, refusal) must not be retried.
     */
    private suspend fun executeWithRetry(
        url: String,
        key: String,
        model: String,
        disableGroqReasoning: Boolean,
        cues: List<SubtitleCue>,
        contextLines: List<String>,
    ): Pair<Int, Map<Int, String>> {
        var backoffMs = RETRY_BASE_DELAY_MS
        var result = executeSingleRequest(
            url,
            key,
            model,
            disableGroqReasoning,
            cues,
            contextLines,
        )
        repeat(MAX_RETRIES) {
            val transient = result.first == -1 || result.first >= 500
            if (!transient || result.second.isNotEmpty()) return result
            delay(backoffMs)
            backoffMs *= 2
            result = executeSingleRequest(
                url,
                key,
                model,
                disableGroqReasoning,
                cues,
                contextLines,
            )
        }
        return result
    }

    private fun executeSingleRequest(
        url: String,
        key: String,
        model: String,
        disableGroqReasoning: Boolean,
        cues: List<SubtitleCue>,
        contextLines: List<String>,
    ): Pair<Int, Map<Int, String>> = runCatching {
        val inputObj = buildJsonObject {
            cues.forEach {
                put(
                    it.id.toString(),
                    it.sourceText,
                )
            }
        }.toString()
        val ctx = if (contextLines.isNotEmpty()) {
            "Context:\n" +
                contextLines.takeLast(3).joinToString("\n") +
                "\n\n"
        } else {
            ""
        }
        // The custom prompt only sets style/tone; the JSON contract is always appended so parsing
        // keeps working.
        val jsonContract =
            "\nReturn valid JSON with identical keys only " +
                "(same keys as the input object, values are the Thai translations).\n\n"
        val prompt = settingsStore.getCustomPrompt() + jsonContract + ctx + inputObj

        val bodyJson = buildJsonObject {
            put(
                "model",
                model,
            )
            if (disableGroqReasoning) {
                put(
                    "reasoning_effort",
                    "none",
                )
            }
            put(
                "temperature",
                0.4,
            )
            put(
                "top_p",
                0.8,
            )
            put(
                "max_completion_tokens",
                1024,
            )
            putJsonObject("response_format") {
                put(
                    "type",
                    "json_object",
                )
            }
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put(
                                "role",
                                "user",
                            )
                            put(
                                "content",
                                prompt,
                            )
                        },
                    )
                },
            )
        }.toString()

        val req = Request.Builder()
            .url(url)
            .addHeader(
                "Authorization",
                "Bearer $key",
            )
            .post(bodyJson.toRequestBody(mediaType))
            .build()

        client.newCall(req).execute().use { resp ->
            val code = resp.code
            if (!resp.isSuccessful) {
                return Pair(
                    code,
                    emptyMap(),
                )
            }
            val raw = resp.body?.string() ?: return Pair(
                code,
                emptyMap(),
            )
            val content = json.parseToJsonElement(raw).jsonObject["choices"]
                ?.jsonArray?.firstOrNull()?.jsonObject?.get("message")
                ?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
                ?: return Pair(
                    code,
                    emptyMap(),
                )

            val cleaned = content.trim().removePrefix(
                "```json",
            ).removePrefix("```").removeSuffix("```").trim()
            val parsed = json.parseToJsonElement(cleaned).jsonObject
            val valid = buildMap {
                for (c in cues) {
                    val v = parsed[c.id.toString()]?.jsonPrimitive?.contentOrNull?.trim()
                    if (!v.isNullOrBlank() && refusalMarkers.none { v.lowercase().contains(it) }) {
                        put(
                            c.id,
                            v,
                        )
                    }
                }
            }
            Pair(
                code,
                valid,
            )
        }
    }.getOrDefault(
        Pair(
            -1,
            emptyMap(),
        ),
    )
}

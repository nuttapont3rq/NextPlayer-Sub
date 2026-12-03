package dev.anilbeesetti.nextplayer.aisubs

import dev.anilbeesetti.nextplayer.aisubs.data.settings.ApiKeySettingsStore
import dev.anilbeesetti.nextplayer.aisubs.data.translation.HybridGroqTranslator
import dev.anilbeesetti.nextplayer.aisubs.data.translation.LocalOfflineTranslator
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SubtitleCue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class HybridGroqTranslatorTest {

    private lateinit var server: MockWebServer
    private lateinit var store: ApiKeySettingsStore

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = ApiKeySettingsStore(RuntimeEnvironment.getApplication())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun configureFallback(keys: String = "fallback-key-123456") = store.saveSettings(
        groqKeysRaw = "",
        groqModel = "",
        fallbackKeysRaw = keys,
        fallbackModel = "test-model",
        fallbackUrl = server.url("/v1/chat/completions").toString(),
        customPrompt = "",
        contextPreset = "GENERAL_MEDIA",
        glossary = "",
        extraPrompt = "",
    )

    private fun completion(content: String) = MockResponse()
        .setResponseCode(200)
        .setHeader(
            "Content-Type",
            "application/json",
        )
        .setBody(
            """{"choices":[{"message":{"content":${content.jsonString()}}}]}""",
        )

    private fun String.jsonString() = buildString {
        append('"')
        for (ch in this@jsonString) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                else -> append(ch)
            }
        }
        append('"')
    }

    @Test
    fun `translates through the configured fallback endpoint`() = runBlocking {
        configureFallback()
        server.enqueue(completion("""{"7":"สวัสดี"}"""))

        val result = HybridGroqTranslator(store)
            .translateBatchWithFallback(
                listOf(
                    SubtitleCue(
                        7,
                        0L,
                        1_000L,
                        "こんにちは",
                    ),
                ),
            )

        assertEquals(
            "สวัสดี",
            result[7],
        )
        val request = server.takeRequest()
        assertTrue(
            request.path!!.endsWith("/v1/chat/completions"),
        )
        assertEquals(
            "Bearer fallback-key-123456",
            request.getHeader("Authorization"),
        )
    }

    @Test
    fun `refusal text is dropped instead of being shown as a translation`() = runBlocking {
        configureFallback()
        server.enqueue(completion("""{"7":"I cannot translate this content"}"""))

        val translator = HybridGroqTranslator(store)
        val result = translator.translateBatchWithFallback(
            listOf(
                SubtitleCue(
                    7,
                    0L,
                    1_000L,
                    "こんにちは",
                ),
            ),
        )

        assertTrue(result.isEmpty())
        assertEquals(
            200,
            translator.lastHttpCode,
        )
    }

    @Test
    fun `a rate limited key is replaced by the next one`() = runBlocking {
        configureFallback(keys = "aaaaaaaaaaaa,bbbbbbbbbbbb")
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(completion("""{"1":"ราตรีสวัสดิ์"}"""))

        val translator = HybridGroqTranslator(store)
        val result = translator.translateBatchWithFallback(
            listOf(
                SubtitleCue(
                    1,
                    0L,
                    1_000L,
                    "おやすみ",
                ),
            ),
        )

        assertEquals(
            "ราตรีสวัสดิ์",
            result[1],
        )
        assertEquals(
            2,
            server.requestCount,
        )
    }

    @Test
    fun `offline translator covers the lines the cloud could not translate`() = runBlocking {
        configureFallback()
        server.enqueue(completion("""{"1":"ไม่สามารถแปลได้"}"""))

        val offline = LocalOfflineTranslator {
            "แปลบนเครื่อง"
        }
        val hybrid = HybridGroqTranslator(
            store,
            offline,
        )
        val result = hybrid.translateBatchWithFallback(
            listOf(
                SubtitleCue(
                    1,
                    0L,
                    1_000L,
                    "こんにちは",
                ),
            ),
        )

        assertEquals(
            "แปลบนเครื่อง",
            result[1],
        )
    }
}

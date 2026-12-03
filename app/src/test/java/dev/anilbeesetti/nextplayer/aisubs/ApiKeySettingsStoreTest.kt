package dev.anilbeesetti.nextplayer.aisubs

import dev.anilbeesetti.nextplayer.aisubs.data.settings.ApiKeySettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ApiKeySettingsStoreTest {

    private val store = ApiKeySettingsStore(RuntimeEnvironment.getApplication())

    private fun save(groqKeys: String, fallbackKeys: String = "", glossary: String = "") =
        store.saveSettings(
            groqKeysRaw = groqKeys,
            groqModel = "qwen/qwen3.8-27b",
            fallbackKeysRaw = fallbackKeys,
            fallbackModel = "qwen/qwen-2.5-72b-instruct",
            fallbackUrl = "https://openrouter.ai/api/v1/chat/completions",
            customPrompt = "",
            contextPreset = "GENERAL_MEDIA",
            glossary = glossary,
            extraPrompt = "",
        )

    @Test
    fun `keys are split on commas, newlines, spaces and semicolons`() {
        save(groqKeys = "gsk_aaaaaaaaaaaa,gsk_bbbbbbbbbbbb\n gsk_cccccccccccc;gsk_dddddddddddd")

        assertEquals(
            listOf(
                "gsk_aaaaaaaaaaaa",
                "gsk_bbbbbbbbbbbb",
                "gsk_cccccccccccc",
                "gsk_dddddddddddd",
            ),
            store.getParsedGroqKeys(),
        )
    }

    @Test
    fun `duplicates and short fragments are dropped`() {
        save(groqKeys = "gsk_aaaaaaaaaaaa gsk_aaaaaaaaaaaa short gsk_bbbbbbbbbbbb")

        assertEquals(
            listOf(
                "gsk_aaaaaaaaaaaa",
                "gsk_bbbbbbbbbbbb",
            ),
            store.getParsedGroqKeys(),
        )
    }

    @Test
    fun `empty settings mean no keys instead of a placeholder`() {
        save(groqKeys = "   ")

        assertTrue(store.getParsedGroqKeys().isEmpty())
        assertTrue(store.getFallbackConfig().apiKeys.isEmpty())
    }

    @Test
    fun `glossary pairs are appended to the translation prompt`() {
        save(
            groqKeys = "gsk_aaaaaaaaaaaa",
            glossary = "先輩=รุ่นพี่\nไม่ถูกต้อง\n後輩=รุ่นน้อง",
        )

        val prompt = store.getCustomPrompt()

        assertTrue(prompt.contains("先輩 -> รุ่นพี่"))
        assertTrue(prompt.contains("後輩 -> รุ่นน้อง"))
        assertTrue(!prompt.contains("ไม่ถูกต้อง"))
    }

    @Test
    fun `fallback defaults survive an empty configuration`() {
        save(groqKeys = "")

        val config = store.getFallbackConfig()
        assertTrue(config.modelId.isNotBlank())
        assertTrue(config.endpointUrl.startsWith("https://"))
    }
}

package dev.anilbeesetti.nextplayer.aisubs

import dev.anilbeesetti.nextplayer.aisubs.domain.model.SrtCacheManager
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SubtitleCue
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SrtCacheManagerTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun cue(id: Int, start: Long, end: Long, source: String, translated: String? = null) =
        SubtitleCue(
            id = id,
            startMs = start,
            endMs = end,
            sourceText = source,
            translatedText = translated,
        )

    @Test
    fun `export then load keeps timing and both text lines`() {
        val file = File(
            temporaryFolder.root,
            "cache.srt",
        )
        val cues = listOf(
            cue(
                1,
                1_000L,
                2_500L,
                "こんにちは",
                "สวัสดี",
            ),
            cue(
                2,
                3_000L,
                4_000L,
                "おやすみ",
                "ราตรีสวัสดิ์",
            ),
        )

        SrtCacheManager.exportToSrt(
            cues,
            file,
        )
        val restored = SrtCacheManager.loadFromSrt(file)

        assertEquals(
            2,
            restored.size,
        )
        assertEquals(
            1_000L,
            restored[0].startMs,
        )
        assertEquals(
            2_500L,
            restored[0].endMs,
        )
        assertEquals(
            "こんにちは",
            restored[0].sourceText,
        )
        assertEquals(
            "สวัสดี",
            restored[0].translatedText,
        )
        assertEquals(
            "ราตรีสวัสดิ์",
            restored[1].translatedText,
        )
    }

    @Test
    fun `export writes cues in start order even when the list is unsorted`() {
        val file = File(
            temporaryFolder.root,
            "sorted.srt",
        )
        val cues = listOf(
            cue(
                2,
                5_000L,
                6_000L,
                "second",
            ),
            cue(
                1,
                1_000L,
                2_000L,
                "first",
            ),
        )

        SrtCacheManager.exportToSrt(
            cues,
            file,
        )
        val restored = SrtCacheManager.loadFromSrt(file)

        assertEquals(
            listOf(
                "first",
                "second",
            ),
            restored.map { it.sourceText },
        )
    }

    @Test
    fun `load ignores blocks without a valid time range`() {
        val file = File(
            temporaryFolder.root,
            "broken.srt",
        )
        file.writeText(
            """
            not a subtitle block

            1
            00:00:01,000 --> 00:00:02,000
            สวัสดี
            こんにちは
            """.trimIndent(),
        )

        val restored = SrtCacheManager.loadFromSrt(file)

        assertEquals(
            1,
            restored.size,
        )
        assertEquals(
            "สวัสดี",
            restored[0].translatedText,
        )
    }

    @Test
    fun `load of a missing file returns an empty list`() {
        assertTrue(
            SrtCacheManager.loadFromSrt(
                File(
                    temporaryFolder.root,
                    "absent.srt",
                ),
            ).isEmpty(),
        )
    }
}

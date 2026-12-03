package dev.anilbeesetti.nextplayer.aisubs

import dev.anilbeesetti.nextplayer.aisubs.batch.SrtFormat
import dev.anilbeesetti.nextplayer.aisubs.batch.SrtSaver
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SubtitleCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SrtSaverTest {

    private val cues = listOf(
        SubtitleCue(
            1,
            1_000L,
            2_000L,
            "こんにちは",
            "สวัสดี",
        ),
        SubtitleCue(
            2,
            3_000L,
            4_000L,
            "まだ翻訳なし",
            null,
        ),
    )

    @Test
    fun `dual format writes the translation above the source line`() {
        val text = SrtSaver.build(
            cues,
            SrtFormat.DUAL,
        )

        assertTrue(text.contains("สวัสดี\nこんにちは"))
        // Untranslated cues fall back to the source line only.
        assertTrue(text.contains("まだ翻訳なし"))
    }

    @Test
    fun `thai only format never emits the source text`() {
        val text = SrtSaver.build(
            cues,
            SrtFormat.THAI_ONLY,
        )

        assertTrue(text.contains("สวัสดี"))
        assertFalse(text.contains("こんにちは"))
        // No translation available: keep the source so the line is not lost.
        assertTrue(text.contains("まだ翻訳なし"))
    }

    @Test
    fun `source only format ignores translations`() {
        val text = SrtSaver.build(
            cues,
            SrtFormat.SOURCE_ONLY,
        )

        assertTrue(text.contains("こんにちは"))
        assertFalse(text.contains("สวัสดี"))
    }

    @Test
    fun `blank cues are skipped and numbering stays contiguous`() {
        val empty = listOf(
            SubtitleCue(
                1,
                0L,
                1_000L,
                "   ",
                null,
            ),
            SubtitleCue(
                2,
                1_000L,
                2_000L,
                "มีข้อความ",
                "มีคำแปล",
            ),
        )

        val text = SrtSaver.build(
            empty,
            SrtFormat.DUAL,
        )

        assertTrue(text.startsWith("1\n"))
        assertTrue(text.contains("00:00:01,000 --> 00:00:02,000"))
        assertFalse(text.contains("00:00:00,000 --> 00:00:01,000"))
    }
}

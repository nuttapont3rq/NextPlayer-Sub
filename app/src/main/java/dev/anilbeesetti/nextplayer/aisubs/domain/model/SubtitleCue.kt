package dev.anilbeesetti.nextplayer.aisubs.domain.model

import java.io.File
import java.util.Locale

data class SubtitleCue(
    val id: Int,
    val startMs: Long,
    val endMs: Long,
    val sourceText: String,
    val translatedText: String? = null,
)

enum class SubtitleDisplayMode(val label: String) {
    DUAL("2 ภาษา (ไทย+CJK)"),
    THAI_ONLY("ไทยล้วน"),
    SOURCE_ONLY("ต้นฉบับ CJK"),
    OFF("ปิดซับ"),
}

object SrtCacheManager {
    fun exportToSrt(cues: List<SubtitleCue>, outputFile: File) {
        val text = buildString {
            cues.sortedBy { it.startMs }.forEachIndexed { idx, cue ->
                appendLine(idx + 1)
                appendLine("${formatTime(cue.startMs)} --> ${formatTime(cue.endMs)}")
                appendLine(cue.translatedText ?: cue.sourceText)
                appendLine(cue.sourceText)
                appendLine()
            }
        }
        outputFile.writeText(text)
    }

    /**
     * Tolerant reader: the index line is optional, the timing line is found by searching, and any
     * number of text lines is joined (translation first, then the source), so hand-edited files and
     * multi-line cues survive a round trip.
     */
    fun loadFromSrt(file: File): List<SubtitleCue> {
        if (!file.exists()) return emptyList()
        val blocks = file.readText().replace(
            "\r\n",
            "\n",
        ).split(Regex("\\n\\s*\\n"))
        val list = mutableListOf<SubtitleCue>()
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.dropLastWhile { it.isEmpty() }
            val timingIndex = lines.indexOfFirst { it.contains("-->") }
            if (timingIndex < 0) continue
            val parts = lines[timingIndex].split("-->")
            if (parts.size != 2) continue
            val start = parseTime(parts[0].trim())
            val end = parseTime(parts[1].trim())
            val text = lines.drop(timingIndex + 1).filter { it.isNotEmpty() }
            if (text.isEmpty() || end <= start) continue
            val translated = text.first()
            val source = if (text.size > 1) text.drop(1).joinToString("\n") else translated
            list.add(
                SubtitleCue(
                    start.toInt(),
                    start,
                    end,
                    source,
                    translated,
                ),
            )
        }
        return list
    }

    private fun formatTime(ms: Long): String {
        val h = ms / 3_600_000
        val m = (ms % 3_600_000) / 60_000
        val s = (ms % 60_000) / 1_000
        val milli = ms % 1_000
        return String.format(
            Locale.US,
            "%02d:%02d:%02d,%03d",
            h,
            m,
            s,
            milli,
        )
    }

    private fun parseTime(raw: String): Long = runCatching {
        val clean = raw.replace(
            ',',
            ':',
        )
        val p = clean.split(':')
        p[0].toLong() * 3_600_000L + p[1].toLong() * 60_000L + p[2].toLong() * 1_000L +
            p[3].toLong()
    }.getOrDefault(0L)
}

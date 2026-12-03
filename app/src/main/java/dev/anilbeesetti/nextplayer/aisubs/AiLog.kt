package dev.anilbeesetti.nextplayer.aisubs

import android.content.Context
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** In-memory ring buffer (+ best-effort file) of AI subtitle events, shown in the log screen. */
object AiLog {
    private const val MAX_LINES = 500

    // DateTimeFormatter is immutable/thread-safe, unlike SimpleDateFormat.
    private val fmt = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    @Volatile
    var file: File? = null

    fun init(context: Context) {
        if (file == null) {
            file = File(
                context.filesDir,
                "ai_log.txt",
            )
        }
    }

    fun log(level: String, msg: String) {
        val line = "${LocalTime.now().format(fmt)} $level $msg"
        _lines.update { (it + line).takeLast(MAX_LINES) }
        runCatching {
            file?.let { f ->
                if (f.length() > 512_000) f.writeText("")
                f.appendText(line + "\n")
            }
        }
    }

    fun i(msg: String) = log(
        "I",
        msg,
    )

    fun e(msg: String) = log(
        "E",
        msg,
    )

    fun clear() {
        _lines.value = emptyList()
        runCatching { file?.writeText("") }
    }

    fun text(): String = _lines.value.joinToString("\n")
}

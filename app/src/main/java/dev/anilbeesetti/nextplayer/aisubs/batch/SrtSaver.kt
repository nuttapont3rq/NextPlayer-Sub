package dev.anilbeesetti.nextplayer.aisubs.batch

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SubtitleCue
import java.io.File
import java.util.Locale

enum class SrtFormat(val label: String) {
    DUAL("2 บรรทัด (ไทย + ต้นฉบับ)"),
    THAI_ONLY("ไทยล้วน"),
    SOURCE_ONLY("ต้นฉบับล้วน"),
}

enum class SaveMode(val label: String) {
    BESIDE_VIDEO("ข้างไฟล์วิดีโอ (ถ้าเขียนไม่ได้จะเซฟที่ Download)"),
    DOWNLOADS("โฟลเดอร์ Download/NextSub"),
    CUSTOM_FOLDER("โฟลเดอร์ที่เลือกเอง"),
}

/** Batch settings: SRT content format, where to save, and whether to save automatically. */
class BatchPrefs(context: Context) {
    private val prefs = context.getSharedPreferences(
        "ai_batch",
        Context.MODE_PRIVATE,
    )

    var format: SrtFormat
        get() = runCatching {
            SrtFormat.valueOf(
                prefs.getString(
                    "format",
                    null,
                ) ?: "",
            )
        }
            .getOrDefault(SrtFormat.DUAL)
        set(v) = prefs.edit().putString(
            "format",
            v.name,
        ).apply()

    var saveMode: SaveMode
        get() = runCatching {
            SaveMode.valueOf(
                prefs.getString(
                    "save_mode",
                    null,
                ) ?: "",
            )
        }
            .getOrDefault(SaveMode.BESIDE_VIDEO)
        set(v) = prefs.edit().putString(
            "save_mode",
            v.name,
        ).apply()

    /** Persisted SAF tree uri chosen by the user for [SaveMode.CUSTOM_FOLDER]. */
    var customTreeUri: String?
        get() = prefs.getString(
            "custom_tree",
            null,
        )
        set(v) = prefs.edit().putString(
            "custom_tree",
            v,
        ).apply()

    /** Only run the queue on an unmetered (Wi-Fi) network. */
    var wifiOnly: Boolean
        get() = prefs.getBoolean(
            "wifi_only",
            false,
        )
        set(v) = prefs.edit().putBoolean(
            "wifi_only",
            v,
        ).apply()

    var autoSave: Boolean
        get() = prefs.getBoolean(
            "auto_save",
            true,
        )
        set(v) = prefs.edit().putBoolean(
            "auto_save",
            v,
        ).apply()
}

object SrtSaver {

    fun build(cues: List<SubtitleCue>, format: SrtFormat): String = buildString {
        var n = 0
        for (cue in cues.sortedBy { it.startMs }) {
            val thai = cue.translatedText?.takeIf { it.isNotBlank() }
            val text = when (format) {
                SrtFormat.THAI_ONLY -> thai ?: cue.sourceText

                SrtFormat.SOURCE_ONLY -> cue.sourceText

                SrtFormat.DUAL -> if (thai != null &&
                    thai != cue.sourceText
                ) {
                    "$thai\n${cue.sourceText}"
                } else {
                    cue.sourceText
                }
            }
            if (text.isBlank()) continue
            n++
            appendLine(n)
            appendLine("${time(cue.startMs)} --> ${time(cue.endMs)}")
            appendLine(text)
            appendLine()
        }
    }

    /**
     * Writes the SRT and returns where it went (a human-readable path).
     * BESIDE_VIDEO needs the real file path (MediaStore videos) and "All files access"; otherwise it
     * falls back to Download/NextSub and says so in the returned text.
     */
    fun save(
        context: Context,
        videoUri: Uri,
        displayName: String,
        cues: List<SubtitleCue>,
        format: SrtFormat,
        mode: SaveMode,
        customTreeUri: String? = null,
    ): Result<String> = runCatching {
        val text = build(
            cues,
            format,
        )
        require(text.isNotBlank()) { "ไม่มีซับให้บันทึก" }
        val base = displayName.substringBeforeLast(
            '.',
            displayName,
        ).ifBlank { "video" }
        val srtName = "$base.th.srt"

        var note = ""
        if (mode == SaveMode.CUSTOM_FOLDER) {
            if (customTreeUri.isNullOrBlank()) {
                note = " (ยังไม่ได้เลือกโฟลเดอร์ จึงเซฟที่ Download)"
            } else {
                return@runCatching saveToTree(
                    context,
                    Uri.parse(customTreeUri),
                    srtName,
                    text,
                )
            }
        }
        if (mode == SaveMode.BESIDE_VIDEO) {
            // No MANAGE_EXTERNAL_STORAGE: writing next to the video only works when the folder is
            // actually writable by this app (pre-scoped-storage devices, or a file path we own).
            // Anything else falls back to the public Download folder, which never needs a permission.
            val videoPath = queryPath(
                context,
                videoUri,
            )
            val writeFailure = runCatching {
                val out = File(
                    File(videoPath ?: error("no path")).parentFile,
                    srtName,
                )
                out.writeText(text)
                out.absolutePath
            }.getOrNull()
            if (writeFailure != null) return@runCatching writeFailure
            note = " (เขียนข้างไฟล์ไม่ได้ จึงเซฟที่ Download/NextSub)"
        }
        saveToDownloads(
            context,
            srtName,
            text,
        ) + note
    }

    private fun saveToTree(context: Context, tree: Uri, name: String, text: String): String {
        val resolver = context.contentResolver
        val docId = android.provider.DocumentsContract.getTreeDocumentId(tree)
        val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(
            tree,
            docId,
        )
        val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
            tree,
            docId,
        )
        val existing = resolver.query(
            children,
            arrayOf(
                android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
            null,
            null,
            null,
        )?.use { c ->
            var found: Uri? = null
            while (c.moveToNext()) {
                if (c.getString(1) == name) {
                    found = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                        tree,
                        c.getString(0),
                    )
                    break
                }
            }
            found
        }
        val target = existing
            ?: android.provider.DocumentsContract.createDocument(
                resolver,
                parent,
                "application/x-subrip",
                name,
            )
            ?: error("สร้างไฟล์ในโฟลเดอร์ที่เลือกไม่ได้")
        resolver.openOutputStream(
            target,
            "wt",
        )?.use { it.write(text.toByteArray()) }
            ?: error("เขียนไฟล์ไม่ได้")
        return "โฟลเดอร์ที่เลือก/$name"
    }

    private fun saveToDownloads(context: Context, name: String, text: String): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val relative = "${Environment.DIRECTORY_DOWNLOADS}/NextSub/"
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val existing = resolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                arrayOf(
                    name,
                    relative,
                ),
                null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    android.content.ContentUris.withAppendedId(
                        collection,
                        c.getLong(0),
                    )
                } else {
                    null
                }
            }
            val target = existing ?: resolver.insert(
                collection,
                ContentValues().apply {
                    put(
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        name,
                    )
                    put(
                        MediaStore.MediaColumns.MIME_TYPE,
                        "application/x-subrip",
                    )
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        relative,
                    )
                },
            ) ?: error("สร้างไฟล์ใน Download ไม่ได้")
            resolver.openOutputStream(
                target,
                "wt",
            )?.use { it.write(text.toByteArray()) }
                ?: error("เขียนไฟล์ไม่ได้")
            return "Download/NextSub/$name"
        }
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "NextSub",
        )
            .apply { mkdirs() }
        File(
            dir,
            name,
        ).writeText(text)
        return File(
            dir,
            name,
        ).absolutePath
    }

    @Suppress("DEPRECATION")
    private fun queryPath(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.path
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DATA),
                null,
                null,
                null,
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun time(ms: Long): String {
        val h = ms / 3_600_000
        val m = (ms % 3_600_000) / 60_000
        val s = (ms % 60_000) / 1_000
        return String.format(
            Locale.US,
            "%02d:%02d:%02d,%03d",
            h,
            m,
            s,
            ms % 1_000,
        )
    }
}

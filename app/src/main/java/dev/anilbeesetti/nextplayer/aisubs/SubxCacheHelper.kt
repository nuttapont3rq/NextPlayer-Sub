package dev.anilbeesetti.nextplayer.aisubs

import android.content.ContentValues
import android.content.Context
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SrtCacheManager
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SrtCacheRepository
import dev.anilbeesetti.nextplayer.aisubs.domain.model.SubtitleCue
import dev.anilbeesetti.nextplayer.feature.player.ai.AiCachedSubUi
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.Properties

object SubxCacheHelper {
    private fun dir(context: Context): File = File(
        context.noBackupFilesDir ?: context.filesDir,
        "subx_cache",
    ).apply { mkdirs() }

    fun hashOf(uri: Uri): String = MessageDigest.getInstance("SHA-256")
        .digest(uri.toString().toByteArray())
        .joinToString("") { "%02x".format(it) }
        .take(24)

    fun readBest(context: Context, uri: Uri): List<SubtitleCue> {
        val f = File(
            dir(context),
            "${hashOf(uri)}.srt",
        )
        if (f.exists() && f.length() > 10L) {
            val list = runCatching { SrtCacheManager.loadFromSrt(f) }.getOrDefault(emptyList())
            if (list.isNotEmpty()) return list
        }
        return SrtCacheRepository.read(
            context,
            uri,
        )
    }

    fun saveSnapshot(context: Context, uri: Uri, cues: List<SubtitleCue>, pct: Int, done: Boolean) {
        if (cues.isEmpty()) return
        runCatching {
            val h = hashOf(uri)
            val srt = File(
                dir(context),
                "$h.srt",
            )
            SrtCacheManager.exportToSrt(
                cues,
                srt,
            )
            SrtCacheRepository.write(
                context,
                uri,
                cues,
            )
            val props = Properties().apply {
                setProperty(
                    "name",
                    resolveName(
                        context,
                        uri,
                    ),
                )
                setProperty(
                    "cues",
                    cues.size.toString(),
                )
                setProperty(
                    "pct",
                    (
                        if (done) {
                            100
                        } else {
                            pct.coerceIn(
                                1,
                                99,
                            )
                        }
                        ).toString(),
                )
                setProperty(
                    "done",
                    done.toString(),
                )
            }
            File(
                dir(context),
                "$h.properties",
            ).outputStream().use {
                props.store(
                    it,
                    null,
                )
            }
        }
    }

    fun listUi(context: Context, activeUri: Uri?, activeCount: Int): List<AiCachedSubUi> =
        runCatching {
            val curHash = activeUri?.let { hashOf(it) }
            dir(context).listFiles { f -> f.extension == "srt" && f.length() > 10L }
                .orEmpty()
                .sortedByDescending { it.lastModified() }
                .mapNotNull { srt ->
                    val h = srt.nameWithoutExtension
                    val meta = File(
                        dir(context),
                        "$h.properties",
                    )
                    val p = Properties()
                    if (meta.exists()) runCatching { meta.inputStream().use { p.load(it) } }
                    val count = p.getProperty("cues")?.toIntOrNull()
                        ?: runCatching { SrtCacheManager.loadFromSrt(srt).size }.getOrDefault(0)
                    if (count <= 0) return@mapNotNull null
                    val mediaName = p.getProperty("name").orEmpty().ifBlank { "media_$h.mp4" }
                    AiCachedSubUi(
                        hash = h,
                        generatedFileName = "generated_$mediaName.[senseVoiceZhEnJaKoYueInt8].th.srt",
                        sizeLabel = String.format(
                            Locale.US,
                            "%.1fKB",
                            srt.length() / 1024.0,
                        ),
                        cueCount = count,
                        isLoaded = h == curHash && activeCount > 0,
                    )
                }
        }.getOrDefault(emptyList())

    fun loadByHash(context: Context, hash: String): List<SubtitleCue> {
        val f = File(
            dir(context),
            "$hash.srt",
        )
        return if (f.exists()) {
            runCatching {
                SrtCacheManager.loadFromSrt(f)
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }

    fun deleteByHash(context: Context, hash: String) {
        runCatching {
            File(
                dir(context),
                "$hash.srt",
            ).delete()
            File(
                dir(context),
                "$hash.properties",
            ).delete()
        }
    }

    fun export(
        context: Context,
        uri: Uri?,
        cues: List<SubtitleCue>,
        format: String,
    ): Triple<Boolean, String, Long> {
        if (cues.isEmpty()) {
            return Triple(
                false,
                "ยังไม่มีซับให้ส่งออก",
                0L,
            )
        }
        val name = if (uri != null) {
            resolveName(
                context,
                uri,
            )
        } else {
            "video"
        }
        val ext = format.lowercase(Locale.US)
        val outName = "generated_$name.[senseVoiceZhEnJaKoYueInt8].th_${System.currentTimeMillis() / 1000L}.$ext"
        val mime = when (ext) {
            "vtt" -> "text/vtt"
            "txt" -> "text/plain"
            "pdf" -> "application/pdf"
            else -> "application/x-subrip"
        }
        val bytes = when (ext) {
            "vtt" -> buildVtt(cues).toByteArray(Charsets.UTF_8)

            "txt" -> buildTxt(cues).toByteArray(Charsets.UTF_8)

            "pdf" -> buildPdf(
                name,
                cues,
            )

            else -> buildSrt(cues).toByteArray(Charsets.UTF_8)
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rel = "${Environment.DIRECTORY_DOWNLOADS}/SubXPlayer/Exports"
                val cv = ContentValues().apply {
                    put(
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        outName,
                    )
                    put(
                        MediaStore.MediaColumns.MIME_TYPE,
                        mime,
                    )
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        rel,
                    )
                }
                val dest =
                    context.contentResolver.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        cv,
                    )
                        ?: error("Insert failed")
                context.contentResolver.openOutputStream(dest)?.use { it.write(bytes) }
                Triple(
                    true,
                    "/storage/emulated/0/$rel/$outName",
                    bytes.size.toLong(),
                )
            } else {
                @Suppress("DEPRECATION")
                val d = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "SubXPlayer/Exports",
                ).apply { mkdirs() }
                val f = File(
                    d,
                    outName,
                ).apply { writeBytes(bytes) }
                Triple(
                    true,
                    f.absolutePath,
                    bytes.size.toLong(),
                )
            }
        }.getOrElse { e ->
            Triple(
                false,
                "Export failed: ${e.message}",
                0L,
            )
        }
    }

    private fun ts(ms: Long, dot: Boolean): String {
        val s = ms.coerceAtLeast(0L)
        val sep = if (dot) '.' else ','
        return String.format(
            Locale.US,
            "%02d:%02d:%02d%c%03d",
            s / 3_600_000L,
            (s % 3_600_000L) / 60_000L,
            (s % 60_000L) / 1_000L,
            sep,
            s % 1_000L,
        )
    }

    private fun buildSrt(cues: List<SubtitleCue>): String = buildString {
        cues.sortedBy { it.startMs }.forEachIndexed { i, c ->
            val b = listOfNotNull(
                c.translatedText?.trim()?.ifEmpty { null },
                c.sourceText.trim().ifEmpty { null },
            ).joinToString("\n")
            if (b.isNotEmpty()) {
                append(i + 1).append('\n')
                append(
                    ts(
                        c.startMs,
                        false,
                    ),
                ).append(
                    " --> ",
                ).append(
                    ts(
                        c.endMs.coerceAtLeast(c.startMs + 400L),
                        false,
                    ),
                ).append('\n')
                append(b).append("\n\n")
            }
        }
    }

    private fun buildVtt(cues: List<SubtitleCue>): String = buildString {
        append("WEBVTT\n\n")
        cues.sortedBy { it.startMs }.forEach { c ->
            val b = listOfNotNull(
                c.translatedText?.trim()?.ifEmpty { null },
                c.sourceText.trim().ifEmpty { null },
            ).joinToString("\n")
            if (b.isNotEmpty()) {
                append(
                    ts(
                        c.startMs,
                        true,
                    ),
                ).append(
                    " --> ",
                ).append(
                    ts(
                        c.endMs.coerceAtLeast(c.startMs + 400L),
                        true,
                    ),
                ).append('\n')
                append(b).append("\n\n")
            }
        }
    }

    private fun buildTxt(cues: List<SubtitleCue>): String = buildString {
        cues.sortedBy { it.startMs }.forEach { c ->
            c.translatedText?.trim()?.takeIf { it.isNotEmpty() }?.let { append(it).append('\n') }
            c.sourceText.trim().takeIf { it.isNotEmpty() }?.let { append(it).append('\n') }
            append('\n')
        }
    }

    private fun buildPdf(title: String, cues: List<SubtitleCue>): ByteArray {
        val doc = PdfDocument()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f }
        var pNum = 1
        var page = doc.startPage(
            PdfDocument.PageInfo.Builder(
                595,
                842,
                pNum,
            ).create(),
        )
        var y = 44f
        page.canvas.drawText(
            "Subtitles: $title",
            36f,
            y,
            paint,
        )
        y += 22f
        for (c in cues.sortedBy { it.startMs }) {
            if (y > 798f) {
                doc.finishPage(page)
                pNum += 1
                page = doc.startPage(
                    PdfDocument.PageInfo.Builder(
                        595,
                        842,
                        pNum,
                    ).create(),
                )
                y = 44f
            }
            val line = "[${ts(
                c.startMs,
                false,
            ).substringBefore(',')}] ${(c.translatedText ?: c.sourceText).take(85)}"
            page.canvas.drawText(
                line,
                36f,
                y,
                paint,
            )
            y += 16f
        }
        doc.finishPage(page)
        val bos = ByteArrayOutputStream()
        doc.writeTo(bos)
        doc.close()
        return bos.toByteArray()
    }

    private fun resolveName(context: Context, uri: Uri): String {
        if (uri.scheme == "content") {
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { c ->
                    if (c.moveToFirst()) {
                        c.getString(0)?.takeIf {
                            it.isNotBlank()
                        }?.let { return clean(it) }
                    }
                }
            }
        }
        return clean(uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "video" })
    }

    private fun clean(s: String): String = s.replace(
        Regex("[\\\\/:*?\"<>|]"),
        "_",
    ).trim().ifBlank {
        "video"
    }
}

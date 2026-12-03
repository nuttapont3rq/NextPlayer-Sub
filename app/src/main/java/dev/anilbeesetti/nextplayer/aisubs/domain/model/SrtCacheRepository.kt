package dev.anilbeesetti.nextplayer.aisubs.domain.model

import android.content.Context
import android.net.Uri
import java.io.File
import java.security.MessageDigest

/**
 * Single owner of the AI subtitle cache. The player engine and the background queue both read and
 * write the same `.srt` file, so the file naming (URI hash) lives here instead of being copied.
 */
object SrtCacheRepository {
    private const val DIRECTORY = "ai_srt"
    private const val HASH_LENGTH = 24

    fun fileFor(context: Context, uri: Uri): File {
        val dir = File(
            context.cacheDir,
            DIRECTORY,
        ).apply { mkdirs() }
        return File(
            dir,
            "${hashOf(uri)}.srt",
        )
    }

    fun read(context: Context, uri: Uri): List<SubtitleCue> = SrtCacheManager.loadFromSrt(
        fileFor(
            context,
            uri,
        ),
    )

    /** Best effort: a failed cache write must never break playback. */
    fun write(context: Context, uri: Uri, cues: List<SubtitleCue>) {
        if (cues.isEmpty()) return
        runCatching {
            SrtCacheManager.exportToSrt(
                cues,
                fileFor(
                    context,
                    uri,
                ),
            )
        }
    }

    fun invalidate(context: Context, uri: Uri) {
        runCatching {
            fileFor(
                context,
                uri,
            ).delete()
        }
    }

    private fun hashOf(uri: Uri): String = MessageDigest.getInstance("SHA-256")
        .digest(uri.toString().toByteArray())
        .joinToString("") { "%02x".format(it) }
        .take(HASH_LENGTH)
}

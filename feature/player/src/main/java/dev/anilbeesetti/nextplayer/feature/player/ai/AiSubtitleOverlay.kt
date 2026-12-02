package dev.anilbeesetti.nextplayer.feature.player.ai

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlin.math.abs
import kotlinx.coroutines.delay

private const val SEEK_JUMP_THRESHOLD_MS = 1500L

/** Statuses that mean "all good" – the status pill hides itself for these. */
private val QUIET_STATUS_PREFIXES = listOf("ซับพร้อม", "พร้อมเล่น", "โหลดซับจากแคช", "ปิดอยู่", "พร้อม")

/**
 * The video location, whichever way the (possibly remote) MediaController exposes it:
 * local configuration first, then request metadata, finally the media id (this app uses the URI
 * string as media id).
 */
internal fun MediaItem.aiSourceUri(): Uri? =
    localConfiguration?.uri
        ?: requestMetadata.mediaUri
        ?: mediaId.takeIf { it.isNotBlank() && it.contains(":") }?.toUri()

/**
 * Feeds the AI engine with playback position / video changes and draws the AI subtitle
 * (source + Thai) over the video. Switching on/off and all settings live in the player's top bar
 * button ("AI subtitles" panel), not here. Does nothing when no [AiSubtitleProvider] is registered.
 */
@Composable
fun AiSubtitleOverlay(player: Player?, modifier: Modifier = Modifier) {
    val provider = AiSubtitleHook.provider ?: return
    val enabled by provider.enabled.collectAsState()
    val cues by provider.cues.collectAsState()
    val status by provider.status.collectAsState()
    val display by provider.display.collectAsState()
    var positionMs by remember { mutableLongStateOf(0L) }

    // Runs on the main thread (Compose), so reading Player here is safe. The provider receives
    // plain numbers and hands them to background coroutines through its own thread-safe mirror.
    LaunchedEffect(player) {
        var lastUri: Uri? = null
        var lastPos = 0L
        while (true) {
            val p = player?.currentPosition ?: 0L
            val uri = player?.currentMediaItem?.aiSourceUri()
            if (uri != lastUri) {
                lastUri = uri
                provider.onPosition(p) // so a resumed video starts AI subtitles at the right place
                provider.onMediaChanged(uri)
            } else if (abs(p - lastPos) > SEEK_JUMP_THRESHOLD_MS) {
                provider.onSeek(p)
            }
            lastPos = p
            positionMs = p
            provider.onPosition(p)
            delay(100L)
        }
    }

    // Leaving the player: stop work for this video so enabling AI from Settings never processes a stale one.
    DisposableEffect(Unit) {
        onDispose { provider.onMediaChanged(null) }
    }

    val shownAt = positionMs - display.delayMs
    val cue = remember(cues, shownAt) {
        cues.firstOrNull { shownAt in it.startMs..it.endMs }
    }
    val weight = if (display.bold) FontWeight.Bold else FontWeight.Normal
    val background = if (display.outlineMode) Color.Transparent else Color.Black.copy(alpha = display.backgroundAlpha)
    val shadow = if (display.outlineMode) Shadow(Color.Black, Offset(2f, 2f), 6f) else null
    val density = LocalDensity.current
    val clipboard = LocalClipboardManager.current
    var inspectCue by remember { mutableStateOf<AiCue?>(null) }

    Box(modifier.fillMaxSize()) {
        if (enabled && status.isNotBlank() && QUIET_STATUS_PREFIXES.none { status.startsWith(it) }) {
            val problem = status.contains("HTTP") || status.contains("ผิดพลาด") || status.contains("ไม่ครบ")
            androidx.compose.foundation.layout.Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 72.dp, start = 96.dp, end = 96.dp)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "AI • $status",
                    color = if (problem) Color(0xFFFFBA49) else Color.White,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (problem) {
                    Text(
                        text = "  ลองใหม่",
                        color = Color(0xFF7EF4CC),
                        fontSize = 12.sp,
                        modifier = Modifier.clickable { provider.retranslate() },
                    )
                }
            }
        }

        val source = cue?.sourceText?.takeIf { display.showSource && it.isNotBlank() }
        val translated = cue?.translatedText?.takeIf { display.showTranslated && it.isNotBlank() }
        if (enabled && (source != null || translated != null)) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = display.bottomPaddingDp.dp)
                    .pointerInput(Unit) {
                        // Drag up/down to dodge burned-in subtitles; the position is saved.
                        detectVerticalDragGestures { _, dragAmount ->
                            val deltaDp = with(density) { dragAmount.toDp().value }
                            val current = provider.display.value
                            provider.updateDisplay(
                                current.copy(bottomPaddingDp = (current.bottomPaddingDp - deltaDp).coerceIn(0f, 260f)),
                            )
                        }
                    }
                    .clickable(enabled = player?.isPlaying == false) { inspectCue = cue }
                    .background(background, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Default: Thai (yellow) on top, original below; "sourceOnTop" flips it.
                val thaiLine = translated?.let { Triple(it, Color(0xFFFFEB3B), display.translatedSizeSp) }
                val sourceLine = source?.let { Triple(it, Color(0xFFE0E0E0), display.sourceSizeSp) }
                val ordered = if (display.sourceOnTop) {
                    listOfNotNull(sourceLine, thaiLine)
                } else {
                    listOfNotNull(thaiLine, sourceLine)
                }
                ordered.forEach { (text, color, size) ->
                    Text(
                        text = text,
                        color = color,
                        fontWeight = weight,
                        textAlign = TextAlign.Center,
                        style = TextStyle(fontSize = size.sp, shadow = shadow),
                    )
                }
            }
        }
    }

    inspectCue?.let { c ->
        AlertDialog(
            onDismissRequest = { inspectCue = null },
            title = { Text("ซับ AI ประโยคนี้") },
            text = {
                Column {
                    Text(c.sourceText)
                    c.translatedText?.let { Text(it, color = Color(0xFFFFB300)) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(
                        AnnotatedString(listOfNotNull(c.sourceText, c.translatedText).joinToString("\n")),
                    )
                    inspectCue = null
                }) { Text("คัดลอก") }
            },
            dismissButton = { TextButton(onClick = { inspectCue = null }) { Text("ปิด") } },
        )
    }
}

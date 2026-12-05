package dev.anilbeesetti.nextplayer.feature.player.ai

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiSubtitleOverlay(
    player: Player?,
    modifier: Modifier = Modifier,
) {
    val provider = AiSubtitleHook.provider ?: return
    val enabled by provider.enabled.collectAsState()
    val cues by provider.cues.collectAsState()
    val status by provider.status.collectAsState()
    val display by provider.display.collectAsState()
    val progress by AiSubtitleHook.progressPercent.collectAsState()
    val livePreview by AiSubtitleHook.livePreviewLine.collectAsState()
    val sheetOpen by AiSubtitleHook.subxSheetOpen.collectAsState()

    var currentPosMs by remember { mutableLongStateOf(0L) }
    var isPlaying by remember { mutableStateOf(false) }

    DisposableEffect(player, provider) {
        if (player == null) {
            onDispose { }
        } else {
            fun sync() {
                resolveMediaUri(player.currentMediaItem)?.let { provider.onMediaChanged(it) }
            }
            sync()
            isPlaying = player.isPlaying
            currentPosMs = player.currentPosition
            val listener = object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = sync()
                override fun onPlaybackStateChanged(playbackState: Int) = sync()
                override fun onIsPlayingChanged(playing: Boolean) {
                    isPlaying = playing
                    sync()
                }
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    currentPosMs = newPosition.positionMs
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                        provider.onSeek(newPosition.positionMs)
                    }
                }
            }
            player.addListener(listener)
            onDispose { player.removeListener(listener) }
        }
    }

    LaunchedEffect(player, enabled, isPlaying) {
        if (player == null) return@LaunchedEffect
        while (true) {
            resolveMediaUri(player.currentMediaItem)?.let { provider.onMediaChanged(it) }
            currentPosMs = player.currentPosition
            provider.onPosition(currentPosMs)
            delay(if (isPlaying) 100L else 450L)
        }
    }

    var showCachedSheet by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var exportedResult by remember { mutableStateOf<Triple<String, String, Long>?>(null) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val maxW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val maxH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val isPip = maxW < 620f || maxH < 420f
        val density = LocalDensity.current

        if (enabled && cues.isNotEmpty()) {
            val activeCue = remember(cues, currentPosMs, display.delayMs) {
                findCue(cues, currentPosMs - display.delayMs)
            }
            if (activeCue != null) {
                var posX by remember(display.posXFraction) { mutableStateOf(display.posXFraction) }
                var posY by remember(display.posYFraction) { mutableStateOf(display.posYFraction) }
                var boxW by remember(display.boxWidthFraction) { mutableStateOf(display.boxWidthFraction) }
                var scale by remember(display.fontScale) { mutableStateOf(display.fontScale) }

                val widthPx = maxW * boxW.coerceIn(0.32f, 0.96f)
                val widthDp = with(density) { widthPx.toDp() }
                val offX = ((maxW - widthPx) * posX.coerceIn(0f, 1f)).roundToInt()
                val offY = ((maxH * 0.88f) * posY.coerceIn(0.05f, 0.95f)).roundToInt()

                Box(
                    modifier = Modifier
                        .offset { IntOffset(offX, offY) }
                        .width(widthDp)
                        .pointerInput(maxW, maxH) {
                            detectDragGestures(
                                onDragEnd = {
                                    provider.updateDisplay(
                                        display.copy(
                                            posXFraction = posX,
                                            posYFraction = posY,
                                            boxWidthFraction = boxW,
                                            fontScale = scale,
                                        ),
                                    )
                                },
                            ) { ch, d ->
                                ch.consume()
                                posX = (posX + d.x / (maxW - widthPx).coerceAtLeast(1f)).coerceIn(0f, 1f)
                                posY = (posY + d.y / (maxH * 0.88f)).coerceIn(0.05f, 0.95f)
                            }
                        },
                ) {
                    val shadow = Shadow(Color.Black, Offset(2.2f, 2.2f), 7f)
                    val th = activeCue.translatedText?.takeIf { it.isNotBlank() }
                    val src = activeCue.sourceText.takeIf { it.isNotBlank() }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        if (display.showTranslated && th != null) {
                            Text(
                                text = th,
                                color = Color(0xFFFFEA00),
                                fontSize = (display.translatedSizeSp * scale * if (isPip) 0.72f else 1f).sp,
                                fontWeight = if (display.bold) FontWeight.Bold else FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                                style = TextStyle(shadow = shadow),
                            )
                        }
                        if (display.showSource && src != null && !isPip) {
                            Text(
                                text = src,
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = (display.sourceSizeSp * scale).sp,
                                textAlign = TextAlign.Center,
                                style = TextStyle(shadow = shadow),
                            )
                        }
                    }

                    if (!isPip) {
                        Canvas(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(26.dp)
                                .pointerInput(maxW, maxH) {
                                    detectDragGestures(
                                        onDragEnd = {
                                            provider.updateDisplay(
                                                display.copy(
                                                    posXFraction = posX,
                                                    posYFraction = posY,
                                                    boxWidthFraction = boxW,
                                                    fontScale = scale,
                                                ),
                                            )
                                        },
                                    ) { ch, d ->
                                        ch.consume()
                                        boxW = (boxW + d.x / maxW).coerceIn(0.32f, 0.96f)
                                        scale = (scale + d.y / 300f).coerceIn(0.65f, 2.2f)
                                    }
                                },
                        ) {
                            val sw = 2.6.dp.toPx()
                            val arm = 11.dp.toPx()
                            val w = size.width - 3.dp.toPx()
                            val h = size.height - 3.dp.toPx()
                            val col = Color.White.copy(alpha = 0.82f)
                            drawLine(col, Offset(w - arm, h), Offset(w, h), sw, StrokeCap.Round)
                            drawLine(col, Offset(w, h - arm), Offset(w, h), sw, StrokeCap.Round)
                        }
                    }
                }
            }
        }
    }

    if (sheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { AiSubtitleHook.subxSheetOpen.value = false },
            containerColor = Color(0xFF181A1F),
            contentColor = Color.White,
        ) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 10.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("Subtitles", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            shape = CircleShape,
                            color = if (!display.showSource) Color(0xFF394457) else Color(0xFF252830),
                            modifier = Modifier.clickable { provider.updateDisplay(display.copy(showSource = false)) },
                        ) {
                            Text("Primary", Modifier.padding(horizontal = 14.dp, vertical = 6.dp), fontSize = 13.sp)
                        }
                        Surface(
                            shape = CircleShape,
                            color = if (display.showSource) Color(0xFF394457) else Color(0xFF252830),
                            modifier = Modifier.clickable { provider.updateDisplay(display.copy(showSource = true)) },
                        ) {
                            Text("Secondary", Modifier.padding(horizontal = 14.dp, vertical = 6.dp), fontSize = 13.sp)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                if (enabled && progress in 1..99) {
                    Surface(shape = RoundedCornerShape(16.dp), color = Color(0xFF262A34), modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(38.dp)) {
                                Canvas(Modifier.fillMaxSize()) {
                                    val sw = 2.8.dp.toPx()
                                    drawCircle(Color.White.copy(alpha = 0.14f), style = Stroke(sw))
                                    drawArc(Color(0xFFA8C7FA), -90f, 360f * (progress / 100f), false, style = Stroke(sw, cap = StrokeCap.Round))
                                }
                                Text("$progress%", fontSize = 10.sp, color = Color(0xFFA8C7FA))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(status, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                if (livePreview.isNotBlank()) {
                                    Text(livePreview, fontSize = 12.sp, color = Color.LightGray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                Surface(shape = RoundedCornerShape(18.dp), color = Color(0xFF20232B), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Row(Modifier.fillMaxWidth().clickable { provider.setEnabled(false) }.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = !enabled, onClick = { provider.setEnabled(false) })
                            Spacer(Modifier.width(8.dp))
                            Text("None (Off)", fontSize = 15.sp)
                        }
                        Row(Modifier.fillMaxWidth().clickable { provider.setEnabled(true) }.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = enabled, onClick = { provider.setEnabled(true) })
                            Spacer(Modifier.width(8.dp))
                            Text("Generated: SenseVoice (${cues.size})", fontSize = 14.sp, modifier = Modifier.weight(1f))
                            Text(
                                text = if (progress >= 100 && cues.isNotEmpty()) "✓ Loaded" else "$progress%",
                                fontSize = 12.sp,
                                color = if (progress >= 100 && cues.isNotEmpty()) Color(0xFF6DD58C) else Color(0xFFA8C7FA),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { provider.retranslate() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFA8C7FA), contentColor = Color(0xFF062E6F)),
                        modifier = Modifier.weight(1f),
                    ) { Text("✦ Generate") }
                    FilledTonalButton(onClick = { showCachedSheet = true }, modifier = Modifier.weight(1f)) { Text("Cached") }
                    FilledTonalButton(onClick = { showExportDialog = true }, modifier = Modifier.weight(1f)) { Text("Export") }
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }

    if (showCachedSheet) {
        var items by remember { mutableStateOf(AiSubtitleHook.listCached?.invoke().orEmpty()) }
        ModalBottomSheet(
            onDismissRequest = { showCachedSheet = false },
            containerColor = Color(0xFF181A1F),
            contentColor = Color.White,
        ) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 10.dp)) {
                Text("Cached subtitles (${items.size})", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                if (items.isEmpty()) {
                    Text("ยังไม่มีแคชซับ ระบบจะสร้างให้อัตโนมัติเมื่อเปิดคลิป", color = Color.Gray, modifier = Modifier.padding(vertical = 24.dp))
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.heightIn(max = 340.dp)) {
                        items(items, key = { it.hash }) { entry ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = Color(0xFF242832),
                                modifier = Modifier.fillMaxWidth().clickable {
                                    AiSubtitleHook.loadCached?.invoke(entry.hash)
                                    items = AiSubtitleHook.listCached?.invoke().orEmpty()
                                },
                            ) {
                                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Generated: SenseVoice (Auto Thai)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                        Text(entry.generatedFileName, color = Color.LightGray, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text("${entry.sizeLabel} · ${entry.cueCount} lines", color = Color.Gray, fontSize = 11.sp)
                                    }
                                    TextButton(onClick = {
                                        AiSubtitleHook.deleteCached?.invoke(entry.hash)
                                        items = AiSubtitleHook.listCached?.invoke().orEmpty()
                                    }) { Text("🗑") }
                                    if (entry.isLoaded) {
                                        Surface(shape = CircleShape, color = Color(0xFF1E3A28)) {
                                            Text("✓ Loaded", color = Color(0xFF6DD58C), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }

    if (showExportDialog) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val formats = listOf(
            "SRT" to "SRT (Standard Subtitles)",
            "VTT" to "VTT (Web Subtitles)",
            "TXT" to "TXT (Plain Text)",
            "PDF" to "PDF Document",
        )
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            containerColor = Color(0xFF20232B),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text("Export subtitle") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    formats.forEach { (ext, label) ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF2B2F3A),
                            modifier = Modifier.fillMaxWidth().clickable {
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) {
                                        AiSubtitleHook.exportSubtitle?.invoke(ext) ?: Triple(false, "ยังไม่พร้อม", 0L)
                                    }
                                    if (res.first) {
                                        showExportDialog = false
                                        exportedResult = Triple(label, res.second, res.third)
                                    } else {
                                        Toast.makeText(context, res.second, Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                        ) {
                            Text(label, modifier = Modifier.padding(14.dp), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showExportDialog = false }) { Text("Cancel", color = Color(0xFFA8C7FA)) }
            },
        )
    }

    exportedResult?.let { (fmt, savedPath, bytes) ->
        val context = LocalContext.current
        val sizeKb = String.format(Locale.US, "%.1fKB", bytes / 1024.0)
        AlertDialog(
            onDismissRequest = { exportedResult = null },
            containerColor = Color(0xFF20232B),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text("Export complete") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Format: $fmt ($sizeKb)", fontSize = 13.sp, color = Color.LightGray)
                    Text(savedPath, fontSize = 12.sp)
                }
            },
            dismissButton = {
                TextButton(onClick = { exportedResult = null }) { Text("Save only", color = Color(0xFFA8C7FA)) }
            },
            confirmButton = {
                Button(onClick = {
                    runCatching {
                        val s = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, savedPath)
                        }
                        context.startActivity(Intent.createChooser(s, "Share subtitle"))
                    }
                    exportedResult = null
                }) { Text("Share") }
            },
        )
    }
}

private fun resolveMediaUri(item: MediaItem?): Uri? {
    if (item == null) return null
    item.localConfiguration?.uri?.let { return it }
    item.requestMetadata.mediaUri?.let { return it }
    val id = item.mediaId
    if (id.startsWith("/")) return Uri.fromFile(File(id))
    if (id.isNotBlank()) return runCatching { Uri.parse(id) }.getOrNull()
    return null
}

private fun findCue(cues: List<AiCue>, positionMs: Long): AiCue? {
    var lo = 0
    var hi = cues.lastIndex
    var cand = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (cues[mid].startMs <= positionMs) {
            cand = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    if (cand < 0) return null
    val c = cues[cand]
    return if (positionMs <= c.endMs + 350L) c else null
}

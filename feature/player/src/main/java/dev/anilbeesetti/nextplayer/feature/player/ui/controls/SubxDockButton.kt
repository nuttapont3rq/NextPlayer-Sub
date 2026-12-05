package dev.anilbeesetti.nextplayer.feature.player.ui.controls

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.anilbeesetti.nextplayer.feature.player.ai.AiSubtitleHook

@Composable
fun SubxDockButton(modifier: Modifier = Modifier) {
    val provider = AiSubtitleHook.provider ?: return
    val enabled by provider.enabled.collectAsState()
    val pct by AiSubtitleHook.progressPercent.collectAsState()
    val cues by provider.cues.collectAsState()

    val label = when {
        !enabled -> "✦ SubX Off"
        pct in 1..99 -> "✦ AI $pct%"
        cues.isNotEmpty() -> "✦ SubX ✓ (${cues.size})"
        else -> "✦ SubX AI"
    }
    val fg = if (enabled && pct >= 100 && cues.isNotEmpty()) {
        Color(0xFF6DD58C)
    } else {
        Color(0xFFA8C7FA)
    }
    Surface(
        onClick = { AiSubtitleHook.subxSheetOpen.value = true },
        shape = CircleShape,
        color = Color(0xB3181A1F),
        modifier = modifier,
    ) {
        Text(
            text = label,
            color = fg,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            modifier = Modifier.padding(PaddingValues(horizontal = 12.dp, vertical = 6.dp)),
        )
    }
}

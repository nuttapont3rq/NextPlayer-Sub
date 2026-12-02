package dev.anilbeesetti.nextplayer.aisubs.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.components.NextTopAppBar
import dev.anilbeesetti.nextplayer.core.ui.designsystem.NextIcons
import dev.anilbeesetti.nextplayer.feature.player.ai.AiSettingsForm
import dev.anilbeesetti.nextplayer.feature.player.ai.AiSubtitleHook
import dev.anilbeesetti.nextplayer.feature.player.ui.AiSubtitleControls
import kotlinx.serialization.Serializable

@Serializable
object AiSubtitleSettingsRoute : NavKey

/**
 * Main Settings → "AI subtitles". Same controls as the in-player panel (on/off, look, timing) plus
 * the API keys / models / custom prompt form.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiSubtitleSettingsScreen(onNavigateUp: () -> Unit, onOpenBatch: () -> Unit, onOpenLog: () -> Unit) {
    val provider = AiSubtitleHook.provider
    Scaffold(
        topBar = {
            NextTopAppBar(
                title = stringResource(id = R.string.ai_subtitle),
                navigationIcon = {
                    FilledTonalIconButton(onClick = onNavigateUp) {
                        Icon(
                            imageVector = NextIcons.ArrowBack,
                            contentDescription = stringResource(id = R.string.navigate_up),
                        )
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(innerPadding)
                .padding(vertical = 8.dp),
        ) {
            if (provider == null) {
                Text(
                    text = "ไม่พบระบบซับ AI ในแอปนี้",
                    modifier = Modifier.padding(24.dp),
                )
            } else {
                AiSubtitleControls(
                    provider = provider,
                    scrollable = false,
                    showApiButton = false,
                )
                Button(
                    onClick = onOpenBatch,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                ) { Text("คิวแปลซับเบื้องหลัง / รูปแบบและที่บันทึก SRT") }
                androidx.compose.material3.OutlinedButton(
                    onClick = onOpenLog,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                ) { Text("ดูบันทึกการทำงาน (log)") }
                HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                AiSettingsForm(
                    provider = provider,
                    modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp),
                )
            }
        }
    }
}

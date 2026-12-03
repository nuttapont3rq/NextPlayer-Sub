package dev.anilbeesetti.nextplayer.aisubs.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import dev.anilbeesetti.nextplayer.aisubs.data.settings.AiSettingsBackup
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.components.NextTopAppBar
import dev.anilbeesetti.nextplayer.core.ui.designsystem.NextIcons
import dev.anilbeesetti.nextplayer.feature.player.ai.AiSettingsForm
import dev.anilbeesetti.nextplayer.feature.player.ai.AiSubtitleHook
import dev.anilbeesetti.nextplayer.feature.player.ui.AiSubtitleControls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
object AiSubtitleSettingsRoute : NavKey

/**
 * Main Settings → "AI subtitles". Same controls as the in-player panel (on/off, look, timing) plus
 * the API keys / models / custom prompt form.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiSubtitleSettingsScreen(
    onNavigateUp: () -> Unit,
    onOpenBatch: () -> Unit,
    onOpenLog: () -> Unit,
) {
    val provider = AiSubtitleHook.provider
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var includeKeysInBackup by remember { mutableStateOf(false) }

    fun toast(message: String) = Toast.makeText(
        context,
        message,
        Toast.LENGTH_LONG,
    ).show()

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val text = AiSettingsBackup.export(
                        context,
                        includeKeysInBackup,
                    )
                    context.contentResolver.openOutputStream(
                        uri,
                        "wt",
                    )?.use {
                        it.write(text.toByteArray())
                    }
                        ?: error("เขียนไฟล์ไม่ได้")
                    text.length
                }
            }
            toast(
                result.fold(
                    { "สำรองการตั้งค่า AI แล้ว ($it ไบต์)" },
                    { "สำรองไม่สำเร็จ: ${it.message}" },
                ),
            )
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val raw =
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use {
                            it.readText()
                        }
                            ?: error("อ่านไฟล์ไม่ได้")
                    AiSettingsBackup.restore(
                        context,
                        raw,
                    ).getOrThrow()
                }
            }
            result.fold(
                { restored ->
                    provider?.retranslate()
                    toast("นำเข้าการตั้งค่า AI แล้ว ($restored รายการ)")
                },
                { toast("นำเข้าไม่สำเร็จ: ${it.message}") },
            )
        }
    }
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
                HorizontalDivider(
                    Modifier.padding(
                        horizontal = 24.dp,
                        vertical = 8.dp,
                    ),
                )
                Text(
                    "สำรองการตั้งค่า AI (JSON)",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "รวม API key ในไฟล์สำรอง",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Switch(
                        checked = includeKeysInBackup,
                        onCheckedChange = { includeKeysInBackup = it },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { exportLauncher.launch("nextplayer-ai-settings.json") },
                        modifier = Modifier.weight(1f),
                    ) { Text("ส่งออก") }
                    androidx.compose.material3.OutlinedButton(
                        onClick = {
                            importLauncher.launch(
                                arrayOf(
                                    "application/json",
                                    "text/plain",
                                ),
                            )
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("นำเข้า") }
                }
                HorizontalDivider(
                    Modifier.padding(
                        horizontal = 24.dp,
                        vertical = 8.dp,
                    ),
                )
                AiSettingsForm(
                    provider = provider,
                    modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp),
                )
            }
        }
    }
}

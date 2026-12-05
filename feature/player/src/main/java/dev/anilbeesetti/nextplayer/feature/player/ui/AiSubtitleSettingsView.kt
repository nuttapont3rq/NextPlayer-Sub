package dev.anilbeesetti.nextplayer.feature.player.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.feature.player.ai.AiDisplaySettings
import dev.anilbeesetti.nextplayer.feature.player.ai.AiSettingsForm
import dev.anilbeesetti.nextplayer.feature.player.ai.AiSubtitleHook
import dev.anilbeesetti.nextplayer.feature.player.ai.AiSubtitleProvider

/** Player panel behind the "AI subtitles" button: on/off, status, look & timing, API/prompt. */
@Composable
fun BoxScope.AiSubtitleSettingsView(show: Boolean) {
    OverlayView(
        show = show,
        title = stringResource(R.string.ai_subtitle),
    ) {
        val provider = AiSubtitleHook.provider
        if (provider == null) {
            Text(
                text = "ไม่พบระบบซับ AI ในแอปนี้",
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        } else {
            AiSubtitleControls(provider)
        }
    }
}

/**
 * Switch, status, look/timing sliders and retranslate. Shared by the player panel (scrollable,
 * with a button to the API/prompt dialog) and the main Settings screen (parent scrolls, the API
 * form is shown on the page itself, so [showApiButton] = false).
 */
@Composable
fun AiSubtitleControls(
    provider: AiSubtitleProvider,
    modifier: Modifier = Modifier,
    scrollable: Boolean = true,
    showApiButton: Boolean = true,
) {
    val enabled by provider.enabled.collectAsState()
    val status by provider.status.collectAsState()
    val display by provider.display.collectAsState()
    val consent by provider.networkConsent.collectAsState()
    var showSettingsDialog by remember { mutableStateOf(false) }
    var askConsent by remember { mutableStateOf(false) }

    val scrollModifier = if (scrollable) {
        Modifier.verticalScroll(rememberScrollState())
    } else {
        Modifier
    }
    Column(
        modifier = modifier
            .then(scrollModifier)
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        androidx.compose.material3.Button(
            onClick = {
                dev.anilbeesetti.nextplayer.feature.player.ai.AiSubtitleHook.subxSheetOpen.value = true
            },
            modifier = androidx.compose.ui.Modifier.fillMaxWidth(),
        ) {
            androidx.compose.material3.Text("✦ เปิดเมนู SubX (ดู % สด / Cached / Export SRT·VTT·PDF)")
        }

        SwitchRow(
            "เปิดซับ AI (ถอดเสียง + แปลไทย)",
            enabled,
        ) { turnOn ->
            if (turnOn && !consent) askConsent = true else provider.setEnabled(turnOn)
        }
        if (!consent) {
            Text(
                text =
                    "ยังไม่ได้ยอมรับการส่งข้อความซับออกไปแปลบนคลาวด์ — " +
                        "ระบบจะถามอีกครั้งเมื่อเปิดใช้งาน",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = status,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (status.startsWith("ดาวน์โหลดโมเดล")) {
            val percent = remember(status) {
                Regex("(\\d+)%").find(status)?.groupValues?.getOrNull(1)?.toIntOrNull()
            }
            LinearProgressIndicator(
                progress = { (percent ?: 0) / 100f },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text(
            "การแสดงผล",
            style = MaterialTheme.typography.titleSmall,
        )
        SwitchRow(
            "แสดงต้นฉบับ (CJK)",
            display.showSource,
        ) {
            provider.updateDisplay(display.copy(showSource = it))
        }
        SwitchRow(
            "แสดงคำแปลไทย",
            display.showTranslated,
        ) {
            provider.updateDisplay(display.copy(showTranslated = it))
        }
        SwitchRow(
            "ตัวหนา",
            display.bold,
        ) { provider.updateDisplay(display.copy(bold = it)) }
        SwitchRow(
            "ต้นฉบับอยู่บน (ปิด = คำแปลไทยอยู่บน)",
            display.sourceOnTop,
        ) {
            provider.updateDisplay(display.copy(sourceOnTop = it))
        }
        SwitchRow(
            "ตัวอักษรขอบ+เงา (ปิด = กล่องพื้นหลัง)",
            display.outlineMode,
        ) {
            provider.updateDisplay(display.copy(outlineMode = it))
        }
        Text(
            "ลากซับบนจอขึ้น-ลงเพื่อเลี่ยงซับฝังในภาพ • หยุดวิดีโอแล้วแตะซับเพื่อคัดลอก",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SliderRow(
            "ขนาดต้นฉบับ",
            display.sourceSizeSp,
            10f..32f,
            "${display.sourceSizeSp.toInt()} sp",
        ) {
            provider.updateDisplay(display.copy(sourceSizeSp = it))
        }
        SliderRow(
            "ขนาดคำแปล",
            display.translatedSizeSp,
            12f..40f,
            "${display.translatedSizeSp.toInt()} sp",
        ) {
            provider.updateDisplay(display.copy(translatedSizeSp = it))
        }
        SliderRow(
            "ความเข้มพื้นหลัง",
            display.backgroundAlpha,
            0f..1f,
            "${(display.backgroundAlpha * 100).toInt()}%",
        ) {
            provider.updateDisplay(display.copy(backgroundAlpha = it))
        }
        SliderRow(
            "ระยะจากขอบล่าง",
            display.bottomPaddingDp,
            0f..160f,
            "${display.bottomPaddingDp.toInt()} dp",
        ) {
            provider.updateDisplay(display.copy(bottomPaddingDp = it))
        }

        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text(
            "ปรับจังหวะซับ",
            style = MaterialTheme.typography.titleSmall,
        )
        DelayRow(
            display,
            provider,
        )

        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        FilledTonalButton(
            onClick = { provider.retranslate() },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("แปลคลิปนี้ใหม่ (ล้างแคช)") }
        OutlinedButton(
            onClick = { provider.enqueueCurrentInBackground() },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("แปลทั้งไฟล์เบื้องหลัง (ทำต่อแม้ออกจากตัวเล่น)") }
        if (showApiButton) {
            OutlinedButton(
                onClick = { showSettingsDialog = true },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("API key / โมเดล / custom prompt") }
        }
        TextButton(
            onClick = { provider.updateDisplay(AiDisplaySettings()) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("คืนค่าการแสดงผลเริ่มต้น") }
    }

    if (askConsent) {
        AlertDialog(
            onDismissRequest = { askConsent = false },
            title = { Text("ข้อความซับจะถูกส่งออกไปแปล") },
            text = {
                Text(
                    "เพื่อแปลซับ AI ต้องส่งข้อความที่ถอดเสียงได้ " +
                        "(บทพูดในวิดีโอ) ไปยังผู้ให้บริการที่คุณตั้งค่าไว้ " +
                        "(ค่าเริ่มต้น: Groq และ OpenRouter) " +
                        "ผู้ให้บริการเหล่านั้นจะเห็นเนื้อหาบทพูดของคุณ\n\n" +
                        "• API key เก็บไว้ในเครื่องนี้เท่านั้น ไม่ถูกสำรองขึ้นคลาวด์\n" +
                        "• ถ้าไม่มีคีย์หรือแปลไม่สำเร็จ " +
                        "ระบบจะใช้ ML Kit บนเครื่องแทน (ไม่ส่งข้อมูลออก)\n" +
                        "• ไฟล์วิดีโอไม่ถูกอัปโหลด มีเพียงข้อความบทพูดเท่านั้น",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askConsent = false
                    provider.grantNetworkConsent()
                    provider.setEnabled(true)
                }) { Text("ยอมรับและเปิดใช้งาน") }
            },
            dismissButton = { TextButton(onClick = { askConsent = false }) { Text("ไม่ตอนนี้") } },
        )
    }

    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("ตั้งค่าซับ AI") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AiSettingsForm(provider = provider)
                }
            },
            confirmButton = {
                TextButton(onClick = { showSettingsDialog = false }) { Text("ปิด") }
            },
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
        )
        Switch(
            checked = checked,
            onCheckedChange = onChange,
        )
    }
}

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                valueText,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
        )
    }
}

@Composable
private fun DelayRow(display: AiDisplaySettings, provider: AiSubtitleProvider) {
    fun shift(deltaMs: Long) = provider.updateDisplay(
        display.copy(
            delayMs = (display.delayMs + deltaMs).coerceIn(
                -10_000L,
                10_000L,
            ),
        ),
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "ซับ AI ${if (display.delayMs >= 0) "ช้าลง" else "เร็วขึ้น"} " +
                "${kotlin.math.abs(display.delayMs) / 1000.0} วินาที",
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { shift(-500L) }) { Text("-0.5") }
            OutlinedButton(onClick = { shift(-100L) }) { Text("-0.1") }
            OutlinedButton(onClick = { shift(100L) }) { Text("+0.1") }
            OutlinedButton(onClick = { shift(500L) }) { Text("+0.5") }
            TextButton(onClick = { provider.updateDisplay(display.copy(delayMs = 0L)) }) {
                Text("รีเซ็ต")
            }
        }
    }
}

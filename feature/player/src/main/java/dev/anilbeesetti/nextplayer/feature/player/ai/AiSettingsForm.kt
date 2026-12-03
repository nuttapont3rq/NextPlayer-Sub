package dev.anilbeesetti.nextplayer.feature.player.ai

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * API keys, model names and the custom translation prompt. Used both by the in-player AI panel
 * (inside a dialog) and by the main Settings screen, so both always show the same fields.
 */
private const val SHOW_KEYS_TIMEOUT_MS = 10_000L

@Composable
fun AiSettingsForm(
    provider: AiSubtitleProvider,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
) {
    val initial = remember { provider.loadSettings() }
    var groqKeys by remember { mutableStateOf(initial.groqKeys) }
    var groqModel by remember { mutableStateOf(initial.groqModel) }
    var fbKeys by remember { mutableStateOf(initial.fallbackKeys) }
    var fbModel by remember { mutableStateOf(initial.fallbackModel) }
    var fbUrl by remember { mutableStateOf(initial.fallbackUrl) }
    var prompt by remember { mutableStateOf(initial.customPrompt) }
    var preset by remember { mutableStateOf(initial.contextPreset) }
    var glossary by remember { mutableStateOf(initial.glossary) }
    var extraPrompt by remember { mutableStateOf(initial.extraPrompt) }
    var showKeys by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    val uiScope = rememberCoroutineScope()

    fun current() = AiKeySettings(
        groqKeys = groqKeys,
        groqModel = groqModel,
        fallbackKeys = fbKeys,
        fallbackModel = fbModel,
        fallbackUrl = fbUrl,
        customPrompt = prompt,
        contextPreset = preset,
        glossary = glossary,
        extraPrompt = extraPrompt,
    )

    val keyTransformation =
        if (showKeys) VisualTransformation.None else PasswordVisualTransformation()

    // Plain-text keys are only revealed briefly so they are not left on screen.
    LaunchedEffect(showKeys) {
        if (showKeys) {
            delay(SHOW_KEYS_TIMEOUT_MS)
            showKeys = false
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "สไตล์การแปล",
            style = MaterialTheme.typography.titleSmall,
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AI_CONTEXT_PRESETS.forEach { (key, value) ->
                FilterChip(
                    selected = preset == key,
                    onClick = {
                        preset = key
                        saved = false
                    },
                    label = { Text(value.first) },
                )
            }
        }
        if (preset == "CUSTOM") {
            Text(
                "บอกสไตล์การแปลได้เลย เช่น \"แปลเป็นภาษาไทยพูดแบบสบาย ๆ คงชื่อเฉพาะตามต้นฉบับ\" " +
                    "ระบบจะต่อกฎรูปแบบ JSON ให้เองอัตโนมัติ",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (preset == "CUSTOM") {
            OutlinedTextField(
                value = prompt,
                onValueChange = {
                    prompt = it
                    saved = false
                },
                label = { Text("Custom prompt") },
                minLines = 3,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(onClick = {
                prompt = DEFAULT_AI_PROMPT
                saved = false
            }) {
                Text("ใส่ prompt เริ่มต้นเป็นตัวอย่าง")
            }
        }
        Text(
            "คลังคำศัพท์ (บังคับคำแปล)",
            style = MaterialTheme.typography.titleSmall,
        )
        OutlinedTextField(
            value = glossary,
            onValueChange = {
                glossary = it
                saved = false
            },
            label = { Text("บรรทัดละคู่: คำต้นฉบับ=คำแปล (เช่น 先輩=รุ่นพี่)") },
            minLines = 2,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            "คีย์ถูกเก็บไว้ในเครื่องนี้เท่านั้น (ไม่ถูกสำรองขึ้นคลาวด์) " +
                "และใช้ส่งเฉพาะข้อความบทพูดไปแปล",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Text(
            "Groq",
            style = MaterialTheme.typography.titleSmall,
        )
        OutlinedTextField(
            value = groqKeys,
            onValueChange = {
                groqKeys = it
                saved = false
            },
            label = { Text("Groq API keys (คั่นด้วย , )") },
            visualTransformation = keyTransformation,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = groqModel,
            onValueChange = {
                groqModel = it
                saved = false
            },
            label = { Text("Groq model") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            "Fallback (เช่น OpenRouter)",
            style = MaterialTheme.typography.titleSmall,
        )
        OutlinedTextField(
            value = fbKeys,
            onValueChange = {
                fbKeys = it
                saved = false
            },
            label = { Text("Fallback API keys") },
            visualTransformation = keyTransformation,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = fbModel,
            onValueChange = {
                fbModel = it
                saved = false
            },
            label = { Text("Fallback model") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = fbUrl,
            onValueChange = {
                fbUrl = it
                saved = false
            },
            label = { Text("Fallback URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(onClick = { showKeys = !showKeys }) {
            Text(if (showKeys) "ซ่อน key" else "แสดง key")
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                provider.saveSettings(current())
                saved = true
                onDone()
            }) { Text("บันทึก") }
            OutlinedButton(onClick = {
                provider.saveSettings(current())
                provider.retranslate()
                saved = true
                onDone()
            }) { Text("บันทึก + แปลคลิปนี้ใหม่") }
        }
        OutlinedButton(onClick = {
            provider.saveSettings(current())
            testResult = "กำลังทดสอบ..."
            uiScope.launch { testResult = provider.testConnection() }
        }) { Text("บันทึก + ทดสอบการเชื่อมต่อ") }
        testResult?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (saved) {
            Text(
                "บันทึกแล้ว",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

package dev.anilbeesetti.nextplayer.aisubs.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation3.runtime.NavKey
import dev.anilbeesetti.nextplayer.aisubs.batch.AiBatchManager
import dev.anilbeesetti.nextplayer.aisubs.batch.BatchJob
import dev.anilbeesetti.nextplayer.aisubs.batch.BatchStatus
import dev.anilbeesetti.nextplayer.aisubs.batch.SaveMode
import dev.anilbeesetti.nextplayer.aisubs.batch.SrtFormat
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.components.NextTopAppBar
import dev.anilbeesetti.nextplayer.core.ui.designsystem.NextIcons
import kotlinx.serialization.Serializable

@Serializable
object AiBatchRoute : NavKey

/** Background queue: pick videos, watch progress, control how/where the .srt is saved. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiBatchScreen(onNavigateUp: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { AiBatchManager.get(context) }
    val jobs by manager.jobs.collectAsState()
    val prefs = manager.prefs
    var format by remember { mutableStateOf(prefs.format) }
    var mode by remember { mutableStateOf(prefs.saveMode) }
    var autoSave by remember { mutableStateOf(prefs.autoSave) }
    var wifiOnly by remember { mutableStateOf(prefs.wifiOnly) }

    var treeUri by remember { mutableStateOf(prefs.customTreeUri) }
    val treePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            prefs.customTreeUri = uri.toString()
            treeUri = uri.toString()
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        uris.forEach { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            manager.enqueue(uri)
        }
    }

    Scaffold(
        topBar = {
            NextTopAppBar(
                title = "คิวแปลซับเบื้องหลัง",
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
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { picker.launch(arrayOf("video/*")) }) { Text("เพิ่มวิดีโอ") }
                    OutlinedButton(onClick = { manager.clearFinished() }) {
                        Text("ล้างที่เสร็จแล้ว")
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            "รูปแบบไฟล์ SRT",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        SrtFormat.entries.forEach { f ->
                            ChoiceRow(
                                f.label,
                                format == f,
                            ) {
                                format = f
                                prefs.format = f
                            }
                        }
                        Text(
                            "ที่บันทึก",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        SaveMode.entries.forEach { m ->
                            ChoiceRow(
                                m.label,
                                mode == m,
                            ) {
                                mode = m
                                prefs.saveMode = m
                            }
                        }
                        if (mode == SaveMode.CUSTOM_FOLDER) {
                            Text(
                                treeUri?.let {
                                    Uri.decode(it).substringAfterLast("tree/")
                                } ?: "ยังไม่ได้เลือกโฟลเดอร์",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            OutlinedButton(onClick = { treePicker.launch(null) }) {
                                Text("เลือกโฟลเดอร์เก็บ .srt")
                            }
                        }
                        if (mode == SaveMode.BESIDE_VIDEO) {
                            Text(
                                "Android 11 ขึ้นไปมักไม่อนุญาตให้เขียนข้างไฟล์วิดีโอ — " +
                                    "ถ้าเขียนไม่ได้ ระบบจะเซฟที่ Download/NextSub",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "บันทึก SRT อัตโนมัติเมื่อแปลเสร็จ",
                                Modifier.weight(1f),
                            )
                            Switch(
                                checked = autoSave,
                                onCheckedChange = {
                                    autoSave = it
                                    prefs.autoSave = it
                                },
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "ทำงานเฉพาะตอนใช้ Wi-Fi",
                                Modifier.weight(1f),
                            )
                            Switch(
                                checked = wifiOnly,
                                onCheckedChange = {
                                    wifiOnly = it
                                    prefs.wifiOnly = it
                                },
                            )
                        }
                    }
                }
            }
            if (jobs.isEmpty()) {
                item {
                    Text(
                        "ยังไม่มีงานในคิว กด \"เพิ่มวิดีโอ\" หรือกดแปลล่วงหน้าจากปุ่มซับ AI ในตัวเล่น",
                    )
                }
            }
            items(
                jobs,
                key = { it.id },
            ) { job ->
                JobCard(
                    job,
                    manager,
                )
            }
        }
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
        )
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun JobCard(job: BatchJob, manager: AiBatchManager) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                job.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
            )
            Text(
                statusLabel(job.status),
                style = MaterialTheme.typography.labelMedium,
            )
            if (job.status == BatchStatus.RUNNING) {
                if (job.durationMs > 0) {
                    LinearProgressIndicator(
                        progress = { job.progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            if (job.cueCount > 0) {
                Text(
                    "ถอดแล้ว ${job.cueCount} ประโยค · แปลแล้ว ${job.translatedCount}" +
                        if (job.durationMs > 0) " · ${(job.progress * 100).toInt()}%" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (job.detail.isNotBlank()) {
                Text(
                    job.detail,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            job.savedTo?.let {
                Text(
                    "บันทึกที่: $it",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (job.status) {
                    BatchStatus.QUEUED, BatchStatus.RUNNING ->
                        OutlinedButton(onClick = { manager.cancel(job.id) }) { Text("ยกเลิก") }

                    BatchStatus.DONE -> {
                        OutlinedButton(onClick = { manager.saveNow(job.id) }) { Text("บันทึก SRT") }
                        TextButton(onClick = { manager.retry(job.id) }) { Text("แปลใหม่") }
                        TextButton(onClick = { manager.remove(job.id) }) { Text("ลบ") }
                    }

                    BatchStatus.FAILED, BatchStatus.CANCELED -> {
                        OutlinedButton(onClick = { manager.retry(job.id) }) { Text("ลองใหม่") }
                        TextButton(onClick = { manager.remove(job.id) }) { Text("ลบ") }
                    }
                }
            }
        }
    }
}

private fun statusLabel(s: BatchStatus) = when (s) {
    BatchStatus.QUEUED -> "รอคิว"
    BatchStatus.RUNNING -> "กำลังทำงาน"
    BatchStatus.DONE -> "เสร็จแล้ว"
    BatchStatus.FAILED -> "ล้มเหลว"
    BatchStatus.CANCELED -> "ยกเลิก"
}

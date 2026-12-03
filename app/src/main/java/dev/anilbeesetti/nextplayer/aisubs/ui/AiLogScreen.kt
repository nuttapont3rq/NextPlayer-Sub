package dev.anilbeesetti.nextplayer.aisubs.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation3.runtime.NavKey
import dev.anilbeesetti.nextplayer.aisubs.AiLog
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.components.NextTopAppBar
import dev.anilbeesetti.nextplayer.core.ui.designsystem.NextIcons
import kotlinx.serialization.Serializable

@Serializable
object AiLogRoute : NavKey

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiLogScreen(onNavigateUp: () -> Unit) {
    val context = LocalContext.current
    val lines by AiLog.lines.collectAsState()
    Scaffold(
        topBar = {
            NextTopAppBar(
                title = "บันทึกการทำงานซับ AI",
                navigationIcon = {
                    FilledTonalIconButton(onClick = onNavigateUp) {
                        Icon(
                            NextIcons.ArrowBack,
                            stringResource(R.string.navigate_up),
                        )
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).padding(horizontal = 16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(
                        ClipData.newPlainText(
                            "ai-log",
                            AiLog.text(),
                        ),
                    )
                    Toast.makeText(
                        context,
                        "คัดลอกแล้ว",
                        Toast.LENGTH_SHORT,
                    ).show()
                }) { Text("คัดลอก") }
                OutlinedButton(onClick = { AiLog.clear() }) { Text("ล้าง") }
            }
            Text(
                "ไฟล์เต็ม: ${AiLog.file?.absolutePath ?: "-"}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 4.dp),
            )
            if (lines.isEmpty()) {
                Text(
                    "ยังไม่มีบันทึก — เปิดซับ AI แล้วเล่นวิดีโอสักครู่ รายการจะขึ้นที่นี่",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    reverseLayout = true,
                ) {
                    items(lines) { line ->
                        Text(
                            line,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
}

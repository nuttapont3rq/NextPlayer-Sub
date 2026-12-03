package dev.anilbeesetti.nextplayer.aisubs.batch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the process alive (foreground, "data sync") while [AiBatchManager] works through its queue
 * and shows progress in the notification. The manager stops it when the queue is empty.
 */
class AiBatchService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                "แปลซับ AI เบื้องหลัง",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            build(
                "เตรียมคิวแปล...",
                0,
                true,
            ),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        scope.launch {
            AiBatchManager.get(this@AiBatchService).jobs.collect { jobs ->
                val total = jobs.size
                val done = jobs.count {
                    it.status == BatchStatus.DONE ||
                        it.status == BatchStatus.FAILED ||
                        it.status == BatchStatus.CANCELED
                }
                val running = jobs.firstOrNull { it.status == BatchStatus.RUNNING }
                val text = if (running != null) {
                    "${done + 1}/$total · ${running.name}"
                } else {
                    "เสร็จ $done/$total"
                }
                val pct = ((running?.progress ?: 0f) * 100).toInt()
                nm.notify(
                    NOTIFICATION_ID,
                    build(
                        text,
                        pct,
                        running == null ||
                            running.durationMs <= 0,
                    ),
                )
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    /**
     * Android 15+ enforces a daily time budget for `dataSync` foreground services and calls this
     * instead of letting the app run forever. Stop the queue cleanly so no job is left half-written.
     */
    override fun onTimeout(startId: Int) {
        AiBatchManager.get(this).stopForForegroundTimeout()
        stopSelf(startId)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun build(text: String, percent: Int, indeterminate: Boolean): Notification =
        NotificationCompat.Builder(
            this,
            CHANNEL,
        )
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("แปลซับ AI เบื้องหลัง")
            .setContentText(text)
            .setProgress(
                100,
                percent,
                indeterminate,
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    companion object {
        private const val CHANNEL = "ai_batch"
        private const val NOTIFICATION_ID = 4107

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(
                    context,
                    AiBatchService::class.java,
                ),
            )
        }

        fun stop(context: Context) {
            context.stopService(
                Intent(
                    context,
                    AiBatchService::class.java,
                ),
            )
        }
    }
}

package com.apexdm.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/** Foreground service: notifikasi kecepatan/ETA + tombol jeda/lanjut. */
class DownloadService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            updateNotification()
            val manager = Manager.get(this@DownloadService)
            if (manager.activeCount() == 0) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } else {
                handler.postDelayed(this, 1000)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val manager = Manager.get(this)
        when (intent?.action) {
            ACTION_PAUSE -> intent.getStringExtra(EXTRA_ID)?.let { id ->
                manager.item(id)?.let { manager.pause(it) }
            }
            ACTION_RESUME -> intent.getStringExtra(EXTRA_ID)?.let { id ->
                manager.item(id)?.let { manager.resume(it) }
            }
            ACTION_PAUSE_ALL -> manager.items.filter { it.isActive() }.forEach { manager.pause(it) }
        }
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Download ApexDM", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Progres download file" }
            )
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val manager = Manager.get(this)
        val active = manager.items.filter { it.isActive() }
        val first = active.firstOrNull()
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_DOWNLOAD)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (first == null) {
            builder.setContentTitle("ApexDM")
                .setContentText("Tidak ada download berjalan")
        } else {
            val pct = first.percent()
            val eta = if (first.size > 0)
                Util.formatEta(first.size - first.downloaded(), first.speedBps) else "—"
            if (first.hiddenFromList) {
                // Privasi: tanpa nama file/link, persen + kecepatan saja.
                builder.setContentTitle("Mengunduh file")
                    .setContentText(
                        (if (pct >= 0) "$pct% • " else "") +
                            "${Util.formatSpeed(first.speedBps)} • sisa $eta" +
                            if (active.size > 1) " • +${active.size - 1} lainnya" else ""
                    )
            } else {
                builder.setContentTitle(first.name)
                    .setContentText(
                        (if (pct >= 0) "$pct% • " else "") +
                            "${Util.formatBytes(first.downloaded())}" +
                            (if (first.size > 0) " / ${Util.formatBytes(first.size)}" else "") +
                            " • ${Util.formatSpeed(first.speedBps)} • sisa $eta" +
                            if (active.size > 1) " • +${active.size - 1} lainnya" else ""
                    )
            }
            if (first.size > 0) {
                builder.setProgress(100, pct.coerceIn(0, 100), false)
            } else {
                builder.setProgress(0, 0, true)
            }
            builder.addAction(
                Notification.Action.Builder(
                    null, "Jeda",
                    serviceIntent(ACTION_PAUSE, first.id, 1)
                ).build()
            )
            if (active.size > 1) {
                builder.addAction(
                    Notification.Action.Builder(
                        null, "Jeda semua",
                        serviceIntent(ACTION_PAUSE_ALL, null, 2)
                    ).build()
                )
            }
        }
        return builder.build()
    }

    private fun serviceIntent(action: String, id: String?, requestCode: Int): PendingIntent {
        val intent = Intent(this, DownloadService::class.java).apply {
            this.action = action
            if (id != null) putExtra(EXTRA_ID, id)
        }
        return PendingIntent.getService(
            this, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        private const val CHANNEL = "apexdm_downloads"
        private const val NOTIF_ID = 1001
        private const val EXTRA_ID = "id"
        const val ACTION_PAUSE = "com.apexdm.app.PAUSE"
        const val ACTION_RESUME = "com.apexdm.app.RESUME"
        const val ACTION_PAUSE_ALL = "com.apexdm.app.PAUSE_ALL"

        fun start(context: Context) {
            try {
                val intent = Intent(context, DownloadService::class.java)
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
                else context.startService(intent)
            } catch (e: Exception) { }
        }

        fun refresh(context: Context) {
            val manager = Manager.get(context)
            if (manager.activeCount() > 0) start(context)
        }
    }
}

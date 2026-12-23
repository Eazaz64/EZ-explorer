package com.eazaz.ezexplorer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager

/** Keeps a long copy or delete going, with its progress in the notification bar, when you leave the app. */
class JobService : Service() {
    private var lock: PowerManager.WakeLock? = null
    private val loop = object : Runnable {
        override fun run() {
            if (Jobs.waiting == 0) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
            getSystemService(NotificationManager::class.java).notify(1, note())
            main.postDelayed(this, 700)
        }
    }
    override fun onBind(i: Intent?) = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("jobs", "Copying and other long jobs", NotificationManager.IMPORTANCE_LOW))
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(1, note())
        if (lock == null) lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ez:job").apply { acquire(3 * 3_600_000L) }
        main.removeCallbacks(loop); main.post(loop)
        return START_NOT_STICKY
    }
    override fun onDestroy() { main.removeCallbacks(loop); lock?.let { if (it.isHeld) it.release() }; super.onDestroy() }

    private fun note(): Notification {
        val p = Jobs.current
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "jobs").setSmallIcon(R.drawable.ic_folder).setContentTitle(p?.title ?: "Finishing").setContentText(p?.current ?: "")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setProgress(100, ((p?.part ?: 0f) * 100).toInt().coerceAtLeast(0), (p?.part ?: 0f) < 0).build()
    }
}

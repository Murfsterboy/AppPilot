package com.batterysleuth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import java.util.concurrent.Executors

/**
 * Runs quietly in the background. Each time the battery level drops by 1% (while unplugged)
 * it asks [Attributor] who was on screen since the previous drop and records the split.
 * It wakes only when Android announces a battery change, so its own cost is negligible.
 */
class MonitorService : Service() {

    private val exec = Executors.newSingleThreadExecutor()
    private lateinit var prefs: SharedPreferences

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action != Intent.ACTION_BATTERY_CHANGED) return
            val level = levelOf(i)
            if (level < 0) return
            val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            val now = System.currentTimeMillis()
            exec.execute { process(level, plugged, now) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("monitor", MODE_PRIVATE)
        createChannel(this)
        val n = notification("Watching your battery")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
        // The current (sticky) battery state is delivered to the receiver straight away.
        registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        exec.execute { Db.get(this).deleteBefore(System.currentTimeMillis() - KEEP_DAYS * DAY) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        exec.shutdown()
        super.onDestroy()
    }

    private fun process(level: Int, plugged: Boolean, now: Long) {
        val lastLevel = prefs.getInt("level", -1)
        val lastT = prefs.getLong("t", 0L)
        val lastPlugged = prefs.getBoolean("plugged", false)
        if (level == lastLevel && plugged == lastPlugged) return

        val db = Db.get(this)
        db.addLevel(now, level, plugged)

        var perPercentMs = prefs.getLong("perPercentMs", 0L)
        val dropped = lastLevel > level && !plugged && !lastPlugged && lastT > 0 && now - lastT < MAX_GAP
        if (dropped) {
            val drop = lastLevel - level
            val result = Attributor.analyse(this, lastT, now)
            db.addDrain(now, Attributor.split(result, lastT, now, drop.toDouble()),
                result?.backgroundWhileOff ?: emptyMap())
            perPercentMs = (now - lastT) / drop
        }
        prefs.edit()
            .putInt("level", level)
            .putLong("t", now)
            .putBoolean("plugged", plugged)
            .putLong("perPercentMs", perPercentMs)
            .apply()

        val text = StringBuilder("$level%")
        if (plugged) {
            text.append(" · charging")
        } else {
            if (perPercentMs > 0) text.append(" · last 1% took ").append(formatDuration(perPercentMs))
            val top = db.drain(now - DAY)
                .filter { !it.key.startsWith("#") }
                .maxByOrNull { it.pct }
            if (top != null && top.pct >= 0.5) {
                text.append(" · top today: ").append(Labels.name(this, top.key))
                    .append(" ").append(formatPct(top.pct))
            }
        }
        getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_ID, notification(text.toString()))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Battery Sleuth")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "monitor"
        private const val NOTIFICATION_ID = 1
        private const val KEEP_DAYS = 31
        /** Longer than this between level changes and we assume we weren't watching. */
        private const val MAX_GAP = 12 * HOUR

        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, MonitorService::class.java))
            } catch (_: Exception) {
                // Android can refuse a start from the background; the app or the next boot retries.
            }
        }

        private fun createChannel(ctx: Context) {
            val ch = NotificationChannel(CHANNEL, "Battery monitor", NotificationManager.IMPORTANCE_MIN)
            ch.description = "Shows that Battery Sleuth is watching, and today's biggest drain"
            ch.setShowBadge(false)
            ctx.getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> MonitorService.start(context)
        }
    }
}

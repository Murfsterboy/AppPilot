package com.batterysleuth

import android.app.Notification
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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.util.concurrent.Executors

/**
 * Runs quietly in the background. It wakes only when Android announces a battery change or
 * the screen turns on/off, so its own cost is negligible:
 *  - each 1% drop while unplugged is split between what was on screen since the last drop,
 *  - while the screen is on (and precise mode is on) it reads the battery current every 30 s,
 *  - it runs the charge limit, the heat and drain alerts and schedules the morning report.
 */
class MonitorService : Service() {

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private lateinit var tracker: ForegroundTracker   // used on the exec thread only

    @Volatile private var screenOn = true
    @Volatile private var plugged = false

    private val sampler = object : Runnable {
        override fun run() {
            if (screenOn && !plugged && Settings(this@MonitorService).precise) exec.execute { sample() }
            main.postDelayed(this, SAMPLE_MS)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = levelOf(i)
                    if (level < 0) return
                    val plug = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                    val temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                    plugged = plug
                    val now = System.currentTimeMillis()
                    exec.execute { process(level, plug, temp, now) }
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    startSampling()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    main.removeCallbacks(sampler)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("monitor", MODE_PRIVATE)
        tracker = ForegroundTracker(this)
        Alerts.createChannels(this)
        val n = notification("Watching your battery")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
        screenOn = getSystemService(PowerManager::class.java)?.isInteractive ?: true
        // The current (sticky) battery state is delivered to the receiver straight away.
        registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
        if (screenOn) startSampling()
        exec.execute { Db.get(this).deleteBefore(System.currentTimeMillis() - KEEP_DAYS * DAY) }
        Alerts.scheduleMorningReport(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CHARGE_FULL -> exec.execute { ChargeControl.chargeToFull(this) }
            ACTION_CHARGE_NOW -> exec.execute { SmartCharge.start(this, System.currentTimeMillis(), "now") }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(sampler)
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        exec.shutdown()
        super.onDestroy()
    }

    private fun startSampling() {
        main.removeCallbacks(sampler)
        main.postDelayed(sampler, 5000)
    }

    private fun sample() {
        val ma = currentDrawMa(this) ?: return
        val pkg = tracker.current() ?: return
        Db.get(this).addSample(System.currentTimeMillis(), pkg, ma)
    }

    private fun process(level: Int, plugged: Boolean, temp: Int, now: Long) {
        ChargeControl.onBattery(this, level, plugged, now)
        Alerts.checkHeat(this, temp, plugged, now, tracker)
        if (temp != Int.MIN_VALUE) {
            val lastTemp = prefs.getInt("tempRec", Int.MIN_VALUE)
            val lastTempPlug = prefs.getBoolean("tempPlug", false)
            if (lastTemp == Int.MIN_VALUE || temp / 10 != lastTemp / 10 || plugged != lastTempPlug) {
                Db.get(this).addTemp(now, temp, plugged)
                prefs.edit().putInt("tempRec", temp).putBoolean("tempPlug", plugged).apply()
            }
        }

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
            val timeline = Attributor.timeline(this, lastT, now)
            db.addDrain(now, Attributor.split(timeline, lastT, now, drop.toDouble()),
                timeline?.backgroundWhileOff ?: emptyMap())
            perPercentMs = (now - lastT) / drop
            Alerts.checkDrain(this, now)
        }
        prefs.edit()
            .putInt("level", level)
            .putLong("t", now)
            .putBoolean("plugged", plugged)
            .putLong("perPercentMs", perPercentMs)
            .apply()

        val s = Settings(this)
        val text = StringBuilder("$level%")
        if (plugged) {
            text.append(" · charging")
            if (s.limitOn && level < s.limit) text.append(" · stops at ${s.limit}%")
        } else {
            if (perPercentMs > 0) text.append(" · last 1% took ").append(formatDuration(perPercentMs))
            val top = db.drain(now - DAY).filter { !it.key.startsWith("#") }.maxByOrNull { it.pct }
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
        return Notification.Builder(this, Alerts.CH_MONITOR)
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
        const val ACTION_CHARGE_FULL = "com.batterysleuth.CHARGE_FULL"
        const val ACTION_CHARGE_NOW = "com.batterysleuth.CHARGE_NOW"
        private const val NOTIFICATION_ID = 1
        private const val KEEP_DAYS = 31
        private const val SAMPLE_MS = 30_000L
        /** Longer than this between level changes and we assume we weren't watching. */
        private const val MAX_GAP = 12 * HOUR

        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, MonitorService::class.java))
            } catch (_: Exception) {
                // Android can refuse a start from the background; the app or the next boot retries.
            }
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

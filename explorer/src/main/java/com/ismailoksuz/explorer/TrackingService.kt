package com.ismailoksuz.explorer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Konumu ön plan servisinde alır (ekran kapalıyken de çalışır), filtreler ve GPX'e yazar.
 *
 * - Konum olayları ve dosya yazımı ayrı bir iş parçacığında işlenir, arayüz yavaşlasa bile nokta kaçmaz.
 * - Düşük doğruluklu, eski, zıplayan (imkânsız hızlı) ve dururken biriken gürültü noktaları elenir.
 * - Uygulama sistem tarafından öldürülürse servis kaldığı yerden devam eder (START_STICKY).
 */
class TrackingService : Service() {

    companion object {
        const val ACTION_START = "com.ismailoksuz.explorer.START"
        const val ACTION_PAUSE = "com.ismailoksuz.explorer.PAUSE"
        const val ACTION_RESUME = "com.ismailoksuz.explorer.RESUME"
        const val ACTION_STOP = "com.ismailoksuz.explorer.STOP"
        private const val CHANNEL = "recording"
        private const val NOTIF_ID = 1
        private const val PREFS = "rec"

        private const val MAX_ACC = 35f          // bu doğruluktan kötü noktalar atılır (m)
        private const val FIRST_ACC = 20f        // ilk nokta için daha sıkı (m)
        private const val FIRST_WAIT_MS = 30_000L
        private const val MAX_AGE_MS = 8_000L    // bundan eski konum atılır
        private const val MAX_SPEED = 60.0       // m/s üstü sıçrama = hatalı nokta
        private const val HEARTBEAT_MS = 20_000L // dururken en az bu aralıkla nokta yaz
        private const val STALL_MS = 25_000L     // bu kadar konum gelmezse isteği yenile
    }

    private lateinit var lm: LocationManager
    private lateinit var prefs: SharedPreferences
    private lateinit var thread: HandlerThread
    private lateinit var bg: Handler
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var writer: GpxWriter? = null
    @Volatile private var recording = false
    private var wakeLock: PowerManager.WakeLock? = null

    // yalnızca konum iş parçacığında kullanılır
    private var last: Location? = null
    private var lastAcceptedAt = 0L
    private var startedAt = 0L
    private var rejects = 0

    @Volatile private var lastFixAt = 0L
    private var lastRequestAt = 0L
    private var lastSyncAt = 0L

    private val ticker = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (recording) {
                if (wakeLock?.isHeld != true) acquireWakeLock()
                if (now - maxOf(lastFixAt, lastRequestAt) > STALL_MS) {
                    requestUpdates()
                }
                if (now - lastSyncAt > 30_000L) {
                    lastSyncAt = now
                    bg.post { writer?.sync() }
                }
            }
            notifyUpdate()
            main.postDelayed(this, 5000)
        }
    }

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onLoc(location)
        }

        override fun onProviderEnabled(provider: String) {
            if (provider == LocationManager.GPS_PROVIDER) main.post { Recorder.gpsOff = false }
        }

        override fun onProviderDisabled(provider: String) {
            if (provider == LocationManager.GPS_PROVIDER) main.post { Recorder.gpsOff = true }
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    override fun onCreate() {
        super.onCreate()
        lm = getSystemService(LOCATION_SERVICE) as LocationManager
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        thread = HandlerThread("explorer-loc", android.os.Process.THREAD_PRIORITY_FOREGROUND)
        thread.start()
        bg = Handler(thread.looper)
        val ch = NotificationChannel(CHANNEL, "Kayıt", NotificationManager.IMPORTANCE_LOW)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null) {
            // sistem servisi yeniden başlattı: kayıt açıksa kaldığı yerden devam et
            if (prefs.getBoolean("active", false) && !prefs.getBoolean("paused", false)) {
                startRecording(true)
            } else {
                clearActive()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_START -> startRecording(false)
            ACTION_PAUSE -> pauseRecording()
            ACTION_RESUME -> resumeRecording()
            ACTION_STOP -> stopRecording()
            else -> if (Recorder.state == RecState.IDLE) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    // ---------------------------------------------------------------- kayıt kontrolü

    private fun startRecording(recovered: Boolean) {
        if (Recorder.state != RecState.IDLE) return
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        val name = if (recovered) "$stamp (devam)" else stamp
        try {
            writer = GpxWriter(GpxStore.file(this), name)
        } catch (e: Exception) {
            clearActive()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        prefs.edit().putBoolean("active", true).putBoolean("paused", false).commit()
        Recorder.begin()
        resetFilter()
        recording = true
        requestUpdates()
        acquireWakeLock()
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, 5000)
        notifyUpdate()
    }

    private fun pauseRecording() {
        if (Recorder.state != RecState.RECORDING) return
        recording = false
        try {
            lm.removeUpdates(listener)
        } catch (e: Exception) {
            // yoksay
        }
        prefs.edit().putBoolean("paused", true).commit()
        bg.post { writer?.pause() }
        Recorder.pause()
        notifyUpdate()
    }

    private fun resumeRecording() {
        if (Recorder.state != RecState.PAUSED) return
        prefs.edit().putBoolean("paused", false).commit()
        bg.post {
            writer?.resume()
            resetFilter()
            recording = true
        }
        Recorder.resume()
        requestUpdates()
        notifyUpdate()
    }

    private fun stopRecording() {
        recording = false
        try {
            lm.removeUpdates(listener)
        } catch (e: Exception) {
            // yoksay
        }
        clearActive()
        // bekleyen yazımlar bitsin, sonra oturumu kapat
        val w = writer
        writer = null
        bg.post {
            w?.end()
            w?.close()
        }
        if (Recorder.state != RecState.IDLE) Recorder.end()
        releaseWakeLock()
        main.removeCallbacks(ticker)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun clearActive() {
        prefs.edit().putBoolean("active", false).putBoolean("paused", false).commit()
    }

    private fun resetFilter() {
        last = null
        lastAcceptedAt = 0L
        rejects = 0
        startedAt = SystemClock.elapsedRealtime()
        lastFixAt = startedAt
    }

    private fun requestUpdates() {
        lastRequestAt = SystemClock.elapsedRealtime()
        try {
            lm.removeUpdates(listener)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, bg.looper)
            if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                main.post { Recorder.gpsOff = true }
            }
        } catch (e: SecurityException) {
            stopRecording()
        } catch (e: IllegalArgumentException) {
            main.post { Recorder.gpsOff = true }
        }
    }

    // ---------------------------------------------------------------- konum filtresi (konum iş parçacığı)

    private fun onLoc(loc: Location) {
        if (!recording) return
        val now = SystemClock.elapsedRealtime()
        lastFixAt = now
        val acc = if (loc.hasAccuracy()) loc.accuracy else 99f
        main.post { Recorder.reportFix(acc) }

        // ilk nokta için ilk saniyelerde daha sıkı doğruluk iste (soğuk başlangıç sıçramasını önler)
        val limit = if (last == null && now - startedAt < FIRST_WAIT_MS) FIRST_ACC else MAX_ACC
        if (acc > limit) return

        // eski (önbellekten gelen) konumu at
        val ageMs = (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000L
        if (ageMs > MAX_AGE_MS) return

        val l = last
        if (l != null) {
            val dt = (loc.elapsedRealtimeNanos - l.elapsedRealtimeNanos) / 1e9
            if (dt <= 0.0) return
            val d = l.distanceTo(loc)

            // imkânsız hızlı sıçrama: üst üste 3 kez gelirse gerçek kabul et (ör. tünel çıkışı)
            if (dt < 30.0 && d / dt > MAX_SPEED) {
                rejects++
                if (rejects < 3) return
            }
            rejects = 0

            // dururken GPS titremesini yazma; yine de belirli aralıkla bir nokta yaz
            val moving = loc.hasSpeed() && loc.speed > 1.0f
            val minMove = maxOf(2.5f, acc * 0.5f)
            if (!moving && d < minMove && now - lastAcceptedAt < HEARTBEAT_MS) return
        }

        last = loc
        lastAcceptedAt = now
        writer?.addPoint(loc)
        val lat = loc.latitude
        val lon = loc.longitude
        main.post { Recorder.addPoint(lat, lon) }
    }

    // ---------------------------------------------------------------- pil kilidi / bildirim

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "explorer:rec").apply {
                setReferenceCounted(false)
                acquire(12 * 60 * 60 * 1000L)
            }
        } catch (e: Exception) {
            // yoksay
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            // yoksay
        }
        wakeLock = null
    }

    private fun notifyUpdate() {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        fun action(a: String, code: Int): PendingIntent = PendingIntent.getService(
            this, code, Intent(this, TrackingService::class.java).setAction(a),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val paused = Recorder.state == RecState.PAUSED
        val text = String.format(
            Locale.US, "%.2f km · %s", Recorder.distance / 1000.0, Recorder.fmtTime(Recorder.elapsedMs())
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (paused) "Kayıt duraklatıldı" else "Explorer kayıt alıyor")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        if (paused) {
            b.addAction(0, "Devam", action(ACTION_RESUME, 1))
        } else {
            b.addAction(0, "Duraklat", action(ACTION_PAUSE, 2))
        }
        b.addAction(0, "Bitir", action(ACTION_STOP, 3))
        return b.build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        try {
            lm.removeUpdates(listener)
        } catch (e: Exception) {
            // yoksay
        }
        main.removeCallbacks(ticker)
        releaseWakeLock()
        val w = writer
        writer = null
        // aktif kayıt sistem tarafından kesildiyse dosya zaten geçerli; active bayrağı kalır, servis yeniden başlar
        thread.quitSafely()
        w?.close()
        super.onDestroy()
    }
}

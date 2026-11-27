package com.iso.explorer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.util.Locale

/**
 * Konumu ön plan servisinde alır (ekran kapalıyken de çalışır) ve GPX'e yazar.
 */
class TrackingService : Service() {

    companion object {
        const val ACTION_START = "com.iso.explorer.START"
        const val ACTION_PAUSE = "com.iso.explorer.PAUSE"
        const val ACTION_RESUME = "com.iso.explorer.RESUME"
        const val ACTION_STOP = "com.iso.explorer.STOP"
        private const val CHANNEL = "recording"
        private const val NOTIF_ID = 1
    }

    private lateinit var lm: LocationManager
    private var writer: GpxWriter? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            notifyUpdate()
            handler.postDelayed(this, 5000)
        }
    }

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onLocation(location)
        }

        override fun onProviderEnabled(provider: String) {}

        override fun onProviderDisabled(provider: String) {}

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    override fun onCreate() {
        super.onCreate()
        lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val ch = NotificationChannel(CHANNEL, "Kayıt", NotificationManager.IMPORTANCE_LOW)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_PAUSE -> pauseRecording()
            ACTION_RESUME -> resumeRecording()
            ACTION_STOP -> stopRecording()
            else -> {
                if (Recorder.state == RecState.IDLE) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startRecording() {
        if (Recorder.state != RecState.IDLE) return
        val file = GpxStore.newFile(this)
        writer = GpxWriter(file)
        Recorder.currentFile = file
        Recorder.begin()
        requestUpdates()
        acquireWakeLock()
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 5000)
        notifyUpdate()
    }

    private fun pauseRecording() {
        if (Recorder.state != RecState.RECORDING) return
        lm.removeUpdates(listener)
        Recorder.pause()
        writer?.endSegment()
        notifyUpdate()
    }

    private fun resumeRecording() {
        if (Recorder.state != RecState.PAUSED) return
        Recorder.resume()
        writer?.startSegment()
        requestUpdates()
        notifyUpdate()
    }

    private fun stopRecording() {
        lm.removeUpdates(listener)
        writer?.close()
        writer = null
        if (Recorder.state != RecState.IDLE) Recorder.end()
        releaseWakeLock()
        handler.removeCallbacks(ticker)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun requestUpdates() {
        try {
            lm.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper()
            )
        } catch (e: SecurityException) {
            stopRecording()
        } catch (e: IllegalArgumentException) {
            stopRecording()
        }
    }

    private fun onLocation(loc: Location) {
        if (Recorder.state != RecState.RECORDING) return
        if (loc.hasAccuracy() && loc.accuracy > 60f) return
        writer?.addPoint(loc)
        Recorder.addPoint(loc)
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "explorer:rec").apply {
            acquire(12 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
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
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(if (paused) "Kayıt duraklatıldı" else "Kayıt sürüyor")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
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
        releaseWakeLock()
        writer?.close()
        super.onDestroy()
    }
}

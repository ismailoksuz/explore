package com.iso.explorer

import android.location.Location
import android.os.SystemClock
import org.osmdroid.util.GeoPoint
import java.io.File
import java.util.Locale

enum class RecState { IDLE, RECORDING, PAUSED }

/**
 * Servis ve ekran arasındaki ortak kayıt durumu (aynı süreç, hep ana iş parçacığı).
 */
object Recorder {
    var state = RecState.IDLE
        private set
    val segments = ArrayList<ArrayList<GeoPoint>>()
    var distance = 0.0
        private set
    var currentFile: File? = null
    var onChange: (() -> Unit)? = null

    private var accumMs = 0L
    private var resumedAt = 0L

    fun elapsedMs(): Long {
        val running = if (state == RecState.RECORDING) SystemClock.elapsedRealtime() - resumedAt else 0L
        return accumMs + running
    }

    fun begin() {
        segments.clear()
        segments.add(ArrayList())
        distance = 0.0
        accumMs = 0L
        resumedAt = SystemClock.elapsedRealtime()
        state = RecState.RECORDING
        fire()
    }

    fun pause() {
        if (state != RecState.RECORDING) return
        accumMs += SystemClock.elapsedRealtime() - resumedAt
        state = RecState.PAUSED
        fire()
    }

    fun resume() {
        if (state != RecState.PAUSED) return
        segments.add(ArrayList())
        resumedAt = SystemClock.elapsedRealtime()
        state = RecState.RECORDING
        fire()
    }

    fun end() {
        if (state == RecState.RECORDING) accumMs += SystemClock.elapsedRealtime() - resumedAt
        state = RecState.IDLE
        fire()
    }

    fun addPoint(loc: Location) {
        if (segments.isEmpty()) return
        val seg = segments[segments.size - 1]
        if (seg.isNotEmpty()) {
            val p = seg[seg.size - 1]
            val out = FloatArray(1)
            Location.distanceBetween(p.latitude, p.longitude, loc.latitude, loc.longitude, out)
            distance += out[0]
        }
        seg.add(GeoPoint(loc.latitude, loc.longitude))
        fire()
    }

    fun fmtTime(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
    }

    private fun fire() {
        onChange?.invoke()
    }
}

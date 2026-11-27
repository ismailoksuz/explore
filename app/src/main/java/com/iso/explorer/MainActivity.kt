package com.iso.explorer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import java.util.Locale

class MainActivity : Activity() {

    private class Live(val casing: Polyline, val line: Polyline, var count: Int = 0)

    private lateinit var prefs: SharedPreferences
    private lateinit var map: MapView
    private lateinit var panel: LinearLayout
    private lateinit var stats: TextView
    private lateinit var primary: Button
    private lateinit var secondary: Button
    private lateinit var themeBtn: TextView
    private val circles = ArrayList<TextView>()

    private var dark = false
    private var follow = false
    private var fitted = false
    private var prevState = RecState.IDLE
    private var locOverlay: MyLocationNewOverlay? = null
    private var pending: (() -> Unit)? = null

    private val saved = ArrayList<Polyline>()
    private val live = ArrayList<Live>()
    private val handler = Handler(Looper.getMainLooper())
    private val yellow = Color.parseColor("#FFD60A")

    private val tick = object : Runnable {
        override fun run() {
            refreshStats()
            handler.postDelayed(this, 1000)
        }
    }

    // ---------------------------------------------------------------- yaşam döngüsü

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("app", MODE_PRIVATE)
        dark = prefs.getBoolean("dark", false)

        val osm = Configuration.getInstance()
        osm.load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
        osm.userAgentValue = packageName
        osm.osmdroidBasePath = File(filesDir, "osm")
        osm.osmdroidTileCache = File(cacheDir, "tiles")

        buildUi()
        applyTheme()
        if (hasLocationPerm()) enableLocation()
        loadSaved()
    }

    override fun onStart() {
        super.onStart()
        Recorder.onChange = {
            syncLive()
            updateUi()
            refreshStats()
            if (follow && Recorder.state == RecState.RECORDING) {
                val segs = Recorder.segments
                if (segs.isNotEmpty() && segs[segs.size - 1].isNotEmpty()) {
                    val s = segs[segs.size - 1]
                    map.controller.animateTo(s[s.size - 1])
                }
            }
        }
        syncLive()
        updateUi()
        handler.post(tick)
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        locOverlay?.enableMyLocation()
    }

    override fun onPause() {
        locOverlay?.disableMyLocation()
        map.onPause()
        super.onPause()
    }

    override fun onStop() {
        Recorder.onChange = null
        handler.removeCallbacks(tick)
        super.onStop()
    }

    // ---------------------------------------------------------------- arayüz

    private fun dpf(v: Float): Float = v * resources.displayMetrics.density
    private fun dp(v: Int): Int = dpf(v.toFloat()).toInt()

    private fun round(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dpf(radiusDp.toFloat())
    }

    private fun circle(label: String, onClick: () -> Unit): TextView {
        val tv = TextView(this)
        tv.text = label
        tv.textSize = 20f
        tv.gravity = Gravity.CENTER
        tv.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(dp(46), dp(46))
        lp.topMargin = dp(8)
        tv.layoutParams = lp
        circles.add(tv)
        return tv
    }

    private fun pill(): Button {
        val b = Button(this)
        b.isAllCaps = false
        b.textSize = 16f
        b.typeface = Typeface.DEFAULT_BOLD
        b.stateListAnimator = null
        return b
    }

    private fun buildUi() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val root = FrameLayout(this)

        map = MapView(this)
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.isTilesScaledToDpi = true
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        map.minZoomLevel = 3.0
        map.controller.setZoom(11.0)
        map.controller.setCenter(GeoPoint(40.2, 29.1))
        map.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) follow = false
            false
        }
        root.addView(map, FrameLayout.LayoutParams(match, match))

        // alt panel: süre/km + düğmeler
        panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.setPadding(dp(16), dp(12), dp(16), dp(14))

        stats = TextView(this)
        stats.textSize = 22f
        stats.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        stats.gravity = Gravity.CENTER
        panel.addView(stats, LinearLayout.LayoutParams(match, wrap))

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        primary = pill()
        secondary = pill()
        row.addView(primary, LinearLayout.LayoutParams(0, dp(52), 1f))
        val slp = LinearLayout.LayoutParams(0, dp(52), 1f)
        slp.leftMargin = dp(10)
        row.addView(secondary, slp)
        val rlp = LinearLayout.LayoutParams(match, wrap)
        rlp.topMargin = dp(10)
        panel.addView(row, rlp)

        val plp = FrameLayout.LayoutParams(match, wrap, Gravity.BOTTOM)
        plp.setMargins(dp(14), 0, dp(14), dp(18))
        root.addView(panel, plp)

        // sağ alt: tema, konum, +, -
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        themeBtn = circle("☾") { toggleTheme() }
        col.addView(themeBtn)
        col.addView(circle("◎") { locate() })
        col.addView(circle("+") { map.controller.zoomIn() })
        col.addView(circle("−") { map.controller.zoomOut() })
        val clp = FrameLayout.LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.END)
        clp.setMargins(0, 0, dp(14), dp(150))
        root.addView(col, clp)

        // sağ üst: GPX paylaş
        val share = circle("GPX") { shareAll() }
        share.textSize = 11f
        share.typeface = Typeface.DEFAULT_BOLD
        val slp2 = FrameLayout.LayoutParams(dp(46), dp(46), Gravity.TOP or Gravity.END)
        slp2.setMargins(0, dp(14), dp(14), 0)
        root.addView(share, slp2)

        primary.setOnClickListener { onPrimary() }
        secondary.setOnClickListener { confirmStop() }

        setContentView(root)
    }

    private fun applyTheme() {
        val bg = if (dark) 0xEE1C1C1E.toInt() else 0xEEFFFFFF.toInt()
        val fg = if (dark) 0xFFF2F2F2.toInt() else 0xFF111111.toInt()
        panel.background = round(bg, 24)
        stats.setTextColor(fg)
        for (c in circles) {
            val d = GradientDrawable()
            d.shape = GradientDrawable.OVAL
            d.setColor(bg)
            c.background = d
            c.setTextColor(fg)
        }
        themeBtn.text = if (dark) "☀" else "☾"
        primary.background = round(yellow, 26)
        primary.setTextColor(Color.BLACK)
        secondary.background = round(0xFFE5484D.toInt(), 26)
        secondary.setTextColor(Color.WHITE)
        map.overlayManager.tilesOverlay.setColorFilter(if (dark) TilesOverlay.INVERT_COLORS else null)
        map.invalidate()
    }

    private fun toggleTheme() {
        dark = !dark
        prefs.edit().putBoolean("dark", dark).apply()
        applyTheme()
    }

    private fun updateUi() {
        val st = Recorder.state
        when (st) {
            RecState.IDLE -> {
                primary.text = "●  Kaydı başlat"
                secondary.visibility = android.view.View.GONE
            }
            RecState.RECORDING -> {
                primary.text = "❚❚  Duraklat"
                secondary.text = "■  Bitir"
                secondary.visibility = android.view.View.VISIBLE
            }
            RecState.PAUSED -> {
                primary.text = "▶  Devam"
                secondary.text = "■  Bitir"
                secondary.visibility = android.view.View.VISIBLE
            }
        }
        if (prevState != RecState.IDLE && st == RecState.IDLE) {
            clearLive()
            loadSaved()
        }
        prevState = st
    }

    private fun refreshStats() {
        stats.text = when (Recorder.state) {
            RecState.IDLE -> "Hazır"
            RecState.RECORDING -> String.format(
                Locale.US, "%s  ·  %.2f km", Recorder.fmtTime(Recorder.elapsedMs()), Recorder.distance / 1000.0
            )
            RecState.PAUSED -> String.format(
                Locale.US, "%s  ·  %.2f km  ·  duraklatıldı",
                Recorder.fmtTime(Recorder.elapsedMs()), Recorder.distance / 1000.0
            )
        }
    }

    // ---------------------------------------------------------------- kayıt kontrolü

    private fun startSvc(action: String) {
        val i = Intent(this, TrackingService::class.java)
        i.action = action
        ContextCompat.startForegroundService(this, i)
    }

    private fun onPrimary() {
        when (Recorder.state) {
            RecState.IDLE -> ensurePerms {
                follow = true
                startSvc(TrackingService.ACTION_START)
                askBatteryOnce()
            }
            RecState.RECORDING -> startSvc(TrackingService.ACTION_PAUSE)
            RecState.PAUSED -> startSvc(TrackingService.ACTION_RESUME)
        }
    }

    private fun confirmStop() {
        AlertDialog.Builder(this)
            .setTitle("Kaydı bitir?")
            .setMessage("Kayıt GPX olarak kaydedilecek.")
            .setPositiveButton("Bitir") { _, _ -> startSvc(TrackingService.ACTION_STOP) }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun askBatteryOnce() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName) || prefs.getBoolean("bat", false)) return
        prefs.edit().putBoolean("bat", true).apply()
        AlertDialog.Builder(this)
            .setTitle("Kesintisiz kayıt için")
            .setMessage("Telefon pil tasarrufu için kaydı kapatmasın diye bu uygulamayı pil optimizasyonundan çıkar.")
            .setPositiveButton("Ayarla") { _, _ ->
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (e: Exception) {
                    // yoksay
                }
            }
            .setNegativeButton("Şimdi değil", null)
            .show()
    }

    // ---------------------------------------------------------------- izinler / konum

    private fun hasLocationPerm(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun ensurePerms(then: () -> Unit) {
        val need = ArrayList<String>()
        if (!hasLocationPerm()) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION)
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.isEmpty()) {
            then()
            return
        }
        pending = then
        requestPermissions(need.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val action = pending
        pending = null
        if (hasLocationPerm()) {
            enableLocation()
            action?.invoke()
        } else {
            Toast.makeText(this, "Kayıt için konum izni gerekli", Toast.LENGTH_LONG).show()
        }
    }

    private fun enableLocation() {
        if (locOverlay != null) return
        val o = MyLocationNewOverlay(GpsMyLocationProvider(this), map)
        o.enableMyLocation()
        o.runOnFirstFix {
            runOnUiThread {
                val p = o.myLocation
                if (!fitted && p != null) {
                    map.controller.setZoom(15.0)
                    map.controller.animateTo(p)
                }
            }
        }
        map.overlays.add(o)
        locOverlay = o
    }

    private fun locate() {
        val p = locOverlay?.myLocation
        if (p != null) {
            follow = true
            map.controller.animateTo(p)
        } else if (!hasLocationPerm()) {
            ensurePerms { }
        } else {
            Toast.makeText(this, "Konum bekleniyor…", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------------------------------------------------------- harita çizimi

    private fun poly(pts: List<GeoPoint>?, color: Int, widthDp: Float): Polyline {
        val p = Polyline()
        p.outlinePaint.color = color
        p.outlinePaint.strokeWidth = dpf(widthDp)
        p.outlinePaint.strokeCap = Paint.Cap.ROUND
        p.outlinePaint.strokeJoin = Paint.Join.ROUND
        if (pts != null) p.setPoints(pts)
        return p
    }

    private fun loadSaved() {
        val skip = if (Recorder.state != RecState.IDLE) Recorder.currentFile else null
        Thread {
            val all = ArrayList<List<GeoPoint>>()
            for (f in GpxStore.listFiles(this@MainActivity)) {
                if (skip != null && f == skip) continue
                try {
                    all.addAll(GpxStore.load(f))
                } catch (e: Exception) {
                    // bozuk dosyayı atla
                }
            }
            runOnUiThread {
                for (p in saved) map.overlays.remove(p)
                saved.clear()
                var idx = 0
                for (seg in all) {
                    val c = poly(seg, Color.argb(90, 0, 0, 0), 6.5f)
                    val l = poly(seg, yellow, 3.5f)
                    map.overlays.add(idx++, c)
                    map.overlays.add(idx++, l)
                    saved.add(c)
                    saved.add(l)
                }
                map.invalidate()
                if (!fitted && all.isNotEmpty()) {
                    fitted = true
                    val flat = ArrayList<GeoPoint>()
                    for (s in all) flat.addAll(s)
                    val bb = BoundingBox.fromGeoPoints(flat)
                    map.post { map.zoomToBoundingBox(bb, false, dp(60)) }
                }
            }
        }.start()
    }

    private fun clearLive() {
        for (l in live) {
            map.overlays.remove(l.casing)
            map.overlays.remove(l.line)
        }
        live.clear()
        map.invalidate()
    }

    private fun syncLive() {
        val segs = Recorder.segments
        if (Recorder.state == RecState.IDLE) return
        if (live.size > segs.size) clearLive()
        while (live.size < segs.size) {
            val c = poly(null, Color.argb(90, 0, 0, 0), 6.5f)
            val l = poly(null, yellow, 3.5f)
            map.overlays.add(c)
            map.overlays.add(l)
            live.add(Live(c, l))
        }
        for (i in segs.indices) {
            val lv = live[i]
            val s = segs[i]
            while (lv.count < s.size) {
                lv.casing.addPoint(s[lv.count])
                lv.line.addPoint(s[lv.count])
                lv.count++
            }
        }
        map.invalidate()
    }

    // ---------------------------------------------------------------- paylaş

    private fun shareAll() {
        val cur = Recorder.currentFile
        val files = GpxStore.listFiles(this).filter { Recorder.state == RecState.IDLE || it != cur }
        if (files.isEmpty()) {
            Toast.makeText(this, "Henüz kayıt yok", Toast.LENGTH_SHORT).show()
            return
        }
        val uris = ArrayList<Uri>()
        for (f in files) uris.add(FileProvider.getUriForFile(this, "$packageName.fileprovider", f))
        val i = Intent(Intent.ACTION_SEND_MULTIPLE)
        i.type = "*/*"
        i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "GPX dosyalarını paylaş"))
    }
}

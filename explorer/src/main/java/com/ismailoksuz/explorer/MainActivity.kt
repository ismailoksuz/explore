package com.ismailoksuz.explorer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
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
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import java.io.File
import java.util.Locale
import kotlin.math.abs

class MainActivity : Activity() {

    private class Live(val casing: Polyline, val line: Polyline, var count: Int = 0)

    private lateinit var prefs: SharedPreferences
    private lateinit var lm: LocationManager
    private lateinit var map: MapView
    private lateinit var root: SwipeRoot
    private lateinit var uiLayer: FrameLayout
    private lateinit var panel: LinearLayout
    private lateinit var stats: TextView
    private lateinit var primary: Button
    private lateinit var secondary: Button
    private lateinit var themeBtn: TextView
    private val circles = ArrayList<TextView>()
    private val dot = DotOverlay()
    private var splash: SplashView? = null

    private var dark = false
    private var follow = false
    private var fitted = false
    private var clean = false
    private var centered = false
    private var lastGpsAt = 0L
    private var prevState = RecState.IDLE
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

    private val locListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onFix(location)
        }

        override fun onProviderEnabled(provider: String) {}

        override fun onProviderDisabled(provider: String) {}

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    // ---------------------------------------------------------------- yaşam döngüsü

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("app", MODE_PRIVATE)
        lm = getSystemService(LOCATION_SERVICE) as LocationManager
        dark = prefs.getBoolean("dark", false)

        val osm = Configuration.getInstance()
        osm.load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
        osm.userAgentValue = packageName
        osm.osmdroidBasePath = File(filesDir, "osm")
        osm.osmdroidTileCache = File(cacheDir, "tiles")

        buildUi()
        applyTheme()
        loadSaved()

        val sp = SplashView(this)
        splash = sp
        root.addView(sp, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        handler.postDelayed({ hideSplash() }, 2300)
    }

    private fun hideSplash() {
        val sp = splash ?: return
        splash = null
        sp.animate().alpha(0f).setDuration(380).withEndAction { root.removeView(sp) }.start()
        if (!prefs.getBoolean("asked", false)) {
            prefs.edit().putBoolean("asked", true).apply()
            ensurePerms { }
        }
        if (!prefs.getBoolean("hint", false)) {
            prefs.edit().putBoolean("hint", true).apply()
            Toast.makeText(
                this,
                "Alt panelde sağa kaydır: sadece harita. Geri dönmek için geri tuşu ya da alttan sola kaydır.",
                Toast.LENGTH_LONG
            ).show()
        }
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
        startLocation()
        if (clean) setSystemBars(false)
    }

    override fun onPause() {
        stopLocation()
        map.onPause()
        super.onPause()
    }

    override fun onStop() {
        Recorder.onChange = null
        handler.removeCallbacks(tick)
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (clean) setClean(false) else super.onBackPressed()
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
        root = SwipeRoot(this)
        root.setBackgroundColor(Color.parseColor("#0B0B0C"))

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
        map.overlays.add(dot)
        root.addView(map, FrameLayout.LayoutParams(match, match))

        // arayüz katmanı: kaydırınca tamamen kaybolur, geriye sadece harita kalır
        uiLayer = FrameLayout(this)
        root.addView(uiLayer, FrameLayout.LayoutParams(match, match))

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
        uiLayer.addView(panel, plp)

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
        uiLayer.addView(col, clp)

        // sağ üst: GPX (dokun: paylaş, uzun bas: içe aktar)
        val share = circle("GPX") { shareFile() }
        share.textSize = 11f
        share.typeface = Typeface.DEFAULT_BOLD
        share.setOnLongClickListener {
            importPick()
            true
        }
        val slp2 = FrameLayout.LayoutParams(dp(46), dp(46), Gravity.TOP or Gravity.END)
        slp2.setMargins(0, dp(14), dp(14), 0)
        uiLayer.addView(share, slp2)

        primary.setOnClickListener { onPrimary() }
        secondary.setOnClickListener { confirmStop() }

        setContentView(root)
    }

    /** Alt şeritte yatay kaydırma: sağa = sadece harita, sola = arayüzü geri getir. */
    private inner class SwipeRoot(c: Context) : FrameLayout(c) {
        private var sx = 0f
        private var sy = 0f
        private var tracking = false
        private var armed = false
        private val slop = ViewConfiguration.get(c).scaledTouchSlop

        private fun inZone(y: Float): Boolean =
            if (!clean) y >= panel.top.toFloat() else y >= height - dpf(80f)

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.x
                    sy = e.y
                    armed = false
                    tracking = splash == null && inZone(e.y)
                }
                MotionEvent.ACTION_POINTER_DOWN -> tracking = false
                MotionEvent.ACTION_MOVE -> if (tracking) {
                    val dx = e.x - sx
                    val dy = e.y - sy
                    if (abs(dx) > slop * 2 && abs(dx) > abs(dy) * 2) {
                        val ok = if (!clean) dx > 0 else dx < 0
                        if (ok) {
                            armed = true
                            return true
                        }
                        tracking = false
                    }
                }
            }
            return false
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_UP -> {
                    if (armed && abs(e.x - sx) > dpf(80f)) setClean(!clean)
                    armed = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> armed = false
            }
            return armed
        }
    }

    @Suppress("DEPRECATION")
    private fun setSystemBars(hidden: Boolean) {
        window.decorView.systemUiVisibility = if (hidden) {
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        } else {
            View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    private fun setClean(c: Boolean) {
        if (clean == c) return
        clean = c
        if (c) {
            uiLayer.animate().alpha(0f).translationX(dpf(70f)).setDuration(220)
                .withEndAction { if (clean) uiLayer.visibility = View.GONE }.start()
            setSystemBars(true)
        } else {
            uiLayer.visibility = View.VISIBLE
            uiLayer.animate().alpha(1f).translationX(0f).setDuration(220).start()
            setSystemBars(false)
        }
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
                secondary.visibility = View.GONE
            }
            RecState.RECORDING -> {
                primary.text = "❚❚  Duraklat"
                secondary.text = "■  Bitir"
                secondary.visibility = View.VISIBLE
            }
            RecState.PAUSED -> {
                primary.text = "▶  Devam"
                secondary.text = "■  Bitir"
                secondary.visibility = View.VISIBLE
            }
        }
        if (prevState != RecState.IDLE && st == RecState.IDLE) {
            clearLive()
            loadSaved()
        }
        prevState = st
    }

    private fun refreshStats() {
        val base = String.format(
            Locale.US, "%s  ·  %.2f km", Recorder.fmtTime(Recorder.elapsedMs()), Recorder.distance / 1000.0
        )
        stats.text = when (Recorder.state) {
            RecState.IDLE -> if (Recorder.gpsOff) "Hazır  ·  GPS kapalı" else "Hazır"
            RecState.RECORDING -> {
                val now = android.os.SystemClock.elapsedRealtime()
                val tag = when {
                    Recorder.gpsOff -> "GPS kapalı!"
                    Recorder.lastFixAt == 0L || now - Recorder.lastFixAt > 10_000L -> "GPS aranıyor…"
                    else -> String.format(Locale.US, "±%.0f m", Recorder.accuracy)
                }
                "$base  ·  $tag"
            }
            RecState.PAUSED -> "$base  ·  duraklatıldı"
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
                if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    Toast.makeText(this, "Konum (GPS) kapalı, aç", Toast.LENGTH_LONG).show()
                }
            }
            RecState.RECORDING -> startSvc(TrackingService.ACTION_PAUSE)
            RecState.PAUSED -> startSvc(TrackingService.ACTION_RESUME)
        }
    }

    private fun confirmStop() {
        AlertDialog.Builder(this)
            .setTitle("Kaydı bitir?")
            .setMessage("Bu oturum ortak GPX dosyasına kaydedilmiş olarak kalır.")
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
            startLocation()
            action?.invoke()
        } else {
            Toast.makeText(this, "Kayıt için konum izni gerekli", Toast.LENGTH_LONG).show()
        }
    }

    /** Haritadaki mavi nokta için ekran açıkken hafif konum dinleyicisi. */
    private fun startLocation() {
        if (!hasLocationPerm()) return
        try {
            lm.removeUpdates(locListener)
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 0f, locListener, Looper.getMainLooper())
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 4000L, 0f, locListener, Looper.getMainLooper())
            }
            if (dot.pos == null) {
                val k = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                if (k != null) onFix(k)
            }
        } catch (e: SecurityException) {
            // izin yok
        } catch (e: IllegalArgumentException) {
            // sağlayıcı yok
        }
    }

    private fun stopLocation() {
        try {
            lm.removeUpdates(locListener)
        } catch (e: Exception) {
            // yoksay
        }
    }

    private fun onFix(l: Location) {
        val now = android.os.SystemClock.elapsedRealtime()
        val isGps = l.provider == LocationManager.GPS_PROVIDER
        if (isGps) lastGpsAt = now
        else if (now - lastGpsAt < 10_000L) return
        val p = GeoPoint(l.latitude, l.longitude)
        dot.pos = p
        if (!centered && !fitted) {
            centered = true
            map.controller.setZoom(16.0)
            map.controller.setCenter(p)
        }
        if (follow) map.controller.animateTo(p)
        map.invalidate()
    }

    private fun locate() {
        val p = dot.pos
        if (p != null) {
            follow = true
            map.controller.animateTo(p)
        } else if (!hasLocationPerm()) {
            ensurePerms { }
        } else {
            Toast.makeText(this, "Konum bekleniyor…", Toast.LENGTH_SHORT).show()
        }
    }

    /** Kendi konum işaretimiz: sade mavi nokta (insan simgesi yok). */
    private inner class DotOverlay : Overlay() {
        var pos: GeoPoint? = null
        private val pt = Point()
        private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(55, 30, 136, 229) }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 136, 229) }

        override fun draw(c: Canvas, osmv: MapView, shadow: Boolean) {
            if (shadow) return
            val p = pos ?: return
            osmv.projection.toPixels(p, pt)
            val x = pt.x.toFloat()
            val y = pt.y.toFloat()
            c.drawCircle(x, y, dpf(18f), halo)
            c.drawCircle(x, y, dpf(8.5f), ring)
            c.drawCircle(x, y, dpf(6f), core)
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
        val skipLast = Recorder.state != RecState.IDLE
        Thread {
            val all: List<List<GeoPoint>> = try {
                GpxStore.load(GpxStore.file(this@MainActivity), skipLast)
            } catch (e: Exception) {
                emptyList()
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
            // mavi nokta hep en üstte kalsın
            val at = map.overlays.indexOf(dot).let { if (it < 0) map.overlays.size else it }
            map.overlays.add(at, c)
            map.overlays.add(at + 1, l)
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

    // ---------------------------------------------------------------- paylaş / içe aktar

    private fun shareFile() {
        val f = GpxStore.file(this)
        if (!f.exists() || f.length() < 200) {
            Toast.makeText(this, "Henüz kayıt yok", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        val i = Intent(Intent.ACTION_SEND)
        i.type = "*/*"
        i.putExtra(Intent.EXTRA_STREAM, uri)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "explorer.gpx paylaş"))
    }

    private fun importPick() {
        if (Recorder.state != RecState.IDLE) {
            Toast.makeText(this, "Önce kaydı bitir", Toast.LENGTH_SHORT).show()
            return
        }
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try {
            startActivityForResult(i, 77)
        } catch (e: Exception) {
            Toast.makeText(this, "Dosya seçici açılamadı", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 77 || resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        data.data?.let { uris.add(it) }
        val clip = data.clipData
        if (clip != null) for (n in 0 until clip.itemCount) uris.add(clip.getItemAt(n).uri)
        if (uris.isEmpty()) return
        Toast.makeText(this, "İçe aktarılıyor…", Toast.LENGTH_SHORT).show()
        Thread {
            var count = 0
            for (u in uris.distinct()) {
                try {
                    val text = contentResolver.openInputStream(u)?.bufferedReader()?.use { it.readText() } ?: continue
                    count += GpxStore.importText(this, text)
                } catch (e: Exception) {
                    // bozuk dosyayı atla
                }
            }
            runOnUiThread {
                Toast.makeText(this, "$count iz eklendi", Toast.LENGTH_LONG).show()
                fitted = false
                loadSaved()
            }
        }.start()
    }
}

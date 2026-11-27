package com.iso.explorer

import android.content.Context
import org.osmdroid.util.GeoPoint
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object GpxStore {
    private val pointRe = Regex("<trkpt\\s+lat=\"([^\"]+)\"\\s+lon=\"([^\"]+)\"")

    fun dir(ctx: Context): File {
        val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        val d = File(base, "gpx")
        d.mkdirs()
        return d
    }

    fun newFile(ctx: Context): File {
        val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return File(dir(ctx), "$name.gpx")
    }

    fun listFiles(ctx: Context): List<File> {
        val files = dir(ctx).listFiles { f -> f.isFile && f.extension.equals("gpx", ignoreCase = true) }
        return files?.sortedBy { it.name } ?: emptyList()
    }

    /** Haritada göstermek için noktaları seyrelterek (yaklaşık 5 m aralık) okur. */
    fun load(file: File): List<List<GeoPoint>> {
        val text = file.readText()
        val out = ArrayList<List<GeoPoint>>()
        val parts = text.split("<trkseg>")
        for (i in 1 until parts.size) {
            val seg = ArrayList<GeoPoint>()
            var last: GeoPoint? = null
            var lastRaw: GeoPoint? = null
            for (m in pointRe.findAll(parts[i])) {
                val lat = m.groupValues[1].toDoubleOrNull() ?: continue
                val lon = m.groupValues[2].toDoubleOrNull() ?: continue
                val p = GeoPoint(lat, lon)
                lastRaw = p
                val l = last
                if (l == null || l.distanceToAsDouble(p) > 5.0) {
                    seg.add(p)
                    last = p
                }
            }
            if (lastRaw != null && last != null && lastRaw !== last) seg.add(lastRaw)
            if (seg.size > 1) out.add(seg)
        }
        return out
    }
}

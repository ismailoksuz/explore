package com.ismailoksuz.explorer

import android.content.Context
import org.osmdroid.util.GeoPoint
import java.io.File

object GpxStore {
    private val ptRe = Regex("<trkpt\\b([^>]*)>")
    private val latRe = Regex("\\blat\\s*=\\s*\"([^\"]+)\"")
    private val lonRe = Regex("\\blon\\s*=\\s*\"([^\"]+)\"")
    private val trkRe = Regex("<trk>.*?</trk>", RegexOption.DOT_MATCHES_ALL)

    fun dir(ctx: Context): File {
        val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        val d = File(base, "gpx")
        d.mkdirs()
        return d
    }

    /** Bütün kayıtların toplandığı tek dosya. */
    fun file(ctx: Context): File = File(dir(ctx), "explorer.gpx")

    /**
     * Haritada göstermek için noktaları seyrelterek (yaklaşık 5 m aralık) okur.
     * skipLastTrk: şu an kaydedilen oturumu atlar (o canlı çizilir).
     */
    fun load(file: File, skipLastTrk: Boolean): List<List<GeoPoint>> {
        if (!file.exists()) return emptyList()
        val text = file.readText()
        val trks = text.split("<trk>")
        val out = ArrayList<List<GeoPoint>>()
        val last = if (skipLastTrk) trks.size - 1 else trks.size
        for (t in 1 until last) {
            val parts = trks[t].split("<trkseg>")
            for (i in 1 until parts.size) {
                val seg = ArrayList<GeoPoint>()
                var kept: GeoPoint? = null
                var raw: GeoPoint? = null
                for (m in ptRe.findAll(parts[i])) {
                    val attrs = m.groupValues[1]
                    val lat = latRe.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
                    val lon = lonRe.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
                    val p = GeoPoint(lat, lon)
                    raw = p
                    val k = kept
                    if (k == null || k.distanceToAsDouble(p) > 5.0) {
                        seg.add(p)
                        kept = p
                    }
                }
                if (raw != null && kept != null && raw !== kept) seg.add(raw)
                if (seg.size > 1) out.add(seg)
            }
        }
        return out
    }

    /** Başka bir GPX'in izlerini ortak dosyaya ekler. Kaç iz eklendiğini döndürür. */
    fun importText(ctx: Context, text: String): Int {
        val blocks = trkRe.findAll(text).map { it.value }.toList()
        if (blocks.isEmpty()) return 0
        val w = GpxWriter(file(ctx), null)
        try {
            w.appendTracks(blocks.joinToString("\n", postfix = "\n"))
        } finally {
            w.close()
        }
        return blocks.size
    }
}

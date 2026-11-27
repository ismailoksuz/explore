package com.ismailoksuz.explorer

import android.location.Location
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Tek bir explorer.gpx dosyasına yazar. Her oturum dosyada ayrı bir <trk> olur.
 *
 * Noktalar geldikçe dosyanın sonuna yazılır; kapanış etiketleri her seferinde noktaların
 * hemen arkasına yeniden yazılır. Böylece uygulama öldürülse, telefon kapansa bile dosya
 * her an geçerli bir GPX olarak kalır ve bir sonraki açılışta kaldığı yerden devam eder.
 */
class GpxWriter(file: File, session: String?) {

    companion object {
        private const val HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<gpx version=\"1.0\" creator=\"Explorer\" xmlns=\"http://www.topografix.com/GPX/1/0\">\n"
        private const val END = "</gpx>\n"
        private const val FOOT_SEG = " </trkseg>\n</trk>\n</gpx>\n"
        private const val FOOT_TRK = "</trk>\n</gpx>\n"
    }

    private val raf: RandomAccessFile
    private var pos = 0L

    // 0: açık iz yok, 1: trkseg açık, 2: trk açık ama trkseg kapalı (duraklatıldı)
    private var mode = 0
    private val timeFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    init {
        if (file.exists() && file.length() > 0 && !looksValid(file)) {
            // bozuk dosyayı silme, yedeğini al
            try {
                file.copyTo(File(file.parentFile, "explorer-bozuk-${System.currentTimeMillis()}.gpx"), true)
            } catch (e: Exception) {
                // yoksay
            }
            file.writeText("")
        }
        raf = RandomAccessFile(file, "rw")
        if (raf.length() == 0L) {
            raf.write(HEAD.toByteArray())
            pos = raf.filePointer
        } else {
            // sondaki </gpx> hariç hepsi kalır; önceki iz (kesilmiş olsa bile) zaten kapalı
            pos = raf.length() - END.length
        }
        if (session != null) {
            commit("<trk>\n <name>$session</name>\n <trkseg>\n", 1)
        } else {
            commit("", 0)
        }
    }

    private fun looksValid(file: File): Boolean {
        return try {
            RandomAccessFile(file, "r").use { r ->
                val len = r.length()
                val n = minOf(len, 64L).toInt()
                val buf = ByteArray(n)
                r.seek(len - n)
                r.readFully(buf)
                String(buf, Charsets.UTF_8).endsWith(END)
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun commit(text: String, newMode: Int) {
        if (text.isNotEmpty()) {
            raf.seek(pos)
            raf.write(text.toByteArray())
            pos = raf.filePointer
        }
        mode = newMode
        val foot = when (mode) {
            1 -> FOOT_SEG
            2 -> FOOT_TRK
            else -> END
        }
        raf.seek(pos)
        raf.write(foot.toByteArray())
        raf.setLength(raf.filePointer)
    }

    @Synchronized
    fun addPoint(loc: Location) {
        if (mode != 1) return
        val sb = StringBuilder(160)
        sb.append(String.format(Locale.US, "  <trkpt lat=\"%.8f\" lon=\"%.8f\">", loc.latitude, loc.longitude))
        if (loc.hasAltitude()) sb.append(String.format(Locale.US, "<ele>%.1f</ele>", loc.altitude))
        sb.append("<time>").append(timeFmt.format(Date(loc.time))).append("</time>")
        if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 0.5f) {
            sb.append(String.format(Locale.US, "<course>%.0f</course>", loc.bearing))
        }
        sb.append(String.format(Locale.US, "<speed>%.2f</speed>", if (loc.hasSpeed()) loc.speed else 0f))
        sb.append("</trkpt>\n")
        commit(sb.toString(), 1)
    }

    @Synchronized
    fun pause() {
        if (mode != 1) return
        commit(" </trkseg>\n", 2)
    }

    @Synchronized
    fun resume() {
        if (mode != 2) return
        commit(" <trkseg>\n", 1)
    }

    /** Oturumu kapatır (dosya yine geçerli GPX kalır). */
    @Synchronized
    fun end() {
        when (mode) {
            1 -> commit(" </trkseg>\n</trk>\n", 0)
            2 -> commit("</trk>\n", 0)
        }
    }

    /** Dışarıdan içe aktarılan hazır <trk> bloklarını ekler. */
    @Synchronized
    fun appendTracks(text: String) {
        if (mode != 0) return
        commit(text, 0)
    }

    /** İşletim sistemi tamponunu diske yazdırır (ani elektrik kesintisine karşı). */
    @Synchronized
    fun sync() {
        try {
            raf.fd.sync()
        } catch (e: Exception) {
            // yoksay
        }
    }

    @Synchronized
    fun close() {
        try {
            raf.close()
        } catch (e: Exception) {
            // yoksay
        }
    }
}

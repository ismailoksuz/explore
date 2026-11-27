package com.iso.explorer

import android.location.Location
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * GPX'i noktaları geldikçe yazar. Dosyanın sonuna her seferinde kapanış etiketleri yazılır,
 * bir sonraki nokta bunların üstüne biner; böylece uygulama ya da telefon kapansa bile
 * dosya her an geçerli bir GPX olarak kalır.
 */
class GpxWriter(file: File) {
    private val raf = RandomAccessFile(file, "rw")
    private var pos = 0L
    private var segOpen = true
    private val timeFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    init {
        val name = file.nameWithoutExtension
        raf.setLength(0)
        val head = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<gpx version=\"1.0\" creator=\"Explorer ISO\" xmlns=\"http://www.topografix.com/GPX/1/0\">\n" +
            "<name>$name</name>\n" +
            "<trk>\n <name>$name</name>\n <trkseg>\n"
        raf.write(head.toByteArray())
        pos = raf.filePointer
        writeFooter()
    }

    private fun footer(): String = (if (segOpen) " </trkseg>\n" else "") + "</trk>\n</gpx>\n"

    private fun writeFooter() {
        raf.seek(pos)
        raf.write(footer().toByteArray())
        raf.setLength(raf.filePointer)
    }

    private fun append(text: String) {
        raf.seek(pos)
        raf.write(text.toByteArray())
        pos = raf.filePointer
        writeFooter()
    }

    @Synchronized
    fun addPoint(loc: Location) {
        if (!segOpen) return
        val sb = StringBuilder()
        sb.append(String.format(Locale.US, "  <trkpt lat=\"%.8f\" lon=\"%.8f\">", loc.latitude, loc.longitude))
        if (loc.hasAltitude()) sb.append(String.format(Locale.US, "<ele>%.1f</ele>", loc.altitude))
        sb.append("<time>").append(timeFmt.format(Date(loc.time))).append("</time>")
        sb.append(String.format(Locale.US, "<speed>%.2f</speed>", if (loc.hasSpeed()) loc.speed else 0f))
        sb.append("</trkpt>\n")
        append(sb.toString())
    }

    @Synchronized
    fun endSegment() {
        if (!segOpen) return
        raf.seek(pos)
        raf.write(" </trkseg>\n".toByteArray())
        pos = raf.filePointer
        segOpen = false
        writeFooter()
    }

    @Synchronized
    fun startSegment() {
        if (segOpen) return
        raf.seek(pos)
        raf.write(" <trkseg>\n".toByteArray())
        pos = raf.filePointer
        segOpen = true
        writeFooter()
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

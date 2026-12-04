package app.gripbridge.sessions

import android.util.JsonWriter
import java.io.Writer
import java.time.Instant
import java.util.concurrent.Executors

internal enum class RideFormat(val extension: String, val mime: String) {
    GPX("gpx", "application/gpx+xml"), CSV("csv", "text/csv"), JSON("json", "application/json")
}

internal object RideExport {
    // A document provider can block on storage or sync. Keep that off the ride recorder's queue.
    val worker = Executors.newSingleThreadExecutor()

    fun write(track: RideTrack, format: RideFormat, output: Writer) {
        when (format) {
            RideFormat.GPX -> gpx(track, output)
            RideFormat.CSV -> csv(track, output)
            RideFormat.JSON -> json(track, output)
        }
    }

    private fun time(millis: Long) = Instant.ofEpochMilli(millis).toString()

    private fun gpx(track: RideTrack, output: Writer) {
        output.write("""<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="OpenBridge" xmlns="http://www.topografix.com/GPX/1/1" xmlns:opengrip="https://opengrip.app/telemetry/1">
<trk><name>OpenBridge ride</name>
""")
        var segment: Int? = null
        for (fix in track.fixes) {
            if (fix.segment != segment) {
                if (segment != null) output.write("</trkseg>\n")
                output.write("<trkseg>\n")
                segment = fix.segment
            }
            output.write("""<trkpt lat="${fix.latitude}" lon="${fix.longitude}">""")
            fix.elevation?.let { output.write("<ele>$it</ele>") }
            output.write("<time>${time(fix.time)}</time>")
            if (fix.speed != null) output.write("<extensions><opengrip:speed_mps>${fix.speed}</opengrip:speed_mps></extensions>")
            output.write("</trkpt>\n")
        }
        if (segment != null) output.write("</trkseg>\n")
        output.write("</trk>\n")
        if (track.markers.isNotEmpty()) {
            output.write("<extensions>\n")
            for (marker in track.markers) output.write("""<opengrip:highlight time="${time(marker)}"/>""" + "\n")
            output.write("</extensions>\n")
        }
        output.write("</gpx>\n")
    }

    private fun csv(track: RideTrack, output: Writer) {
        output.write("type,timestamp,latitude,longitude,elevation_m,speed_mps,accuracy_m,segment\n")
        for (fix in track.fixes) {
            output.write(listOf("sample", time(fix.time), fix.latitude, fix.longitude,
                fix.elevation, fix.speed, fix.accuracy, fix.segment).joinToString(",") { it?.toString().orEmpty() } + "\n")
        }
        for (marker in track.markers) output.write("marker,${time(marker)},,,,,,\n")
    }

    private fun json(track: RideTrack, output: Writer) {
        val writer = JsonWriter(output)
        writer.beginObject()
        writer.name("version").value(1L)
        writer.name("startedAt").value(time(track.ride.started))
        writer.name("endedAt").value(time(checkNotNull(track.ride.ended)))
        writer.name("interrupted").value(track.ride.interrupted)
        writer.name("samples").beginArray()
        for (fix in track.fixes) {
            writer.beginObject()
            writer.name("timestamp").value(time(fix.time))
            writer.name("latitude").value(fix.latitude)
            writer.name("longitude").value(fix.longitude)
            fix.elevation?.let { writer.name("elevation_m").value(it) }
            fix.speed?.let { writer.name("speed_mps").value(it.toDouble()) }
            fix.accuracy?.let { writer.name("accuracy_m").value(it.toDouble()) }
            writer.name("segment").value(fix.segment.toLong())
            writer.endObject()
        }
        writer.endArray().name("markers").beginArray()
        for (marker in track.markers) writer.beginObject().name("timestamp").value(time(marker)).endObject()
        writer.endArray().endObject()
        writer.flush()
    }
}

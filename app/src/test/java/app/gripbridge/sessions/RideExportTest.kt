package app.gripbridge.sessions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringWriter
import java.io.Writer
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

class RideExportTest {
    @Test fun blockedDocumentWriterDoesNotBlockQueuedRecordingWork() {
        val writerEntered = CountDownLatch(1)
        val releaseWriter = CountDownLatch(1)
        val writer = object : Writer() {
            override fun write(chars: CharArray, offset: Int, length: Int) {
                writerEntered.countDown()
                check(releaseWriter.await(5, TimeUnit.SECONDS))
            }

            override fun flush() = Unit
            override fun close() = Unit
        }
        val track = RideTrack(Ride("test", 0, 5_000, false), emptyList(), listOf(2_250))
        val export = RideExport.worker.submit { RideExport.write(track, RideFormat.CSV, writer) }
        try {
            assertTrue(writerEntered.await(2, TimeUnit.SECONDS))
            val recordingWorkFinished = CountDownLatch(1)
            RideStore.worker.execute { recordingWorkFinished.countDown() }
            assertTrue(recordingWorkFinished.await(2, TimeUnit.SECONDS))
        } finally {
            releaseWriter.countDown()
            export.get(2, TimeUnit.SECONDS)
        }
    }

    @Test fun gpxStoresHighlightsInRootExtensionWithoutCreatingWaypoints() {
        val start = Instant.parse("2026-11-24T07:00:00Z").toEpochMilli()
        val fix = RideFix(start, 1.0, 2.0, 3.0, 4f, null, 0)
        val ride = Ride("test", start, start + 5000, false)
        val output = StringWriter()
        RideExport.write(RideTrack(ride, listOf(fix), listOf(start + 2250)), RideFormat.GPX, output)
        val xml = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(output.toString().byteInputStream())
        val namespace = "http://www.topografix.com/GPX/1/1"
        assertEquals("OpenBridge", xml.documentElement.getAttribute("creator"))
        assertEquals(1, xml.getElementsByTagNameNS(namespace, "trkpt").length)
        assertEquals(0, xml.getElementsByTagNameNS(namespace, "wpt").length)
        val highlights = xml.getElementsByTagNameNS("https://opengrip.app/telemetry/1", "highlight")
        assertEquals(1, highlights.length)
        val highlight = highlights.item(0)
        assertEquals("gpx", highlight.parentNode.parentNode.localName)
        assertEquals("2026-11-24T07:00:02.250Z", highlight.attributes.getNamedItem("time").nodeValue)
    }
}

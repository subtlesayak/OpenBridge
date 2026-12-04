package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class SonyDecoderTest {
    @Test fun capturedButtonsAndEdges() {
        val d = SonyCommandDecoder()
        val vectors = listOf(
            "010F" to SonyEvent(SonyKey.MOVIE,Edge.PRESS), "010E" to SonyEvent(SonyKey.MOVIE,Edge.RELEASE),
            "0121" to SonyEvent(SonyKey.C1,Edge.PRESS), "0120" to SonyEvent(SonyKey.C1,Edge.RELEASE),
            "0115" to SonyEvent(SonyKey.AF_ON, Edge.PRESS), "0114" to SonyEvent(SonyKey.AF_ON, Edge.RELEASE),
            "0107" to SonyEvent(SonyKey.SHUTTER_HALF,Edge.PRESS), "0109" to SonyEvent(SonyKey.SHUTTER_FULL,Edge.PRESS),
            "0108" to SonyEvent(SonyKey.SHUTTER_FULL,Edge.RELEASE), "0106" to SonyEvent(SonyKey.SHUTTER_HALF,Edge.RELEASE),
            "024510" to SonyEvent(SonyKey.TELE,Edge.PRESS,16), "024550" to SonyEvent(SonyKey.TELE,Edge.HOLD,80),
            "024400" to SonyEvent(SonyKey.TELE,Edge.RELEASE), "024710" to SonyEvent(SonyKey.WIDE,Edge.PRESS,16),
            "024750" to SonyEvent(SonyKey.WIDE,Edge.HOLD,80), "024600" to SonyEvent(SonyKey.WIDE,Edge.RELEASE),
            "026D20" to SonyEvent(SonyKey.FOCUS_FAR, Edge.PRESS, 32),
            "026D20" to SonyEvent(SonyKey.FOCUS_FAR, Edge.HOLD, 32),
            "026C00" to SonyEvent(SonyKey.FOCUS_FAR, Edge.RELEASE),
            "026B20" to SonyEvent(SonyKey.FOCUS_NEAR, Edge.PRESS, 32),
            "026B20" to SonyEvent(SonyKey.FOCUS_NEAR, Edge.HOLD, 32),
            "026A00" to SonyEvent(SonyKey.FOCUS_NEAR, Edge.RELEASE),
        )
        vectors.forEachIndexed { i,(raw,event) -> assertEquals(raw,event,d.decode(hexBytes(raw),i*100L)) }
    }
    @Test fun malformedPacketsNeverBecomeMovie() {
        listOf("","01","00","000F","020F","010F00","0245","024400FF","024410","01FF").forEach {
            assertNull(it,SonyCommandDecoder().decode(hexBytes(it),0))
        }
        assertNull(SonyCommandDecoder().decode(ByteArray(2048),0))
    }
    @Test fun repeatedMovieIsHoldAndReleaseCannotBePress() {
        val d = SonyCommandDecoder()
        assertEquals(Edge.PRESS,d.decode(hexBytes("010F"),0)?.edge)
        assertEquals(Edge.HOLD,d.decode(hexBytes("010F"),500)?.edge)
        assertEquals(Edge.RELEASE,d.decode(hexBytes("010E"),600)?.edge)
        assertEquals(Edge.PRESS,d.decode(hexBytes("010F"),700)?.edge)
    }
    @Test fun debounceBounceButPreserveFirstAfterReconnect() {
        val d = SonyCommandDecoder()
        d.decode(hexBytes("010F"),0); d.decode(hexBytes("010E"),5)
        assertNull(d.decode(hexBytes("010F"),20))
        d.reset()
        assertEquals(Edge.PRESS,d.decode(hexBytes("010F"),21)?.edge)
    }
    @Test fun zoomAcceptsIntensityVariantsAndStopsOnRelease() {
        val d = SonyCommandDecoder()
        assertEquals(255,d.decode(hexBytes("0245FF"),0)?.intensity)
        assertEquals(Edge.RELEASE,d.decode(hexBytes("024400"),100)?.edge)
        assertEquals(Edge.PRESS,d.decode(hexBytes("024510"),200)?.edge)
    }
    @Test fun keysDoNotSuppressOneAnother() {
        val d = SonyCommandDecoder()
        assertEquals(Edge.PRESS,d.decode(hexBytes("010F"),0)?.edge)
        assertEquals(Edge.PRESS,d.decode(hexBytes("0121"),1)?.edge)
    }
}

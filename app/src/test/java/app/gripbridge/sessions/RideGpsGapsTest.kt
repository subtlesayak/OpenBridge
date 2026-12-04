package app.gripbridge.sessions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RideGpsGapsTest {
    @Test fun gapCheckDeadlineMovesWithFreshFixesAndStopsDuringAnOpenGap() {
        val ms = 1_000_000L
        val gaps = RideGpsGaps(1_000 * ms, 50_000L)
        assertEquals(10_000L, gaps.millisUntilGap(1_000 * ms))
        assertEquals(1L, gaps.millisUntilGap(10_999 * ms))
        assertEquals(0L, gaps.millisUntilGap(11_000 * ms))
        gaps.addFix(20_000 * ms)
        assertEquals(9_500L, gaps.millisUntilGap(20_500 * ms))
        assertEquals(0L, gaps.millisUntilGap(40_000 * ms))
    }

    @Test fun liveCountIncludesOpenGapWithoutCountingItAgainWhenGpsReturns() {
        val second = 1_000_000_000L
        val gaps = RideGpsGaps(second, 1000L)
        assertNull(gaps.addFix(0))
        assertEquals(0, gaps.count(10 * second))
        assertEquals(1, gaps.count(11 * second))
        assertEquals(13_000L, gaps.addFix(13 * second))
        assertEquals(1, gaps.count(13 * second))
        assertEquals(0, gaps.segment)
        assertNull(gaps.addFix(13 * second))
        assertEquals(2, gaps.count(23 * second))
        assertEquals(24_000L, gaps.addFix(24 * second))
        assertEquals(1, gaps.segment)
        assertEquals(2, gaps.count(24 * second))
        assertEquals(3, gaps.count(34 * second))
    }

    @Test fun fixesHighlightsAndRideEndShareTheSameClockAndGapBoundaries() {
        val millisecond = 1_000_000L
        val startedNanos = 25_500 * millisecond
        val startedMillis = 1_760_000_000_000L
        val gaps = RideGpsGaps(startedNanos, startedMillis)
        val firstTime = checkNotNull(gaps.addFix(startedNanos + 9_999 * millisecond))
        val highlight = gaps.timestamp(startedNanos + 10_250 * millisecond)
        val lastTime = checkNotNull(gaps.addFix(startedNanos + 20_000 * millisecond))
        val endedNanos = startedNanos + 30_000 * millisecond
        val ride = Ride("ride", startedMillis, gaps.timestamp(endedNanos), false)
        val first = RideFix(firstTime, 0.0, 0.0, null, null, null, 0)
        val last = first.copy(time = lastTime, segment = gaps.segment)
        val track = RideTrack(ride, listOf(first, last), listOf(highlight))
        assertEquals(startedMillis + 9_999L, first.time)
        assertEquals(startedMillis + 10_250L, track.markers.single())
        assertEquals(startedMillis + 20_000L, last.time)
        assertEquals(startedMillis + 30_000L, ride.ended)
        assertEquals(2, gaps.count(endedNanos))
        assertEquals(gaps.count(endedNanos), track.gpsGapCount())
    }

    @Test fun futureFixTimestampDoesNotDelayLiveOutage() {
        val second = 1_000_000_000L
        val gaps = RideGpsGaps(second, 1_000L)
        assertEquals(2_000L, gaps.addFix(60 * second, receivedNanos = 2 * second))
        assertEquals(0, gaps.count(11 * second))
        assertEquals(1, gaps.count(12 * second))
        assertEquals(13_000L, gaps.addFix(13 * second))
        assertEquals(1, gaps.segment)
    }

    @Test fun delayedHighlightUsesDetectionTimeAndRejectsInputsOutsideTheRide() {
        val second = 1_000_000_000L
        val ride = RideGpsGaps(10 * second, startedMillis = 50_000L)
        val handledAt = 18 * second

        assertEquals(55_000L, ride.highlightTimestamp(15 * second, handledAt))
        assertEquals(58_000L, ride.highlightTimestamp(null, handledAt))
        assertNull(ride.highlightTimestamp(10 * second - 1, handledAt))
        assertNull(ride.highlightTimestamp(handledAt + 1, handledAt))
    }

    @Test fun savedCountIncludesInitialAndFinalGapsAndPreservesExistingSegments() {
        val ride = Ride("ride", 1000L, 41_000L, false)
        val first = RideFix(11_000L, 0.0, 0.0, null, null, null, 0)
        val last = first.copy(time = 31_000L, segment = 1)
        assertEquals(3, RideTrack(ride, listOf(first, last), emptyList()).gpsGapCount())
        assertEquals(1, RideTrack(ride, emptyList(), emptyList()).gpsGapCount())
        val shortRide = ride.copy(ended = 10_999L)
        assertEquals(0, RideTrack(shortRide, emptyList(), emptyList()).gpsGapCount())
    }
}

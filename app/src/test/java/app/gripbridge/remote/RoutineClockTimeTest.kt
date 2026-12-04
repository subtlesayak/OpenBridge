package app.gripbridge.remote

import java.time.LocalTime
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class RoutineClockTimeTest {
    @Test fun tomorrowUsesTheSelectedTimeEvenIfItDidNotExistToday() {
        assertEquals(
            ZonedDateTime.parse("2026-03-09T02:30-04:00[America/New_York]"),
            nextRoutineClockTime(
                ZonedDateTime.parse("2026-03-08T12:00-04:00[America/New_York]"),
                LocalTime.of(2, 30),
            ),
        )
    }

    @Test fun repeatedTimeUsesItsNextOccurrence() {
        assertEquals(
            ZonedDateTime.parse("2026-11-01T01:30-05:00[America/New_York]"),
            nextRoutineClockTime(
                ZonedDateTime.parse("2026-11-01T01:45-04:00[America/New_York]"),
                LocalTime.of(1, 30),
            ),
        )
    }
}

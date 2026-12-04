package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class BleScanBackoffTest {
    @Test fun rapidRetriesRespectRollingWindowAndSurviveRadioReset() {
        val policy = BleScanBackoff()
        for (time in listOf(0L, 1000L, 2000L, 3000L)) {
            assertEquals(0L, policy.delayMs(time)); policy.started(time)
        }
        assertEquals(26100L, policy.delayMs(4000))
        assertEquals(1L, policy.delayMs(30099))
        assertEquals(0L, policy.delayMs(30100))
        policy.started(30100)
        assertEquals(1000L, policy.delayMs(30100))
    }
    @Test fun failuresBackOffExponentiallyAndSuccessfulResultResetsFailureCountOnly() {
        val policy = BleScanBackoff()
        var time = 1000L
        for (delay in listOf(1000L,2000L,4000L,8000L,16000L,30000L,30000L)) {
            policy.failed(time)
            assertEquals(delay,policy.delayMs(time)); time += delay
        }
        policy.receivedResult(); policy.failed(time)
        assertEquals(1000L,policy.delayMs(time))
    }
    @Test fun oneSecondGapAlsoLimitsNonFailingUserRestarts() {
        val policy = BleScanBackoff(); policy.started(500)
        policy.receivedResult()
        assertEquals(999L,policy.delayMs(501))
        assertEquals(0L,policy.delayMs(1500))
    }

    @Test fun platformQuotaRejectionWaitsForAnEntireWindow() {
        val policy = BleScanBackoff()
        policy.quotaRejected(5_000)
        assertEquals(30_100L, policy.delayMs(5_000))
        assertEquals(25_100L, policy.delayMs(10_000))
        assertEquals(1L, policy.delayMs(35_099))
        assertEquals(0L, policy.delayMs(35_100))
    }
}

package app.gripbridge.interop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BleInspectionSamplesTest {
    @Test
    fun repeatedAdvertisementsOnlyCountWhenPayloadChanges() {
        val samples = BleInspectionSamples()
        samples.record(byteArrayOf(1, 2), changesOnly = true)
        samples.record(byteArrayOf(1, 2), changesOnly = true)
        assertEquals(1, samples.snapshot().single().occurrences)

        samples.record(byteArrayOf(1, 3), changesOnly = true)
        samples.record(byteArrayOf(1, 2), changesOnly = true)
        assertEquals(listOf(2, 1), samples.snapshot().map { it.occurrences })
    }

    @Test
    fun matchingNotificationsCountIndividuallyAndKeepTheirSignature() {
        val samples = BleInspectionSamples()
        samples.record(byteArrayOf(5))
        val first = samples.snapshot().single()
        samples.record(byteArrayOf(6))
        assertNotEquals(first.signature, samples.snapshot().first().signature)
        samples.record(byteArrayOf(5))
        assertEquals(first.copy(occurrences = 2), samples.snapshot().first())
    }

    @Test
    fun onlyKeepsTheEightMostRecentlyObservedSignatures() {
        val samples = BleInspectionSamples()
        samples.record(byteArrayOf(0))
        val oldest = samples.snapshot().single()
        for (value in 1..8) samples.record(byteArrayOf(value.toByte()))
        assertEquals(8, samples.snapshot().size)
        assertEquals(false, oldest in samples.snapshot())
    }
}

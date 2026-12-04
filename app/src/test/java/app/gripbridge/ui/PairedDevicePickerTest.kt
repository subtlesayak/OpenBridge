package app.gripbridge.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PairedDevicePickerTest {
    private val devices = (1..50).reversed().map {
        PairedDeviceChoice("device-$it", "Laptop %02d".format(it))
    }

    @Test fun selectedDeviceStaysAtTheTopOfTheFullList() {
        val results = pairedDeviceMatches(devices, "device-42", "")
        assertEquals(50, results.size)
        assertEquals("device-42", results.first().address)
        assertEquals("device-1", results[1].address)
    }

    @Test fun searchFindsTheLastDeviceWithoutSelectingAnotherPairing() {
        assertEquals(listOf("device-50"),
            pairedDeviceMatches(devices, "device-42", "  LAPTOP 50 ").map { it.address })
        assertEquals(emptyList<PairedDeviceChoice>(), pairedDeviceMatches(devices, "device-42", "Casio"))
    }
}

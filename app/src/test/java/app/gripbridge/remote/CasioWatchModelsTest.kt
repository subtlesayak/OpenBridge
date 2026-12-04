package app.gripbridge.remote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CasioWatchModelsTest {
    @Test fun acceptsSupportedFamiliesAndTheirVariants() {
        for (name in listOf("CASIO ABL-100WE", "CASIO ABL-100WEG", "casio gw-b5600bc",
            "CASIO GMW-B5000D-1", "CASIO DW-B5600", "CASIO GA-B2100")) {
            assertTrue(name, CasioWatchModels.supportsButtonInput(name))
        }
    }

    @Test fun rejectsUnrelatedDevicesAndModelNumberCollisions() {
        for (name in listOf(null, "CASIO GBD-200", "CASIO GA-B21000", "Watch GW-B5600", "CASIO")) {
            assertFalse(name, CasioWatchModels.supportsButtonInput(name))
        }
    }
}

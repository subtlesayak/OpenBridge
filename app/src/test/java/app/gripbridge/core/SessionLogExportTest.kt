package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException

class SessionLogExportTest {
    @get:Rule val temporary=TemporaryFolder()
    @Test fun opaqueSavedTokenReopensTheExactSnapshotInANewActivityOwner() {
        val folder=temporary.newFolder();val snapshot="Original log\nwith Unicode: × and →\n"
        val token=SessionLogExport(folder).prepare(snapshot)
        val recreated=SessionLogExport(folder);val output=ByteArrayOutputStream()
        recreated.write(token) { output };assertArrayEquals(snapshot.toByteArray(Charsets.UTF_8),output.toByteArray())
        recreated.discard(token);assertFalse(java.io.File(folder,token).exists())
    }
    @Test fun newAndPreviouslyPreparedExportsRedactPairingCodes() {
        val folder=temporary.newFolder();val store=SessionLogExport(folder)
        val log="DJI verification code: 1234. Confirm on the camera.\nFirmware version 5678"
        val safe="DJI verification code: [redacted]. Confirm on the camera.\nFirmware version 5678"
        val token=store.prepare(log);val snapshot=java.io.File(folder,token)
        assertEquals(safe,snapshot.readText())
        snapshot.writeText(log)
        val output=ByteArrayOutputStream()
        store.write(token) { output }
        assertEquals(safe,output.toString("UTF-8"))
    }
    @Test fun nullOrBrokenProviderStreamsCannotBeReportedAsWritten() {
        val store=SessionLogExport(temporary.newFolder());val token=store.prepare("snapshot")
        try { store.write(token) { null };fail() } catch(_:IOException) {}
        try { store.write(token) { object:java.io.OutputStream() { override fun write(value:Int) { throw IOException("provider unavailable") } } };fail() } catch(_:IOException) {}
        val retry=ByteArrayOutputStream();store.write(token) { retry };assertEquals("snapshot",retry.toString("UTF-8"))
    }
    @Test fun missingSnapshotOrUntrustedTokenNeverOpensTheDestination() {
        val store=SessionLogExport(temporary.newFolder())
        for(token in listOf(null,"../outside","a".repeat(32))) {
            var opened=false
            try { store.write(token) { opened=true;ByteArrayOutputStream() };fail() } catch(_:IOException) {}
            assertFalse(opened)
        }
    }
}

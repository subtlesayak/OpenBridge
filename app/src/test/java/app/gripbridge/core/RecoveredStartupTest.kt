package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class RecoveredStartupTest {
    @Test fun onlyExplicitUserActivationWhileResumedMayStart() {
        for (event in BridgeStartup.ActivityEvent.entries) for(resumed in listOf(false,true)) {
            var starts=0;var prompts=0
            BridgeStartup.requestFromActivity({true},{true},{prompts++},{prompts++},{starts++},{throw it},event,resumed)
            assertEquals(if(event == BridgeStartup.ActivityEvent.USER_ACTIVATION && resumed) 1 else 0,starts)
            assertEquals(0,prompts)
        }
    }
    @Test fun lifecycleEventsDoNotEvenRequestPermissionsOrRadio() {
        for(event in BridgeStartup.ActivityEvent.entries.filter { it != BridgeStartup.ActivityEvent.USER_ACTIVATION }) {
            BridgeStartup.requestFromActivity({error("Permissions queried")},{error("Radio queried")},
                {error("Permission prompt")},{error("Radio prompt")},{error("Started")},{throw it},event,true)
        }
    }
    @Test fun unknownExtrasAreNeverStringifiedOrTreatedAsVerifiedOrigin() {
        val hostile=object { override fun toString():String=error("Must not stringify") }
        val r=BridgeStartup.captureServiceReceipt(null,hostile,3,3,false)
        assertEquals(BridgeStartup.CommandAction.NONE,r.action)
        assertEquals(BridgeStartup.ClaimedOrigin.UNKNOWN,r.claimedOrigin)
        assertTrue(r.redelivery);assertTrue(r.retry);assertTrue(r.line().contains("sender=unverified"))
    }
    @Test fun receiptFlagsAndActionsRemainDistinctFromAuthorization() {
        val r=BridgeStartup.captureServiceReceipt("START","UI_USER_ACTIVATION",5,0,true)
        assertEquals(BridgeStartup.CommandAction.START,r.action)
        assertTrue(r.activeBefore);assertFalse(r.retry);assertFalse(r.redelivery)
        assertEquals(BridgeStartup.CommandAction.STOP,BridgeStartup.commandAction("STOP"))
        assertEquals(BridgeStartup.CommandAction.OTHER,BridgeStartup.commandAction("anything"))
    }
}

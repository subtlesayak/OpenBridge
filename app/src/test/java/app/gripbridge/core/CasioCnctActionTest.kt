package app.gripbridge.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CasioCnctActionTest {
    @Test fun findPreservesTheLegacyTargetCycleAndAcceptsNamedProfiles() {
        assertEquals(CasioFindAction.NEXT_TARGET, CasioFindAction.fromPreference(null, true))
        assertEquals(CasioFindAction.UNASSIGNED, CasioFindAction.fromPreference(null, false))
        assertEquals(CasioFindAction.NEXT_PROFILE, CasioFindAction.fromPreference("NEXT_PROFILE", false))
    }

    @Test fun holdSlotsPreserveOldSwapsAndAcceptTheSameActions() {
        assertEquals(CasioHoldSlot.FIND, CasioHoldSlot.forGesture(find = false, legacySwapped = true))
        assertEquals(CasioHoldSlot.CNCT, CasioHoldSlot.forGesture(find = true, legacySwapped = true))
        assertEquals(CasioHoldSlot.FIND, CasioHoldSlot.forGesture(find = true, legacySwapped = false))
        assertEquals(CasioCnctAction.NEXT_TARGET, CasioHoldSlot.FIND.action(null, CasioFindAction.NEXT_TARGET))
        assertEquals(CasioCnctAction.RUN_ROUTINE, CasioHoldSlot.FIND.action(null, CasioFindAction.ROUTINE))
        assertEquals(CasioCnctAction.START_TIMER, CasioHoldSlot.FIND.action("START_TIMER", CasioFindAction.NEXT_TARGET))
        assertEquals(CasioCnctAction.WATCH_READY, CasioHoldSlot.FIND.action("WATCH_READY", CasioFindAction.NEXT_TARGET))
        assertEquals(CasioCnctAction.NEXT_PROFILE, CasioHoldSlot.CNCT.action("NEXT_PROFILE", CasioFindAction.ROUTINE))
    }

    @Test fun shortPressRespectsLegacyCaptureAndUsesSharedActionCommands() {
        assertEquals(CasioShortAction.SHUTTER, CasioShortAction.fromPreference(null, true))
        assertEquals(CasioShortAction.UNASSIGNED, CasioShortAction.fromPreference(null, false))
        assertEquals(CasioCnctAction.CAMERA_START.command,
            CasioShortAction.fromPreference("START_RECORDING", true).command)
        assertEquals(CasioCnctAction.RIDE_HIGHLIGHT.command, CasioShortAction.RIDE_HIGHLIGHT.command)
        assertEquals(CasioCnctAction.PHONE_PLAY_PAUSE.command, CasioShortAction.PHONE_PLAY_PAUSE.command)
        assertEquals(CnctCommand.PhoneMedia(MediaMappingAction.RESUME_LAST),
            CasioShortAction.fromPreference("PHONE_RESUME_LAST", true).command)
        assertEquals(CasioCnctAction.PHONE_PREVIOUS_TRACK.command,
            CasioShortAction.fromPreference("PHONE_PREVIOUS_TRACK", true).command)
        assertEquals(CasioCnctAction.PHONE_NEXT_TRACK.command,
            CasioShortAction.fromPreference("PHONE_NEXT_TRACK", true).command)
        assertEquals(CnctCommand.Shazam, CasioShortAction.fromPreference("SHAZAM", true).command)
        assertEquals(CnctCommand.Shazam, CasioCnctAction.fromPreference("SHAZAM").command)
        assertEquals(CasioCnctAction.DESKTOP_PLAY_PAUSE.command, CasioShortAction.COMPUTER_PLAY_PAUSE.command)
    }

    @Test fun oldOrUnknownSettingsKeepTheWatchReadyDiagnostic() {
        assertEquals(CasioCnctAction.WATCH_READY, CasioCnctAction.fromPreference(null))
        assertEquals(CasioCnctAction.WATCH_READY, CasioCnctAction.fromPreference("removed_action"))
    }

    @Test fun identicalMediaLabelsKeepTheirOwnPersistedTarget() {
        val phone = CasioCnctAction.fromPreference("PHONE_PLAY_PAUSE")
        val desktop = CasioCnctAction.fromPreference("DESKTOP_PLAY_PAUSE")

        assertEquals(CnctCommand.PhoneMedia(MediaMappingAction.PLAY_PAUSE), phone.command)
        assertEquals(CnctCommand.DesktopMedia(MediaMappingAction.PLAY_PAUSE), desktop.command)
        assertEquals("Phone · Play or pause", phone.summary)
        assertEquals("Desktop · Play or pause", desktop.summary)
    }
    @Test fun shortcutValuesAreValidatedBeforeSavingOrRunning() {
        assertEquals("com.example.app", CnctCommand.Shortcut.APP.normalize("com.example.app"))
        assertNull(CnctCommand.Shortcut.APP.normalize("content://other"))
        assertEquals("90", CnctCommand.Shortcut.TIMER.normalize("090"))
        assertNull(CnctCommand.Shortcut.TIMER.normalize("0"))
        assertNull(CnctCommand.Shortcut.TIMER.normalize("86401"))
        assertEquals("0", CnctCommand.Shortcut.ALARM.normalize("0"))
        assertNull(CnctCommand.Shortcut.ALARM.normalize("1440"))
        assertEquals("https://example.org/path", CnctCommand.Shortcut.WEBSITE.normalize("example.org/path"))
        assertNull(CnctCommand.Shortcut.WEBSITE.normalize("file:///private"))
        assertNull(CnctCommand.Shortcut.WEBSITE.normalize("https://user:password@example.org"))
    }

    @Test fun dialerShortcutAcceptsPhoneNumbersAndRejectsControlCodes() {
        val dial = CnctCommand.Shortcut.DIAL
        assertEquals("+12025550123", dial.normalize("+1 (202) 555-0123"))
        assertNull(dial.normalize("*#06#"))
        assertNull(dial.normalize("5550123;456"))
        assertNull(dial.normalize("tel:5550123"))
    }

    @Test fun handsFreePhoneActionsRequireFullPersonalNumbers() {
        val handsFree = listOf(CnctCommand.Shortcut.CALL_CONTACT, CnctCommand.Shortcut.SOS_TEXT)
        for (shortcut in handsFree) {
            assertEquals(true, shortcut.handsFree)
            assertEquals("+12025550123", shortcut.normalize("+1 (202) 555-0123"))
            assertNull(shortcut.normalize("112"))
            assertNull(shortcut.normalize("5550123,44"))
        }
        assertEquals("", CnctCommand.Shortcut.VOICE_NOTE.normalize(""))
    }

    @Test fun profileSwitchAssignmentsFallBackToWatchReady() {
        assertEquals(CasioCnctAction.WATCH_READY, CasioCnctAction.fromPreference("PROFILE_NEXT"))
        assertEquals(CasioCnctAction.WATCH_READY, CasioCnctAction.fromPreference("PROFILE_PHONE"))
    }
}

package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test
import java.util.ArrayDeque

/** Routing/order tests with asynchronous delivery; these do not execute Android's FGS timeout. */
class BridgeStartupTest {
    private class BoundHost {
        var permissions = true
        var bluetooth = true
        val bound = true
        var alive = true
        var active = false
        var foreground = false
        var ordinaryRequests = 0
        var foregroundRequests = 0
        var foregroundDeadlinePending = false
        var permissionPrompts = 0
        var bluetoothPrompts = 0
        var promotions = 0
        var bluetoothStarts = 0
        var stopRequests = 0
        var promotionFailure: Exception? = null
        var bluetoothFailure: Exception? = null
        val failures = mutableListOf<Exception>()
        val events = mutableListOf<String>()
        val pending = ArrayDeque<() -> Unit>()

        fun requestFromVisibleActivity() = BridgeStartup.requestFromActivity(
            hasPermissions = { permissions },
            bluetoothEnabled = { bluetooth },
            requestPermissions = { permissionPrompts++ },
            requestBluetooth = { bluetoothPrompts++ },
            startService = ::requestOrdinaryService,
            failed = failures::add,
        )

        private fun requestOrdinaryService() {
            ordinaryRequests++
            events += "ordinary request"
            pending.add(::deliverStart)
        }

        // Negative control: this is the old contract, whose deadline can survive
        // stopSelf when a bound service remains alive. Production routing above
        // deliberately receives the ordinary-start port instead.
        fun requestForegroundServiceForControl() {
            foregroundRequests++
            foregroundDeadlinePending = true
            pending.add(::deliverStart)
        }

        private fun deliverStart() = BridgeStartup.startService(
            active = active,
            hasPermissions = { permissions },
            bluetoothEnabled = { bluetooth },
            promoteForeground = {
                events += "promote"
                promotionFailure?.let { throw it }
                promotions++
                foreground = true
                foregroundDeadlinePending = false
            },
            startBluetooth = {
                events += "Bluetooth"
                bluetoothStarts++
                active = true
                bluetoothFailure?.let { throw it }
            },
            failed = { error ->
                failures += error
                events += "cleanup"
                stopRequests++
                active = false
                foreground = false
                if (!bound) alive = false
            },
        )

        fun deliverNext() = pending.removeFirst().invoke()
    }

    @Test fun permissionPromptEndsTheRequestWithoutQueuedStartup() {
        val host = BoundHost().apply { permissions = false }
        host.requestFromVisibleActivity()
        assertEquals(1, host.permissionPrompts)
        assertEquals(0, host.bluetoothPrompts)
        assertEquals(0, host.ordinaryRequests)
        assertEquals(0, host.foregroundRequests)
        assertEquals(0, host.bluetoothStarts)
        assertTrue(host.pending.isEmpty())

        host.permissions = true
        assertTrue(host.pending.isEmpty())
        assertEquals(0, host.ordinaryRequests)
        host.requestFromVisibleActivity()
        host.deliverNext()
        assertEquals(1, host.bluetoothStarts)
    }

    @Test fun bluetoothPromptEndsTheRequestWithoutAutomaticReplay() {
        val host = BoundHost().apply { bluetooth = false }
        host.requestFromVisibleActivity()
        assertEquals(0, host.permissionPrompts)
        assertEquals(1, host.bluetoothPrompts)
        assertEquals(0, host.ordinaryRequests)
        assertEquals(0, host.foregroundRequests)
        assertFalse(host.foregroundDeadlinePending)

        host.bluetooth = true
        assertTrue(host.pending.isEmpty())
        assertEquals(0, host.bluetoothStarts)
        host.requestFromVisibleActivity()
        host.deliverNext()
        assertEquals(1, host.bluetoothStarts)
    }

    @Test fun validRequestUsesOrdinaryAsynchronousDeliveryThenPromotesBeforeBluetooth() {
        val host = BoundHost()
        host.requestFromVisibleActivity()
        assertEquals(1, host.ordinaryRequests)
        assertEquals(0, host.foregroundRequests)
        assertFalse(host.foregroundDeadlinePending)
        assertFalse(host.foreground)
        assertEquals(0, host.bluetoothStarts)

        host.deliverNext()
        assertEquals(listOf("ordinary request", "promote", "Bluetooth"), host.events)
        assertTrue(host.foreground)
        assertTrue(host.active)
        assertEquals(1, host.promotions)
        assertEquals(1, host.bluetoothStarts)
        assertTrue(host.failures.isEmpty())
    }

    @Test fun bluetoothOffBetweenPreflightAndDeliveryRejectsBoundStartWithoutFgsDeadline() {
        val host = BoundHost()
        host.requestFromVisibleActivity()
        host.bluetooth = false
        host.deliverNext()

        assertEquals("Enable Bluetooth, then Start Bridge", host.failures.single().message)
        assertEquals(1, host.stopRequests)
        assertTrue(host.bound)
        assertTrue(host.alive)
        assertFalse(host.active)
        assertFalse(host.foreground)
        assertFalse(host.foregroundDeadlinePending)
        assertEquals(0, host.foregroundRequests)
        assertEquals(0, host.promotions)
        assertEquals(0, host.bluetoothStarts)
    }

    @Test fun oldForegroundContractWouldLeaveDeadlineOnTheSameRejectedBoundStart() {
        val host = BoundHost().apply { bluetooth = false }
        host.requestForegroundServiceForControl()
        host.deliverNext()
        assertEquals(1, host.stopRequests)
        assertTrue(host.alive)
        assertTrue(host.foregroundDeadlinePending)
        assertEquals(0, host.promotions)
        assertEquals(0, host.bluetoothStarts)
    }

    @Test fun permissionLossBetweenPreflightAndDeliveryRejectsBeforePromotion() {
        val host = BoundHost()
        host.requestFromVisibleActivity()
        host.permissions = false
        host.deliverNext()
        assertEquals("Grant all Nearby devices permissions", host.failures.single().message)
        assertEquals(1, host.stopRequests)
        assertFalse(host.foregroundDeadlinePending)
        assertEquals(0, host.promotions)
        assertEquals(0, host.bluetoothStarts)
    }

    @Test fun queuedRepeatedStartIsIdempotentAfterFirstDeliveryActivatesBridge() {
        val host = BoundHost()
        repeat(2) { host.requestFromVisibleActivity() }
        assertEquals(2, host.pending.size)
        repeat(2) { host.deliverNext() }
        assertEquals(2, host.ordinaryRequests)
        assertEquals(1, host.promotions)
        assertEquals(1, host.bluetoothStarts)
        assertTrue(host.active)
        assertTrue(host.failures.isEmpty())
    }

    @Test fun activeStartDoesNotRecheckOrRestartAnything() {
        BridgeStartup.startService(
            active = true,
            hasPermissions = { fail("Already active start rechecked permissions"); false },
            bluetoothEnabled = { fail("Already active start rechecked Bluetooth"); false },
            promoteForeground = { fail("Already active start promoted again") },
            startBluetooth = { fail("Already active start restarted Bluetooth") },
            failed = { fail("Already active start failed") },
        )
    }

    @Test fun foregroundPromotionFailureRunsCleanupAndNeverStartsBluetooth() {
        val failure = IllegalStateException("Foreground promotion denied")
        val host = BoundHost().apply { promotionFailure = failure }
        host.requestFromVisibleActivity()
        host.deliverNext()
        assertSame(failure, host.failures.single())
        assertEquals(listOf("ordinary request", "promote", "cleanup"), host.events)
        assertEquals(1, host.stopRequests)
        assertEquals(0, host.bluetoothStarts)
        assertFalse(host.foreground)
        assertFalse(host.active)
        assertFalse(host.foregroundDeadlinePending)
        assertTrue(host.alive)
    }

    @Test fun bluetoothStartupFailureCleansUpAfterSuccessfulPromotion() {
        val failure = IllegalStateException("Bluetooth setup rejected")
        val host = BoundHost().apply { bluetoothFailure = failure }
        host.requestFromVisibleActivity()
        host.deliverNext()
        assertSame(failure, host.failures.single())
        assertEquals(listOf("ordinary request", "promote", "Bluetooth", "cleanup"), host.events)
        assertEquals(1, host.promotions)
        assertEquals(1, host.stopRequests)
        assertFalse(host.foreground)
        assertFalse(host.active)
    }

    @Test fun permissionCheckFailureIsReportedWithoutPromptOrStart() {
        val failure = SecurityException("Permission query denied")
        val errors = mutableListOf<Exception>()
        BridgeStartup.requestFromActivity(
            hasPermissions = { throw failure },
            bluetoothEnabled = { fail("Bluetooth queried after permission failure"); false },
            requestPermissions = { fail("Permission prompt requested after query failure") },
            requestBluetooth = { fail("Bluetooth prompt requested after query failure") },
            startService = { fail("Service requested after permission failure") },
            failed = errors::add,
        )
        assertSame(failure, errors.single())
    }

    @Test fun serviceRequestRejectionIsReportedOnceWithoutRetry() {
        val failure = IllegalStateException("Activity no longer eligible to start")
        val errors = mutableListOf<Exception>()
        var attempts = 0
        BridgeStartup.requestFromActivity(
            hasPermissions = { true },
            bluetoothEnabled = { true },
            requestPermissions = { fail("Unexpected permission prompt") },
            requestBluetooth = { fail("Unexpected Bluetooth prompt") },
            startService = { attempts++; throw failure },
            failed = errors::add,
        )
        assertEquals(1, attempts)
        assertSame(failure, errors.single())
    }

    @Test fun unavailablePromptIsReportedWithoutStartingService() {
        for (missingPermissions in listOf(true, false)) {
            val failure = IllegalStateException("System prompt unavailable")
            val errors = mutableListOf<Exception>()
            BridgeStartup.requestFromActivity(
                hasPermissions = { !missingPermissions },
                bluetoothEnabled = { false },
                requestPermissions = { throw failure },
                requestBluetooth = { throw failure },
                startService = { fail("Prompt failure started service") },
                failed = errors::add,
            )
            assertSame(failure, errors.single())
        }
    }

    @Test fun deliveryPermissionQueryExceptionTriggersCleanupBeforeBluetoothChecks() {
        val failure = SecurityException("Permission changed during delivery")
        val errors = mutableListOf<Exception>()
        BridgeStartup.startService(
            active = false,
            hasPermissions = { throw failure },
            bluetoothEnabled = { fail("Bluetooth checked after permission exception"); false },
            promoteForeground = { fail("Promoted after permission exception") },
            startBluetooth = { fail("Bluetooth started after permission exception") },
            failed = errors::add,
        )
        assertSame(failure, errors.single())
    }
}

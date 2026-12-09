package app.gripbridge.remote

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.interop.DeviceRole
import app.gripbridge.interop.WakeOnLanDevice
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Test

/** Run on the disposable emulator with a host UDP listener on the supplied port. */
class WakeRoutineProbe {
    @Test fun savedWakeStepSendsOnlyForAConfiguredRoutineAndReportsSent() {
        check(Build.HARDWARE.startsWith("ranchu"))
        val runner = NativeChecks.instance
        val target = checkNotNull(WakeOnLanTarget.parse("02:00:00:00:00:01", "10.0.2.2", checkNotNull(runner.wakeRoutinePort)))
        val app = runner.targetContext
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val service = Intent(app, BridgeService::class.java)
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        check(app.bindService(service, connection, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            val routine = RoutineRef(UUID.randomUUID().toString())
            val settings = TakeMacroSettings(name = "Wake fixture", cameraEnabled = false, wakeEnabled = true)
            runner.runOnMainSync {
                check(bridge.createNamedRemoteProfile("Wake fixture ${routine.id.take(8)}") == null)
                check(bridge.saveTakeMacroSettings(routine, settings))
                activity.startService(Intent(service).setAction("START").putExtra("sonyName", false))
            }
            await("bridge startup") { bridge.active && bridge.remoteActionsArmed }
            runner.runOnMainSync {
                bridge.runTakeMacroFromUi(routine)
                check(bridge.takeMacroFeedback.contains("Configure the wake target in the routine."))

                val unassigned = settings.copy(wakeTarget = target, waitForObs = true, obsNeedsAssignment = true)
                check(bridge.saveTakeMacroSettings(routine, unassigned))
                bridge.runTakeMacroFromUi(routine)
                check(bridge.takeMacroFeedback.contains("Reassign the OBS connection in this routine."))

                check(bridge.saveTakeMacroSettings(routine, settings.copy(wakeTarget = target)))
                val devices = bridge.registeredDevices()
                val output = checkNotNull(devices[WakeOnLanDevice.ref(target)])
                check(output !in devices.listed(DeviceRole.OUTPUT))
                check(bridge.setGamepadAction(PadButton.PHONE_1, PadAction.RUN_ROUTINE, routine))
            }
            SystemClock.sleep(25)
            runner.runOnMainSync { bridge.pressPhoneButton(PadButton.PHONE_1) }
            await("sent wake receipt") { bridge.takeMacroFeedback.contains("Wake computer · Sent") }
            check(bridge.takeMacroFeedback.contains("Wake packet sent.") && !bridge.takeMacroFeedback.contains("Confirmed"))

            runner.obsRoutinePort?.let { port ->
                runner.runOnMainSync {
                    val address = checkNotNull(ObsAddress.parse("10.0.2.2", port))
                    check(bridge.configureObs(address, "local-obs-fixture"))
                    check(bridge.saveTakeMacroSettings(routine, settings.copy(wakeTarget = target, waitForObs = true)))
                    bridge.runTakeMacroFromUi(routine)
                }
                await("OBS readiness acknowledgment") {
                    bridge.takeMacroFeedback.contains("Wake computer · Acknowledged") &&
                        bridge.takeMacroFeedback.contains("Wake sent. OBS ready.")
                }
            }
        } finally {
            runner.runOnMainSync {
                if (bound.count == 0L) bridge.stopBridge()
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun await(expected: String, condition: () -> Boolean) {
        val runner = NativeChecks.instance
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            runner.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        error("The wake routine did not reach $expected.")
    }
}

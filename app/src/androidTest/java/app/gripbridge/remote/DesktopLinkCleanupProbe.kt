package app.gripbridge.remote

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.PadMediaTarget
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.TakeMacroSettings
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Test

/** Tests when the bridge releases a synthetic HID attempt, without opening a Bluetooth profile proxy. */
class DesktopLinkCleanupProbe {
    @Test fun lastAssignmentReleasesItsLinkWhileAnExplicitRoutineConnectionCanRemain() {
        check(Build.HARDWARE.startsWith("ranchu"))
        val runner = NativeChecks.instance
        val app = runner.targetContext
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val binding = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        check(app.bindService(Intent(app, BridgeService::class.java), binding, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            runner.runOnMainSync {
                check(bridge.createNamedRemoteProfile("Computer link fixture") == null)
                val routine = RoutineRef(UUID.randomUUID().toString())
                check(bridge.saveTakeMacroSettings(routine, TakeMacroSettings(
                    name = "Computer media routine", cameraEnabled = false, desktopAction = MediaMappingAction.PLAY_PAUSE,
                )))
                check(bridge.setGamepadAction(PadButton.PHONE_1, PadAction.RUN_ROUTINE, routine))
                check(bridge.setGamepadAction(PadButton.PHONE_2, PadAction.PLAY_PAUSE, mediaTarget = PadMediaTarget.COMPUTER))

                stageConnection(bridge, manual = false)
                check(bridge.setGamepadAction(PadButton.PHONE_2, PadAction.UNASSIGNED))
                check(bridge.desktopConnecting) { "The assigned phone routine still uses the connection." }
                check(bridge.setGamepadAction(PadButton.PHONE_1, PadAction.UNASSIGNED))
                check(!bridge.desktopConnecting) { "An unassigned routine kept the HID connection open." }
                check(bridge.remoteUsesDesktop && routine in bridge.routines)

                stageConnection(bridge, manual = true)
                check(bridge.setGamepadAction(PadButton.PHONE_2, PadAction.PLAY_PAUSE, mediaTarget = PadMediaTarget.COMPUTER))
                check(bridge.setGamepadAction(PadButton.PHONE_2, PadAction.UNASSIGNED))
                check(bridge.desktopConnecting) { "The manual routine connection should remain usable." }
                check(bridge.deleteRoutine(routine))
                check(!bridge.desktopConnecting)
            }
        } finally {
            runner.runOnMainSync {
                if (bound.count == 0L) bridge.disconnectDesktop()
                app.unbindService(binding)
                activity.finish()
            }
        }
    }

    private fun stageConnection(bridge: BridgeService, manual: Boolean) {
        val desktop = (BridgeService::class.java.getDeclaredField("desktop\$delegate")
            .apply { isAccessible = true }.get(bridge) as Lazy<*>).value as DesktopHidOutput
        val attempt = DesktopHidOutput::class.java.getDeclaredField("attempt").apply { isAccessible = true }
        val constructor = attempt.type.declaredConstructors.single { it.parameterCount == 4 }
            .apply { isAccessible = true }
        attempt.set(desktop, constructor.newInstance(desktop, null, null, manual))
        check(bridge.desktopConnecting)
    }
}

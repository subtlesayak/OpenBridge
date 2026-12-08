package app.gripbridge.sony

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import app.gripbridge.BridgeControls
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.core.BridgeStartup
import app.gripbridge.core.CasioCnctAction
import app.gripbridge.core.MacroStepPolicy
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.PhoneControl
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.RoutineStepKind
import app.gripbridge.core.TakeMacroSettings
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.avmedia.gshockapi.io.IO.WatchButton
import org.json.JSONObject
import org.junit.Test

/** Runs the routine dispatcher against a synthetic Sony response without opening a camera network. */
class SonyRoutineProbe {
    @Test fun oneRoutineCanFollowPhoneWatchAndControllerWithoutReusingAStalePress() {
        check(Build.HARDWARE.startsWith("ranchu"))
        val runner = NativeChecks.instance
        val app = runner.targetContext
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val serviceIntent = Intent(app, BridgeService::class.java)
        check(app.bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            val methods = LinkedBlockingQueue<String>()
            val cameraClient = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val payload = Buffer().apply { checkNotNull(request.body).writeTo(this) }.readUtf8()
                methods.add(JSONObject(payload).getString("method"))
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("""{"id":1,"result":[0]}""".toResponseBody("application/json".toMediaType())).build()
            }.build()
            val routine = RoutineRef(UUID.randomUUID().toString())
            val cameraKey = SONY_CAMERA_PREFIX + "DIRECT-fixture"
            val settings = TakeMacroSettings(name = "Sony photo", cameraTarget = cameraKey, cameraPhoto = true)
            val watchGesture = BridgeService::class.java.getDeclaredMethod(
                "acceptCasioGesture", WatchButton::class.java, Long::class.javaPrimitiveType,
            ).apply { isAccessible = true }

            runner.runOnMainSync {
                check(bridge.createNamedRemoteProfile("Sony Wi-Fi routine fixture") == null)
                check(bridge.saveTakeMacroSettings(routine, settings))
                check(bridge.setGamepadAction(PadButton.PHONE_1, PadAction.RUN_ROUTINE, routine))
                activity.startService(BridgeControls.command(activity, BridgeControls.ACTION_START,
                    BridgeStartup.ClaimedOrigin.UI_USER_ACTIVATION))
            }
            waitFor { bridge.active && bridge.remoteActionsArmed }
            runner.runOnMainSync {
                bridge.sonyWifi.setFixtureField("client", cameraClient)
                bridge.sonyWifi.setFixtureField("cameraKey", cameraKey)
                bridge.sonyWifi.setFixtureField("cameraName", "Sony fixture")
                bridge.sonyWifi.setFixtureField("methods", SonyCapture.entries.map(SonyCapture::method).toSet())
                bridge.sonyWifi.setFixtureField("controlsReadyAtNanos", SystemClock.elapsedRealtimeNanos())
                check(bridge.routineCameraChoices[cameraKey] == "Sony fixture")
                check(bridge.startInputIdentification())
                bridge.pressPhoneButton(PadButton.PHONE_1)
                check(bridge.identifiedControl == BridgeService.IdentifiedControl.Controller(PadButton.PHONE_1))
                val preview = bridge.controllerAssignmentSummary(PadButton.PHONE_1, includeRoutineDestinations = true)
                check(preview?.contains("Sony photo\nTake photo → Sony fixture") == true) { preview.orEmpty() }
                bridge.stopInputIdentification()
            }
            check(methods.poll(300, TimeUnit.MILLISECONDS) == null)

            fun expect(method: String) {
                check(methods.poll(4, TimeUnit.SECONDS) == method) { bridge.takeMacroFeedback }
                waitFor { bridge.takeMacroFeedback.contains("Sony Wi-Fi camera · Acknowledged") }
                check(methods.poll(250, TimeUnit.MILLISECONDS) == null) { "The camera command was sent twice." }
            }
            runner.runOnMainSync { bridge.pressPhoneButton(PadButton.PHONE_1) }
            expect("actTakePicture")

            runner.runOnMainSync {
                check(bridge.setCasioCnctAction(CasioCnctAction.RUN_ROUTINE, routine.id))
            }
            SystemClock.sleep(50)
            runner.runOnMainSync {
                watchGesture.invoke(bridge, WatchButton.LOWER_LEFT, SystemClock.elapsedRealtimeNanos())
            }
            expect("actTakePicture")

            runner.runOnMainSync {
                check(bridge.setCasioCnctAction(CasioCnctAction.WATCH_READY))
                check(bridge.setGamepadAction(PadButton.SOUTH, PadAction.RUN_ROUTINE, routine))
            }
            SystemClock.sleep(50)
            val stalePress = SystemClock.uptimeMillis()
            SystemClock.sleep(50)
            runner.runOnMainSync {
                bridge.sonyWifi.setFixtureField("controlsReadyAtNanos", SystemClock.elapsedRealtimeNanos())
                bridge.acceptGamepad("Controller fixture", PadButton.SOUTH, false, stalePress)
                check(bridge.gamepadFeedback.contains("Sony camera connection changed")) { bridge.gamepadFeedback }
            }
            check(methods.poll(300, TimeUnit.MILLISECONDS) == null)
            runner.runOnMainSync {
                bridge.acceptGamepad("Controller fixture", PadButton.SOUTH, false, SystemClock.uptimeMillis())
            }
            expect("actTakePicture")

            for ((recording, method) in listOf(true to "startMovieRec", false to "stopMovieRec")) {
                runner.runOnMainSync {
                    check(bridge.saveTakeMacroSettings(routine, settings.copy(cameraPhoto = false, recording = recording)))
                }
                SystemClock.sleep(50)
                runner.runOnMainSync { bridge.pressPhoneButton(PadButton.PHONE_1) }
                expect(method)
            }

            runner.runOnMainSync {
                check(bridge.saveTakeMacroSettings(routine, settings.copy(
                    phoneControl = PhoneControl.FLASHLIGHT_OFF,
                    phoneControlPolicy = MacroStepPolicy(2, continueOnFailure = true),
                    order = listOf(RoutineStepKind.PHONE_CONTROL) + settings.order.filterNot { it == RoutineStepKind.PHONE_CONTROL },
                )))
            }
            SystemClock.sleep(50)
            runner.runOnMainSync {
                bridge.pressPhoneButton(PadButton.PHONE_1)
                // The synchronous first step has finished. The Sony step runs on the next service tick.
                check(bridge.takeMacroFeedback.contains("Turn flashlight off")) { bridge.takeMacroFeedback }
                check(bridge.routineDestinations(routine).lines() ==
                    listOf("Turn flashlight off → This phone", "Take photo → Sony fixture"))
                bridge.sonyWifi.setFixtureField("controlsReadyAtNanos", SystemClock.elapsedRealtimeNanos())
            }
            waitFor { bridge.takeMacroFeedback.contains("Sony Wi-Fi camera · Failed · Sony camera connection changed") }
            check(methods.poll(300, TimeUnit.MILLISECONDS) == null) { "A queued step ran on the reconnected camera." }

            val power = app.getSystemService(PowerManager::class.java)
            runner.runOnMainSync {
                check(bridge.saveTakeMacroSettings(routine, settings))
                check(!bridge.routineSupportsRecordingTrigger(routine))
                bridge.runTakeMacroFromUi(routine, delayMs = 2_000, description = "Sony countdown",
                    keepAwakeForCountdown = true)
                check(bridge.routineArmed) { bridge.remoteFeedback }
            }
            runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_SLEEP").close()
            waitFor { !power.isInteractive }
            expect("actTakePicture")
            check(!power.isInteractive)
            runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
            runner.uiAutomation.executeShellCommand("wm dismiss-keyguard").close()
            waitFor { activity.hasWindowFocus() }

            runner.runOnMainSync {
                check(bridge.canWakeScheduledRoutine)
                bridge.runTakeMacroFromUi(routine, delayMs = 2_000, description = "Sony clock-time test",
                    wakeAtScheduledTime = true)
                check(bridge.routineArmed) { bridge.remoteFeedback }
            }
            runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_SLEEP").close()
            waitFor { !power.isInteractive }
            expect("actTakePicture")
            check(!power.isInteractive)
            runner.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
            runner.uiAutomation.executeShellCommand("wm dismiss-keyguard").close()
            waitFor { activity.hasWindowFocus() }

            runner.runOnMainSync {
                bridge.runTakeMacroFromUi(routine, delayMs = 800, description = "Sony link changed")
                check(bridge.routineArmed)
                bridge.sonyWifi.setFixtureField("controlsReadyAtNanos", SystemClock.elapsedRealtimeNanos())
            }
            waitFor { bridge.takeMacroFeedback.contains("Missed · Sony camera connection changed") }
            check(methods.poll(300, TimeUnit.MILLISECONDS) == null)
        } finally {
            runner.runOnMainSync {
                if (bound.count == 0L) {
                    bridge.stopBridge()
                    bridge.sonyWifi.close()
                }
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun SonyRemoteConnection.setFixtureField(name: String, value: Any) {
        javaClass.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    }

    private fun waitFor(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            var matched = false
            NativeChecks.instance.runOnMainSync { matched = predicate() }
            if (matched) return
            SystemClock.sleep(50)
        }
        error("The emulator did not reach the expected Sony routine state.")
    }
}

package app.gripbridge.remote

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import app.gripbridge.BridgeControls
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.core.BridgeStartup
import app.gripbridge.core.CasioCnctAction
import app.gripbridge.core.RemoteProfile
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.AndroidPhoneDevice
import app.gripbridge.interop.DeviceAssignments
import app.gripbridge.interop.GadgetbridgeRegistration
import app.gripbridge.interop.HandsFreeAction
import app.gripbridge.interop.HandsFreePhone
import app.gripbridge.interop.InputEvent
import app.gripbridge.interop.Trigger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.avmedia.gshockapi.io.IO.WatchButton
import org.junit.Test

/** Run on a disposable emulator with host audio input disabled. Uses voice notes only. */
class HandsFreePhoneProbe {
    private val runner = NativeChecks.instance
    private val app get() = runner.targetContext

    @Test fun legacyCasioUsesTheSharedOutputAndProfileChangeDisarmsIt() = withBridge { activity, bridge ->
        val mappings = app.getSharedPreferences("mappings", Context.MODE_PRIVATE)
        val originalWatch = mappings.getString("casio_watch", null)
        val mode = bridge.remoteProfile
        val context = bridge.handsFreeArmContext
        val action = HandsFreeAction.VOICE_NOTE
        val existing = notes(app)
        try {
            lateinit var trigger: Trigger
            runner.runOnMainSync {
                check(mappings.edit().putString("casio_watch", "02:00:00:00:00:D1").commit())
                check(bridge.setCasioCnctAction(CasioCnctAction.VOICE_NOTE))
                trigger = checkNotNull(bridge.casioHandsFreeTrigger(find = false))
                val setup = checkNotNull(bridge.handsFreeSetup(trigger))
                check(setup.binding.action == action && setup.savedValue == "")
                val target = checkNotNull(bridge.registeredDevices()[HandsFreePhone.ref])
                val phone = checkNotNull(bridge.registeredDevices()[AndroidPhoneDevice.ref])
                val (_, phoneTrigger) = DeviceAssignments.triggers(phone).first()
                check(action.capability.id !in bridge.availableDeviceActions(phoneTrigger)[target].orEmpty().map { it.id })
                check(HandsFreePhoneService.arm(activity, setup.binding, setup.controlLabel, "") == null)
            }
            waitFor { HandsFreePhoneService.status.startsWith("Armed") }

            val watch = BridgeService::class.java.getDeclaredMethod("acceptCasioGesture",
                WatchButton::class.java, Long::class.javaPrimitiveType).apply { isAccessible = true }
            fun press() = watch.invoke(bridge, WatchButton.LOWER_LEFT, SystemClock.elapsedRealtimeNanos())
            runner.runOnMainSync {
                press()
                val entry = checkNotNull(bridge.latestAssignment)
                check(entry.input.trigger == trigger && receipt(bridge) == ActionStatus.CONFIRMED)
            }
            SystemClock.sleep(1_200)
            runner.runOnMainSync {
                val next = if (mode == RemoteProfile.CAMERA) RemoteProfile.ANDROID_MEDIA else RemoteProfile.CAMERA
                bridge.selectRemoteProfile(next)
                check(bridge.remoteProfile == next && bridge.handsFreeArmContext !== context)
                check(!HandsFreePhoneService.armed)
                press()
                check(receipt(bridge) == ActionStatus.FAILED)
            }
            check(notes(app).filterKeys { it !in existing }.size == 1)
        } finally {
            runner.runOnMainSync {
                HandsFreePhoneService.disarm(app)
                bridge.selectRemoteProfile(mode)
                mappings.edit().putString("casio_watch", originalWatch).apply()
            }
            removeNotes(existing)
        }
    }

    @Test fun oneArmedCompanionGestureSavesVoiceNotesWithTheScreenOff() = withBridge { activity, bridge ->
        val power = app.getSystemService(PowerManager::class.java)
        val before = notes(app)
        val action = HandsFreeAction.VOICE_NOTE
        lateinit var correct: Trigger
        lateinit var other: Trigger
        try {
            runner.runOnMainSync {
                bridge.setGadgetbridgeEnabled(true)
                check(bridge.setShareRoutinesAcrossRemotes(true))
                val directory = bridge.registeredDevices()
                val companion = checkNotNull(directory[GadgetbridgeRegistration.ref])
                val output = checkNotNull(directory[HandsFreePhone.ref])
                correct = GadgetbridgeRegistration.input(companion.id, GadgetbridgeGesture.SINGLE, 0L).trigger
                other = GadgetbridgeRegistration.input(companion.id, GadgetbridgeGesture.DOUBLE, 0L).trigger
                for (trigger in listOf(correct, other)) {
                    check(bridge.setDeviceAssignment(trigger, listOf(Action(output.id, action.capability.id))))
                }
                bridge.acceptDeviceInput(InputEvent(correct, SystemClock.elapsedRealtimeNanos()))
                check(receipt(bridge) == ActionStatus.FAILED)
                val setup = checkNotNull(bridge.handsFreeSetup(correct))
                check(HandsFreePhoneService.arm(activity, setup.binding, setup.controlLabel, "", voiceLimitMillis = 3_500) == null)
            }
            waitFor { HandsFreePhoneService.status.startsWith("Armed") }

            // An armed mapping cannot run while identifying controls. Arm again explicitly afterward.
            runner.runOnMainSync {
                check(bridge.startInputIdentification())
                check(!HandsFreePhoneService.armed)
                val previous = bridge.latestAssignment
                bridge.acceptDeviceInput(InputEvent(correct, SystemClock.elapsedRealtimeNanos()))
                check(bridge.latestAssignment === previous)
                bridge.stopInputIdentification()
                val setup = checkNotNull(bridge.handsFreeSetup(correct))
                check(HandsFreePhoneService.arm(activity, setup.binding, setup.controlLabel, "", voiceLimitMillis = 3_500) == null)
            }
            waitFor { HandsFreePhoneService.status.startsWith("Armed") }
            shell("input keyevent KEYCODE_SLEEP")
            waitFor { !power.isInteractive }

            runner.runOnMainSync {
                bridge.acceptDeviceInput(InputEvent(other, SystemClock.elapsedRealtimeNanos()))
                check(receipt(bridge) == ActionStatus.FAILED)
                check(HandsFreePhoneService.status.startsWith("Armed"))
                val activation = InputEvent(correct, SystemClock.elapsedRealtimeNanos())
                bridge.acceptDeviceInput(activation)
                check(receipt(bridge) == ActionStatus.CONFIRMED)
                val entry = bridge.latestAssignment
                bridge.acceptDeviceInput(activation)
                check(bridge.latestAssignment === entry)
            }

            SystemClock.sleep(1_500)
            check(!power.isInteractive)
            runner.runOnMainSync {
                bridge.acceptDeviceInput(InputEvent(correct, SystemClock.elapsedRealtimeNanos()))
                check(receipt(bridge) == ActionStatus.CONFIRMED)
                check(HandsFreePhoneService.status.startsWith("Voice note saved"))
            }
            val manual = notes(app).filterKeys { it !in before }
            check(manual.size == 1 && manual.values.single() > 0L)

            runner.runOnMainSync {
                bridge.acceptDeviceInput(InputEvent(correct, SystemClock.elapsedRealtimeNanos()))
                check(receipt(bridge) == ActionStatus.CONFIRMED)
            }
            waitFor { HandsFreePhoneService.status.endsWith("time limit reached.") }
            check(!power.isInteractive)
            val regular = notes(app).filterKeys { it !in before }
            check(regular.size == 2 && regular.values.all { it > 0L })
            regular.keys.forEach { verifyAudio(app, it) }

            runner.runOnMainSync {
                bridge.acceptDeviceInput(InputEvent(correct, SystemClock.elapsedRealtimeNanos()))
                check(receipt(bridge) == ActionStatus.CONFIRMED)
                // Delay the app timer until after MediaRecorder reaches its 8.5-second fallback.
                SystemClock.sleep(10_500)
            }
            waitFor { HandsFreePhoneService.status.endsWith("time limit reached.") }
            check(!power.isInteractive)
            val created = notes(app).filterKeys { it !in before }
            val fallbackNote = (created.keys - regular.keys).single()
            val fallbackDuration = verifyAudio(app, fallbackNote)
            check(fallbackDuration in 7_000_000L..9_500_000L) {
                "Expected the recorder's fallback limit, got ${fallbackDuration / 1000} ms."
            }
            runner.runOnMainSync {
                bridge.setGadgetbridgeEnabled(false)
                check(!HandsFreePhoneService.armed)
            }
            check(notes(app).filterKeys { it !in before } == created)
        } finally {
            runner.runOnMainSync { HandsFreePhoneService.disarm(app) }
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            removeNotes(before)
        }
    }

    private fun receipt(bridge: BridgeService): ActionStatus? {
        val output = checkNotNull(bridge.latestAssignment).outputs.single()
        check(output.action.id == HandsFreeAction.VOICE_NOTE.capability.id)
        return output.receipt?.status
    }

    private fun withBridge(test: (MainActivity, BridgeService) -> Unit) {
        require(Build.HARDWARE.startsWith("ranchu"))
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val listener = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        check(app.bindService(Intent(app, BridgeService::class.java), listener, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            waitFor { activity.hasWindowFocus() }
            runner.runOnMainSync {
                activity.startService(BridgeControls.command(activity, BridgeControls.ACTION_START,
                    BridgeStartup.ClaimedOrigin.UI_USER_ACTIVATION))
            }
            waitFor { bridge.active && bridge.remoteActionsArmed }
            test(activity, bridge)
        } finally {
            runner.runOnMainSync {
                HandsFreePhoneService.disarm(app)
                if (bound.count == 0L) bridge.stopBridge()
                app.unbindService(listener)
                activity.finish()
            }
        }
    }

    private fun shell(command: String) {
        runner.uiAutomation.executeShellCommand(command).close()
    }

    private fun removeNotes(before: Map<Long, Long>) {
        val media = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        for (id in notes(app).keys - before.keys) {
            app.contentResolver.delete(android.content.ContentUris.withAppendedId(media, id), null, null)
        }
    }

    private fun verifyAudio(app: Context, id: Long): Long {
        val source = android.content.ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(app, source, null)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            extractor.selectTrack(track)
            check(extractor.sampleSize > 0)
            return extractor.getTrackFormat(track).getLong(MediaFormat.KEY_DURATION)
        } finally {
            extractor.release()
        }
    }

    private fun notes(app: Context): Map<Long, Long> = buildMap {
        app.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf("_id", "_size"), "relative_path = ? AND is_pending = 0 AND owner_package_name = ?",
            arrayOf("Music/OpenBridge/", app.packageName), null)?.use { cursor ->
            while (cursor.moveToNext()) put(cursor.getLong(0), cursor.getLong(1))
        }
    }

    private fun waitFor(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (!predicate() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        check(predicate()) { "Did not observe the expected arm or screen state. ${HandsFreePhoneService.status}" }
    }
}

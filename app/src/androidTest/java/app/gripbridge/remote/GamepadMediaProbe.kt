package app.gripbridge.remote

import android.app.UiAutomation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.input.InputManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.PhoneControl
import app.gripbridge.core.label
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.AndroidHidRegistrations
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.Transport
import app.gripbridge.interop.Trigger
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Test

/** Run only on a fresh, disposable Android 12 emulator with Bluetooth disabled. */
class GamepadMediaProbe {
    private val runner = NativeChecks.instance
    private val keyboard = FixtureInput(1, "Fixture USB keyboard", PadButton.KEY_F1, 59, listOf(29, 30, 59, 60, 79, 103))
    private val controller = FixtureInput(2, "Fixture USB controller", PadButton.SOUTH, 304, listOf(304, 305))

    @Test fun enrollAndRunTwoUsbInputsWithoutTheBluetoothBridge() {
        require(Build.HARDWARE == "ranchu" && Build.VERSION.SDK_INT == 31)
        val app = runner.targetContext
        check(AndroidMediaOutput(app).hasAccess) { "Grant the test app media session access." }
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val intent = Intent(app, BridgeService::class.java)
        val sessions = MediaSession(app, "OpenBridge USB input fixture")
        val playback = LinkedBlockingQueue<String>()
        val inputs = app.getSystemService(InputManager::class.java)
        val power = app.getSystemService(PowerManager::class.java)
        fun state(value: Int) {
            sessions.setPlaybackState(PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT)
                .setState(value, 0L, if (value == PlaybackState.STATE_PLAYING) 1f else 0f).build())
        }
        check(app.bindService(intent, connection, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            state(PlaybackState.STATE_PAUSED)
            sessions.setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    state(PlaybackState.STATE_PLAYING)
                    playback.add("play")
                }
                override fun onPause() {
                    state(PlaybackState.STATE_PAUSED)
                    playback.add("pause")
                }
                override fun onSkipToNext() {
                    playback.add("next")
                }
            }, Handler(Looper.getMainLooper()))
            sessions.isActive = true
            await("the fixture media session and focused app") { onMain {
                activity.hasWindowFocus() && app.packageName in bridge.mediaTargets()
            } }
            runner.runOnMainSync {
                check(!bridge.active && !bridge.bluetoothEnabled && !bridge.hasPermissions())
                check(bridge.hasDndAccess)
                bridge.selectMediaTarget(app.packageName)
            }
            val preferences = app.getSharedPreferences("interface", Context.MODE_PRIVATE)
            check(!preferences.getBoolean("controller_dry_run", true)) {
                "The fresh install should start with controller actions enabled."
            }
            val (descriptor, f1Trigger, letterTrigger) = Uinput(runner.uiAutomation).use { usb ->
                usb.register(keyboard)
                usb.register(controller)
                await("Android to enumerate both USB inputs") {
                    listOf(keyboard, controller).all { fixture ->
                        AndroidGamepadInput.connectedControls(inputs).any { it.name == fixture.name }
                    }
                }

                fun enrollAndAssign(input: FixtureInput, output: String, actionLabel: String): Trigger {
                    click("Add devices")
                    click("Input device")
                    click("${input.name} · ${Transport.ANDROID_HID.label}")
                    val connected = AndroidGamepadInput.connectedControls(inputs).single { it.name == input.name }
                    val ref = AndroidHidRegistrations.ref(connected.descriptor)
                    val device = requireNotNull(onMain { bridge.registeredDevices()[ref] })
                    check(device.capabilities.controls.any { it.id.value == input.button.name })
                    val trigger = Trigger(device.id, ControlId(input.button.name), Gesture.ACTIVATE)
                    click("Test controls")
                    await("the scoped tester to regain focus") { onMain {
                        activity.hasWindowFocus() && bridge.inputIdentificationTarget == device.id
                    } }
                    usb.press(input)
                    await("the detected ${input.button.label}") { onMain {
                        bridge.identifiedTrigger == trigger && bridge.recentAssignments().isEmpty()
                    } }
                    click("Assign ${input.button.label}")
                    click("Add output")
                    click(output)
                    click("$actionLabel on $output")
                    click("Save")
                    await("the saved assignment while the tester stays active") { onMain {
                        bridge.inputIdentificationActive && bridge.deviceAssignment(trigger).size == 1 &&
                            activity.hasWindowFocus()
                    } }
                    usb.press(input)
                    check(playback.poll(250, TimeUnit.MILLISECONDS) == null)
                    check(onMain { bridge.recentAssignments().isEmpty() })
                    click("Done testing")
                    click("Back to devices")
                    await("the device list to regain focus") { onMain {
                        activity.hasWindowFocus() && !bridge.inputIdentificationActive
                    } }
                    return trigger
                }

                val keyboardTrigger = enrollAndAssign(keyboard, "Phone controls", PhoneControl.DND_OFF.label)
                val padTrigger = enrollAndAssign(controller, "Phone media", MediaMappingAction.PLAY_PAUSE.label())
                check(keyboardTrigger.device != padTrigger.device)

                usb.press(keyboard)
                await("the keyboard to confirm its phone action") { onMain {
                    val entry = bridge.latestAssignment
                    bridge.recentAssignments().size == 1 && entry?.input?.trigger == keyboardTrigger &&
                        entry.outputs.single().receipt?.status == ActionStatus.CONFIRMED
                } }
                check(playback.isEmpty())
                usb.press(controller, heldMs = 1_300)
                check(playback.poll(3, TimeUnit.SECONDS) == "play")
                check(playback.poll(400, TimeUnit.MILLISECONDS) == null) { "Holding the controller button repeated playback." }
                await("the controller playback receipt") { onMain {
                    val entry = bridge.latestAssignment
                    bridge.recentAssignments().size == 2 && entry?.input?.trigger == padTrigger &&
                        entry.outputs.single().receipt?.status == ActionStatus.SENT
                } }
                usb.press(controller)
                check(playback.poll(3, TimeUnit.SECONDS) == "pause")
                await("exactly three foreground assignments") { onMain { bridge.recentAssignments().size == 3 } }

                click("${controller.name}\nConnected")
                click("Controls and assignments")
                click("Pause controller and keyboard actions")
                click("Done")
                await("the manual pause switch to close") { onMain { activity.hasWindowFocus() } }
                check(preferences.getBoolean("controller_dry_run", false))
                usb.press(keyboard)
                usb.press(controller)
                check(playback.poll(450, TimeUnit.MILLISECONDS) == null)
                check(onMain { bridge.recentAssignments().size == 3 })
                // While mapped actions are paused, Android can use Cross to open the focused button.
                if (!visible("Pause controller and keyboard actions")) click("Controls and assignments")
                click("Pause controller and keyboard actions")
                click("Done")
                await("the saved device detail to regain focus") { onMain { activity.hasWindowFocus() } }
                check(!preferences.getBoolean("controller_dry_run", true))

                runner.runOnMainSync { check(activity.moveTaskToBack(true)) }
                await("OpenBridge to leave the foreground") { onMain {
                    !activity.hasWindowFocus() && !bridge.shortcutActivityVisible
                } }
                usb.press(keyboard)
                usb.press(controller)
                check(playback.poll(450, TimeUnit.MILLISECONDS) == null)
                check(onMain { bridge.recentAssignments().size == 3 })
                shell("input keyevent KEYCODE_SLEEP")
                await("the emulator display to turn off") { !power.isInteractive }
                usb.press(keyboard)
                usb.press(controller)
                check(playback.poll(450, TimeUnit.MILLISECONDS) == null)
                check(onMain { bridge.recentAssignments().size == 3 })
                shell("input keyevent KEYCODE_WAKEUP")
                shell("wm dismiss-keyguard")
                shell("am start -f 0x10020000 -n ${app.packageName}/app.gripbridge.MainActivity")
                await("OpenBridge to regain focus") { onMain {
                    activity.hasWindowFocus() && bridge.shortcutActivityVisible
                } }
                check(playback.poll(250, TimeUnit.MILLISECONDS) == null) { "An earlier press replayed after returning." }
                usb.press(controller)
                check(playback.poll(3, TimeUnit.SECONDS) == "play")
                await("one fresh assignment after returning") { onMain {
                    !bridge.active && !bridge.bluetoothEnabled && !bridge.hasPermissions() &&
                        bridge.recentAssignments().size == 4 && bridge.latestAssignment?.input?.trigger == padTrigger
                } }
                val descriptor = AndroidGamepadInput.connectedControls(inputs).single { it.name == keyboard.name }.descriptor
                val letterTrigger = verifyStandardKeyboardKeys(activity, bridge, usb, keyboardTrigger)
                verifyPressTypes(activity, bridge, usb, playback, padTrigger, keyboardTrigger)
                Triple(descriptor, keyboardTrigger, letterTrigger)
            }

            await("both USB inputs to disconnect") {
                AndroidGamepadInput.connectedControls(inputs).none { it.descriptor == descriptor || it.name == controller.name }
            }
            onMain {
                val savedController = bridge.registeredDevices().devices.single { it.label == controller.name }
                val cross = savedController.capabilities.controls.single { it.id.value == PadButton.SOUTH.name }
                check(cross.gestures == Gesture.entries.toSet()) { "The saved controller lost its press types on disconnect." }
                check(bridge.deviceAssignment(Trigger(savedController.id, cross.id, Gesture.DOUBLE_PRESS)).size == 1)
            }
            val keyboardPreferences = app.getSharedPreferences("android_hid_inputs_v1", Context.MODE_PRIVATE)
            val savedLetterActions = onMain {
                check(keyboardPreferences.edit().remove("$descriptor.keys").remove("$descriptor.gesture_buttons").commit())
                val device = checkNotNull(bridge.registeredDevices().find(f1Trigger.device))
                check(device.capabilities.controls.single { it.id == f1Trigger.control }.gestures == setOf(Gesture.ACTIVATE))
                check(device.capabilities.controls.none { it.id == letterTrigger.control })
                bridge.deviceAssignment(letterTrigger).also { check(it.size == 1) }
            }
            Uinput(runner.uiAutomation).use { usb ->
                usb.register(keyboard)
                await("the same saved keyboard to gain its reported keys after reconnect") { onMain {
                    val restored = bridge.registeredDevices()[AndroidHidRegistrations.ref(descriptor)]
                    restored != null && restored.id == f1Trigger.device &&
                        restored.capabilities.controls.any { it.id == letterTrigger.control } &&
                        restored.capabilities.controls.single { it.id == f1Trigger.control }.gestures == Gesture.entries.toSet() &&
                        bridge.deviceAssignment(letterTrigger) == savedLetterActions
                } }
                val previous = onMain { bridge.recentAssignments().size }
                usb.press(keyboard, code = 30)
                await("the reconnected keyboard's saved letter assignment") { onMain {
                    val entry = bridge.latestAssignment
                    bridge.recentAssignments().size == previous + 1 && entry?.input?.trigger == letterTrigger &&
                        entry.outputs.single().receipt?.status == ActionStatus.SENT
                } }
            }
        } finally {
            sessions.release()
            runner.runOnMainSync {
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun verifyPressTypes(
        activity: MainActivity, bridge: BridgeService, usb: Uinput, playback: LinkedBlockingQueue<String>,
        pad: Trigger, keyboardKey: Trigger,
    ) {
        val double = pad.copy(gesture = Gesture.DOUBLE_PRESS)
        val triple = pad.copy(gesture = Gesture.TRIPLE_PRESS)
        val hold = keyboardKey.copy(gesture = Gesture.LONG_PRESS)
        val original = onMain { bridge.activeRemoteProfile }
        onMain {
            val controls = checkNotNull(bridge.registeredDevices().find(pad.device)).capabilities.controls
            check(controls.single { it.id == pad.control }.gestures == Gesture.entries.toSet())
        }

        click("${controller.name}\nConnected")
        click("Controls and assignments")
        click("Cross\nPlay or pause · Phone media")
        click("Double press\nUnassigned")
        check(!visible("Edit profile default"))
        click("Add output")
        click("Phone media")
        click("Next track on Phone media")
        click("Save")
        await("the same control row to show its new double press") {
            visible("Cross\nSingle press · Play or pause · Phone media\nDouble press · Next track · Phone media")
        }
        click("Done")
        await("the device details to regain focus") { onMain { activity.hasWindowFocus() } }

        fun tap(count: Int) {
            await("the next input tick after the routing change") { onMain {
                activity.hasWindowFocus() && SystemClock.uptimeMillis() > bridge.gamepadCutoverAt + 1
            } }
            repeat(count) { index ->
                if (index > 0) SystemClock.sleep(55)
                usb.press(controller)
            }
        }
        fun expect(trigger: Trigger, command: String, before: Int) {
            val received = playback.poll(3, TimeUnit.SECONDS)
            check(received == command) {
                val feedback = onMain { bridge.gamepadFeedback }
                "Expected $command from ${trigger.gesture} after $before assignments, received $received. $feedback"
            }
            check(playback.poll(425, TimeUnit.MILLISECONDS) == null) { "The press sent another playback command." }
            val latest = onMain { bridge.latestAssignment?.input?.trigger to bridge.recentAssignments().size }
            check(latest == (trigger to (before + 1))) { "Expected exactly one assignment for ${trigger.gesture}." }
        }

        var before = onMain { bridge.recentAssignments().size }
        tap(2)
        expect(double, "next", before++)
        tap(1)
        expect(pad, "pause", before++)

        onMain {
            val media = bridge.registeredDevices().devices.single { it.label == "Phone media" }
            fun action(label: String) = Action(media.id, media.capabilities.actions.single { it.label == label }.id)
            check(bridge.setDeviceAssignment(triple, listOf(action(MediaMappingAction.PLAY.label()))))
            check(bridge.setDeviceAssignment(hold, listOf(action(MediaMappingAction.PAUSE.label()))))
        }
        tap(2)
        expect(double, "next", before++)
        tap(3)
        expect(triple, "play", before++)
        usb.press(keyboard, heldMs = 1_250)
        expect(hold, "pause", before++)

        tap(1)
        onMain { check(bridge.createNamedRemoteProfile("Gesture cutover fixture", copyCurrent = true) == null) }
        check(playback.poll(550, TimeUnit.MILLISECONDS) == null)
        check(onMain { bridge.recentAssignments().size == before })
        onMain { bridge.selectNamedRemoteProfile(original) }

        click("Controls and assignments")
        click("Test controls")
        await("the controller tester to regain focus") { onMain {
            activity.hasWindowFocus() && bridge.inputIdentificationTarget == pad.device
        } }
        tap(2)
        await("a double press identified with mapped actions paused") { onMain { bridge.identifiedTrigger == double } }
        await("the double-press assignment shortcut") { visible("Assign Cross · Double press") }
        check(playback.poll(425, TimeUnit.MILLISECONDS) == null)
        check(onMain { bridge.recentAssignments().size == before })
        click("Done testing")
        click("Done")
        await("the assignment list to close") { onMain { activity.hasWindowFocus() } }
    }

    private fun verifyStandardKeyboardKeys(
        activity: MainActivity, bridge: BridgeService, usb: Uinput, keyboardTrigger: Trigger,
    ): Trigger {
        val a = checkNotNull(AndroidKeyboardControls[KeyEvent.KEYCODE_A])
        val numpad = checkNotNull(AndroidKeyboardControls[KeyEvent.KEYCODE_NUMPAD_1])
        val arrow = checkNotNull(AndroidKeyboardControls[KeyEvent.KEYCODE_DPAD_UP])
        val letterTrigger = Trigger(keyboardTrigger.device, a.id, Gesture.ACTIVATE)
        val numpadTrigger = Trigger(keyboardTrigger.device, numpad.id, Gesture.ACTIVATE)
        val before = onMain {
            val device = checkNotNull(bridge.registeredDevices().find(keyboardTrigger.device))
            check(device.capabilities.controls.containsAll(listOf(a, numpad, arrow)))
            bridge.recentAssignments().toList()
        }

        if (visible("Back to devices")) click("Back to devices")
        click("${keyboard.name}\nConnected")
        click("Controls and assignments")
        await("the keyboard controls dialog") { visible("Done") }
        if (!visible("Number pad")) scrollControls(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        click("Number pad")
        if (!visible("Numpad 1\nUnassigned")) scrollControls(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        await("the reported number-pad control") { visible("Numpad 1\nUnassigned") }
        click("Numpad 1\nUnassigned")
        click("Cancel")
        await("the same expanded number-pad group after canceling the edit") { visible("Numpad 1\nUnassigned") }
        if (!visible("Test controls")) scrollControls(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        click("Test controls")
        await("the keyboard tester to have focus") { onMain {
            activity.hasWindowFocus() && bridge.inputIdentificationTarget == keyboardTrigger.device
        } }
        usb.press(keyboard, code = 79)
        await("the detected number-pad press") { onMain { bridge.identifiedTrigger == numpadTrigger } }
        usb.press(keyboard, code = 30)
        await("the detected letter key with assignments paused") { onMain {
            bridge.identifiedTrigger == letterTrigger && bridge.recentAssignments() == before
        } }
        click("Assign A")
        check(!visible("Edit profile default"))
        click("Add output")
        click("Phone controls")
        click("${PhoneControl.DND_ON.label} on Phone controls")
        click("Save")
        await("the saved letter assignment") { onMain {
            bridge.deviceAssignment(letterTrigger).size == 1 && activity.hasWindowFocus()
        } }
        usb.press(keyboard, code = 30)
        check(onMain { bridge.recentAssignments() == before })
        click("Done testing")
        await("the returned keyboard controls dialog") { visible("Done") }
        if (!visible("Numpad 1\nUnassigned")) scrollControls(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        await("the number-pad group to stay expanded after testing") { visible("Numpad 1\nUnassigned") }
        click("Done")
        click("Back to devices")
        await("the device list to regain focus") { onMain {
            activity.hasWindowFocus() && !bridge.inputIdentificationActive
        } }

        val content = activity.findViewById<FrameLayout>(android.R.id.content)
        val editor = onMain {
            EditText(activity).apply {
                inputType = InputType.TYPE_CLASS_TEXT
                hint = "Fixture text field"
                showSoftInputOnFocus = false
                content.addView(this, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                check(requestFocus())
            }
        }
        try {
            await("the visible text editor to gain focus") { onMain {
                editor.isShown && editor.width > 0 && editor.height > 0 &&
                    activity.currentFocus === editor && editor.onCheckIsTextEditor()
            } }
            usb.press(keyboard, code = 30)
            await("the mapped letter to type normally in a text field") { onMain {
                editor.text.toString().equals("a", ignoreCase = true) && bridge.recentAssignments() == before
            } }
        } finally {
            onMain { content.removeView(editor) }
        }
        usb.pressWithModifier(keyboard, modifier = 29, code = 30)
        SystemClock.sleep(150)
        check(onMain { bridge.recentAssignments() == before })
        usb.press(keyboard, code = 30, heldMs = 1_100)
        await("one Do Not Disturb request from the held letter outside a text field") { onMain {
            val entry = bridge.latestAssignment
            bridge.recentAssignments().size == before.size + 1 && entry?.input?.trigger == letterTrigger &&
                entry.outputs.single().receipt?.status == ActionStatus.SENT
        } }
        return letterTrigger
    }

    private fun visible(label: String): Boolean =
        runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.any {
            it.isVisibleToUser && it.text?.toString() == label
        } == true

    private fun shell(command: String) = runner.uiAutomation.executeShellCommand(command).close()

    private fun scrollControls(direction: Int) = await("the controls list to scroll") {
        fun scroll(node: AccessibilityNodeInfo): Boolean {
            if (node.isScrollable && node.performAction(direction)) return true
            return (0 until node.childCount).any { index -> node.getChild(index)?.let(::scroll) == true }
        }
        runner.uiAutomation.rootInActiveWindow?.let(::scroll) == true
    }

    private fun click(label: String) {
        val line = Throwable().stackTrace[1].lineNumber
        await("the action '$label' at line $line") {
            runner.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.any { node ->
                node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label) &&
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } == true
        }
    }

    private fun <T> onMain(read: () -> T): T {
        var value: Result<T>? = null
        runner.runOnMainSync { value = runCatching(read) }
        return checkNotNull(value).getOrThrow()
    }

    private fun await(expected: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(35)
        }
        val visible = buildList {
            fun collect(node: AccessibilityNodeInfo) {
                if (node.isVisibleToUser) (node.text ?: node.contentDescription)?.let { add(it) }
                for (index in 0 until node.childCount) node.getChild(index)?.let(::collect)
            }
            runner.uiAutomation.rootInActiveWindow?.let(::collect)
        }
        error("OpenBridge did not report $expected. Visible: ${visible.joinToString().take(270)}")
    }

    private data class FixtureInput(
        val id: Int,
        val name: String,
        val button: PadButton,
        val code: Int,
        val keys: List<Int>,
    )

    private class Uinput(automation: UiAutomation) : Closeable {
        private val descriptors = automation.executeShellCommandRw("uinput -")
        private val input = ParcelFileDescriptor.AutoCloseOutputStream(descriptors[1]).bufferedWriter()

        fun register(device: FixtureInput) {
            // Android 12 accepts numeric UI_SET_EVBIT and UI_SET_KEYBIT values.
            send("""{"id":${device.id},"command":"register","name":"${device.name}",
                "vid":4660,"pid":${0xb100 + device.id},"bus":"usb","configuration":[
                    {"type":1074025828,"data":[1]},
                    {"type":1074025829,"data":${device.keys}}]}""")
        }

        fun press(device: FixtureInput, heldMs: Long = 55, code: Int = device.code) {
            send("""{"id":${device.id},"command":"inject","events":[1,$code,1,0,0,0]}""")
            SystemClock.sleep(heldMs)
            send("""{"id":${device.id},"command":"inject","events":[1,$code,0,0,0,0]}""")
        }

        fun pressWithModifier(device: FixtureInput, modifier: Int, code: Int) {
            send("""{"id":${device.id},"command":"inject","events":[1,$modifier,1,0,0,0]}""")
            try {
                press(device, code = code)
            } finally {
                send("""{"id":${device.id},"command":"inject","events":[1,$modifier,0,0,0,0]}""")
            }
        }

        private fun send(command: String) {
            input.write(command)
            input.newLine()
            input.flush()
        }

        override fun close() {
            try {
                input.close()
            } finally {
                descriptors[0].close()
            }
        }
    }
}

package app.gripbridge.sessions

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.location.Location
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor.AutoCloseInputStream
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.NativeChecks
import app.gripbridge.R
import app.gripbridge.core.CasioCnctAction
import app.gripbridge.core.CasioFindAction
import app.gripbridge.core.CasioShortAction
import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.SonyKey
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.interop.ActionId
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.RideHighlightDevice
import app.gripbridge.interop.RoutineAssignmentRouting
import app.gripbridge.interop.RoutineStartControl
import java.io.StringWriter
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import org.avmedia.gshockapi.io.IO.WatchButton
import org.json.JSONObject
import org.junit.Test

/** Opt-in on an isolated emulator with Bluetooth, precise location, and mock location enabled. */
class RideRoutineTimestampProbe {
    @Test fun delayedRemoteInputKeepsItsTimestampAndRideStartStillSavesAHighlight() {
        val runner = NativeChecks.instance
        val app = runner.targetContext
        check(Build.HARDWARE.startsWith("ranchu"))
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val serviceIntent = Intent(app, BridgeService::class.java)
        val location = app.getSystemService(LocationManager::class.java)
        val power = app.getSystemService(PowerManager::class.java)
        val gps = LocationManager.GPS_PROVIDER
        var testProviderAdded = false
        val bound = CountDownLatch(1)
        lateinit var bridge: BridgeService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bridge = (binder as BridgeService.LocalBinder).service
                bound.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        check(app.bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE))
        try {
            check(bound.await(10, TimeUnit.SECONDS))
            fun checkResult(action: ActionId, status: ActionStatus = ActionStatus.CONFIRMED) {
                runner.runOnMainSync {
                    val output = checkNotNull(bridge.latestAssignment).outputs.single()
                    check(output.action.id == action && output.receipt?.status == status) { output }
                }
            }
            val routine = RoutineRef(UUID.randomUUID().toString())
            val watchRoutine = RoutineRef(UUID.randomUUID().toString())
            val mixedRoutine = RoutineRef(UUID.randomUUID().toString())
            runner.runOnMainSync {
                check(bridge.createNamedRemoteProfile("Ride timing fixture ${routine.id.take(8)}") == null)
                val rideOnly = TakeMacroSettings(name = "Mark ride", cameraEnabled = false, rideHighlight = true)
                check(bridge.saveTakeMacroSettings(routine, rideOnly))
                check(bridge.saveTakeMacroSettings(watchRoutine, rideOnly.copy(name = "Watch highlight")))
                check(bridge.saveTakeMacroSettings(mixedRoutine, rideOnly.copy(name = "Mark and skip",
                    phoneAction = MediaMappingAction.NEXT_TRACK)))
                check(bridge.setGamepadAction(PadButton.SOUTH, PadAction.RUN_ROUTINE, routine))
                check(bridge.setCasioShortAction(CasioShortAction.RIDE_HIGHLIGHT))
                bridge.setCasioFindAction(CasioFindAction.ROUTINE, watchRoutine)
                check(bridge.casioFindRoutine == watchRoutine)
                check(bridge.setCasioCnctAction(CasioCnctAction.RUN_ROUTINE, mixedRoutine.id))
                activity.startService(Intent(serviceIntent).setAction("START").putExtra("sonyName", false))
            }
            waitFor { bridge.active && bridge.remoteActionsArmed }
            verifyRideStartWithGpsDisabled(activity)
            location.addTestProvider(gps, ProviderProperties.Builder()
                .setHasAltitudeSupport(true).setHasSpeedSupport(true).build())
            testProviderAdded = true
            location.setTestProviderEnabled(gps, true)
            runner.runOnMainSync {
                check(startRideButton(activity).performClick())
            }
            waitFor { RideSessionService.state.value?.rideId != null }
            val firstRide = checkNotNull(RideSessionService.state.value?.rideId)
            sendGpsFix(location, latitude = 1.0, speed = 4f, altitude = 7.0)
            waitFor { RideSessionService.state.value?.fixes == 1 }
            val pressUptime = SystemClock.uptimeMillis()
            val pressWallTime = System.currentTimeMillis()
            SystemClock.sleep(2_500)
            runner.runOnMainSync {
                bridge.acceptGamepad("Test controller", PadButton.SOUTH, dryRun = false, eventUptimeMs = pressUptime)
            }
            waitFor { RideSessionService.state.value?.markers == 1 }
            checkResult(RoutineAssignmentRouting.actionId(routine.id))

            val cameraClosed = bridge.dji.javaClass.getDeclaredField("onControlLinkClosed")
                .apply { isAccessible = true }.get(bridge.dji) as Function0<*>
            val desktop = (BridgeService::class.java.getDeclaredField("desktop\$delegate")
                .apply { isAccessible = true }.get(bridge) as Lazy<*>).value
            val desktopChanged = checkNotNull(desktop).javaClass.getDeclaredField("onLinkChanged")
                .apply { isAccessible = true }.get(desktop) as Function0<*>
            val watchGesture = BridgeService::class.java.getDeclaredMethod("acceptCasioGesture",
                WatchButton::class.java, Long::class.javaPrimitiveType).apply { isAccessible = true }
            shell("input keyevent KEYCODE_SLEEP")
            waitFor { !power.isInteractive }
            val gestures = listOf(cameraClosed to WatchButton.LOWER_RIGHT, desktopChanged to WatchButton.FIND_PHONE)
            val watchPressWallTimes = gestures.mapIndexed { index, (linkChange, button) ->
                val watchPress = SystemClock.elapsedRealtimeNanos()
                val wallTime = System.currentTimeMillis()
                SystemClock.sleep(800)
                runner.runOnMainSync {
                    linkChange()
                    val before = bridge.takeMacroFeedback
                    watchGesture.invoke(bridge, WatchButton.LOWER_LEFT, watchPress)
                    check(bridge.takeMacroFeedback == before) { "An old press started a multi-output routine." }
                    watchGesture.invoke(bridge, button, watchPress)
                }
                waitFor { RideSessionService.state.value?.markers == index + 2 }
                checkResult(if (button == WatchButton.LOWER_RIGHT) RideHighlightDevice.addHighlight.id
                    else RoutineAssignmentRouting.actionId(watchRoutine.id))
                wallTime
            }
            waitFor(timeoutMillis = 12_000) {
                RideSessionService.state.value?.let { it.gaps == 1 && it.message.startsWith("GPS gap") } == true
            }
            val gapPressNanos = SystemClock.elapsedRealtimeNanos()
            val gapPressWallTime = System.currentTimeMillis()
            SystemClock.sleep(800)
            runner.runOnMainSync {
                watchGesture.invoke(bridge, WatchButton.LOWER_RIGHT, gapPressNanos)
            }
            waitFor {
                RideSessionService.state.value?.let { it.markers == 4 && it.fixes == 1 && it.gaps == 1 } == true
            }
            sendGpsFix(location, latitude = 1.001, speed = 5f, altitude = 8.0)
            waitFor { RideSessionService.state.value?.let { it.fixes == 2 && it.gaps == 1 } == true }
            check(!power.isInteractive)

            val stale = SystemClock.elapsedRealtimeNanos()
            runner.runOnMainSync {
                check(bridge.setCasioShortAction(CasioShortAction.UNASSIGNED))
                check(bridge.setCasioShortAction(CasioShortAction.RIDE_HIGHLIGHT))
                watchGesture.invoke(bridge, WatchButton.LOWER_RIGHT, stale)
                bridge.setCasioFindAction(CasioFindAction.UNASSIGNED)
                bridge.setCasioFindAction(CasioFindAction.ROUTINE, watchRoutine)
                watchGesture.invoke(bridge, WatchButton.FIND_PHONE, stale)
            }
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            stopRide(activity, firstRide)
            waitFor { RideSessionService.state.value?.let { it.rideId == null && !it.saving } == true }
            val store = RideStore.get(app)
            val track = store.track(store.finished().single { it.id == firstRide })
            check(track.gpsGapCount() == 1)
            check(track.fixes.map { it.segment } == listOf(0, 1))
            check(track.fixes.map { it.latitude } == listOf(1.0, 1.001))
            check(track.fixes.map { it.longitude } == listOf(2.0, 2.0))
            check(track.fixes.map { it.speed } == listOf(4f, 5f))
            check(track.fixes.map { it.elevation } == listOf(7.0, 8.0))
            check(track.markers.size == 4)
            check(track.markers[0] in (pressWallTime - 200)..(pressWallTime + 200)) {
                "Saved marker did not use the original controller input time."
            }
            watchPressWallTimes.forEachIndexed { index, wallTime ->
                check(track.markers[index + 1] in (wallTime - 200)..(wallTime + 200)) {
                    "Saved watch marker did not keep its timestamp across the target link change."
                }
            }
            val gapHighlight = track.markers.last()
            check(gapHighlight in (gapPressWallTime - 200)..(gapPressWallTime + 200)) {
                "The highlight saved during the GPS gap lost its watch input time."
            }
            check(gapHighlight > track.fixes.first().time && gapHighlight < track.fixes.last().time)
            verifyExports(track)

            waitFor { activity.hasWindowFocus() }
            runner.runOnMainSync {
                check(bridge.setGamepadAction(PadButton.PHONE_1, PadAction.RIDE_HIGHLIGHT))
                check(bridge.setSonyRideMarkerKey(SonyKey.MOVIE))
                val startRoutine = bridge.prepareRideStartRoutine(routine)
                activity.startService(RideSessionService.startCommand(activity) { id ->
                    check(startRoutine(id) == null)
                })
            }
            waitFor { RideSessionService.state.value?.markers == 1 }
            checkResult(RoutineAssignmentRouting.actionId(routine.id))
            runner.runOnMainSync {
                check(bridge.latestAssignment?.input?.trigger?.control == RoutineStartControl.RIDE_START.id)
                bridge.pressPhoneButton(PadButton.PHONE_1)
            }
            waitFor { RideSessionService.state.value?.markers == 2 }
            checkResult(RideHighlightDevice.addHighlight.id)

            val sonyPacket = BridgeService::class.java.getDeclaredMethod("acceptRemotePacket", ByteArray::class.java,
                Long::class.javaPrimitiveType).apply { isAccessible = true }
            runner.runOnMainSync {
                sonyPacket.invoke(bridge, byteArrayOf(1, 0x0F), SystemClock.elapsedRealtimeNanos())
                sonyPacket.invoke(bridge, byteArrayOf(1, 0x0E), SystemClock.elapsedRealtimeNanos())
            }
            waitFor { RideSessionService.state.value?.markers == 3 }
            checkResult(RideHighlightDevice.addHighlight.id)
            stopRide(activity, checkNotNull(RideSessionService.state.value?.rideId))
            waitFor { RideSessionService.state.value?.let { it.rideId == null && !it.saving } == true }
            runner.runOnMainSync { bridge.pressPhoneButton(PadButton.PHONE_1) }
            checkResult(RideHighlightDevice.addHighlight.id, ActionStatus.FAILED)
        } finally {
            shell("input keyevent KEYCODE_WAKEUP")
            if (testProviderAdded) location.removeTestProvider(gps)
            RideSessionService.state.value?.rideId?.let { stopRide(activity, it) }
            runner.runOnMainSync {
                if (bound.count == 0L) bridge.stopBridge()
                app.unbindService(connection)
                activity.finish()
            }
        }
    }

    private fun sendGpsFix(manager: LocationManager, latitude: Double, speed: Float, altitude: Double) {
        val gps = LocationManager.GPS_PROVIDER
        manager.setTestProviderLocation(gps, Location(gps).apply {
            this.latitude = latitude
            longitude = 2.0
            this.speed = speed
            this.altitude = altitude
            accuracy = 3f
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
    }

    private fun verifyExports(track: RideTrack) {
        val markerTimes = track.markers.map { Instant.ofEpochMilli(it).toString() }
        fun export(format: RideFormat) = StringWriter().also { RideExport.write(track, format, it) }.toString()

        val gpx = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(export(RideFormat.GPX).byteInputStream())
        val gpxNs = "http://www.topografix.com/GPX/1/1"
        val telemetryNs = "https://opengrip.app/telemetry/1"
        check(gpx.getElementsByTagNameNS(gpxNs, "trkseg").length == 2)
        val points = gpx.getElementsByTagNameNS(gpxNs, "trkpt")
        check((0 until points.length).map { points.item(it).attributes.getNamedItem("lat").nodeValue } ==
            listOf("1.0", "1.001"))
        val elevation = gpx.getElementsByTagNameNS(gpxNs, "ele")
        check((0 until elevation.length).map { elevation.item(it).textContent } == listOf("7.0", "8.0"))
        val speeds = gpx.getElementsByTagNameNS(telemetryNs, "speed_mps")
        check((0 until speeds.length).map { speeds.item(it).textContent } == listOf("4.0", "5.0"))
        val extensions = gpx.getElementsByTagNameNS(telemetryNs, "highlight")
        check((0 until extensions.length).map {
            extensions.item(it).attributes.getNamedItem("time").nodeValue
        } == markerTimes)

        val csv = export(RideFormat.CSV).lineSequence().drop(1)
            .filter(String::isNotBlank).map { it.split(",") }.toList()
        check(csv.filter { it[0] == "sample" }.map { it.drop(2) } == listOf(
            listOf("1.0", "2.0", "7.0", "4.0", "3.0", "0"),
            listOf("1.001", "2.0", "8.0", "5.0", "3.0", "1"),
        ))
        check(csv.filter { it[0] == "marker" }.map { it[1] } == markerTimes)

        val json = JSONObject(export(RideFormat.JSON))
        val samples = json.getJSONArray("samples")
        check(samples.length() == track.fixes.size)
        track.fixes.forEachIndexed { index, fix ->
            val sample = samples.getJSONObject(index)
            check(sample.getInt("segment") == fix.segment)
            check(sample.getDouble("latitude") == fix.latitude && sample.getDouble("longitude") == fix.longitude)
            check(sample.getDouble("elevation_m") == fix.elevation && sample.getDouble("speed_mps") == fix.speed?.toDouble())
        }
        val markers = json.getJSONArray("markers")
        check((0 until markers.length()).map { markers.getJSONObject(it).getString("timestamp") } == markerTimes)
    }

    private fun shell(command: String) {
        val output = NativeChecks.instance.uiAutomation.executeShellCommand(command)
        AutoCloseInputStream(output).use { it.readBytes() }
    }

    private fun verifyRideStartWithGpsDisabled(activity: Activity) {
        val runner = NativeChecks.instance
        val location = activity.getSystemService(LocationManager::class.java)
        check(location.isProviderEnabled(LocationManager.GPS_PROVIDER))
        fun setLocationEnabled(enabled: Boolean) {
            shell("cmd location set-location-enabled $enabled")
            waitFor { location.isProviderEnabled(LocationManager.GPS_PROVIDER) == enabled }
        }

        try {
            setLocationEnabled(false)
            runner.runOnMainSync {
                check(activity.findViewById<View>(R.id.nav_settings).performClick())
                check(activity.findViewById<View>(R.id.open_ride_sessions).performClick())
                check(startRideButton(activity).performClick())
            }
            waitFor {
                RideSessionService.state.value?.let {
                    it.rideId == null && it.message == "Enable GPS and allow precise location before starting a ride."
                } == true && startRideButton(activity).isEnabled
            }
            // Wait past Android 12's observed foreground-service startup timeout.
            SystemClock.sleep(12_000)
        } finally {
            setLocationEnabled(true)
        }
    }

    private fun startRideButton(activity: Activity): TextView {
        val matches = arrayListOf<View>()
        activity.window.decorView.findViewsWithText(matches, "Start ride", View.FIND_VIEWS_WITH_TEXT)
        return matches.filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "Start ride" }
    }

    private fun stopRide(context: Context, id: String) {
        NativeChecks.instance.runOnMainSync {
            context.startService(RideSessionService.command(context, RideSessionService.STOP, id))
        }
    }

    private fun waitFor(timeoutMillis: Long = 8_000, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMillis
        do {
            var ready = false
            NativeChecks.instance.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(30)
        } while (SystemClock.uptimeMillis() < end)
        error("The ride timing probe did not reach the expected state.")
    }
}

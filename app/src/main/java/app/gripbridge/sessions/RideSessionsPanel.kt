package app.gripbridge.sessions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import app.gripbridge.BridgeService
import app.gripbridge.MainActivity
import app.gripbridge.core.RoutineRef
import app.gripbridge.core.SessionAction
import app.gripbridge.core.TargetDelivery
import app.gripbridge.ui.UiKit
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.DateFormat
import java.util.Date

internal class RideSessionsPanel(
    private val activity: MainActivity,
    ui: UiKit,
    parent: LinearLayout,
    restored: Bundle?,
    private val bridge: () -> BridgeService?,
) {
    private val app = activity.applicationContext
    private var selectedId = restored?.getString("ride_selected_id")
    private var pendingExport = restored?.getString("ride_export_id")
    private var rides: List<Ride> = emptyList()
    private var starting = false
    private var loaded = false
    private var wasActive = false
    private var showRoutineResult = restored?.getBoolean("ride_routine_result") ?: false
    private var routineError = restored?.getString("ride_routine_error")

    private val askLocation = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        message(if (precise()) "Location allowed. Start the ride when ready." else "Precise location is required to record a ride.")
    }
    private val askNotification = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        message(if (it) "Notifications allowed. Start the ride when ready." else "You can stop the ride from Ride sessions.")
    }
    private val exports = RideFormat.entries.associateWith { format ->
        activity.registerForActivityResult(ActivityResultContracts.CreateDocument(format.mime)) { uri ->
            val id = pendingExport
            pendingExport = null
            if (uri != null && id != null) {
                RideExport.worker.execute {
                    val saved = runCatching {
                        val store = RideStore.get(app)
                        val ride = store.finished().first { it.id == id }
                        val track = store.track(ride)
                        checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                            RideExport.write(track, format, it)
                        }
                    }.isSuccess
                    activity.runOnUiThread {
                        message(if (saved) "${format.name} exported." else "Couldn’t export this ride.")
                    }
                }
            }
        }
    }

    private val rideStatus = ui.text("", secondary = true).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val liveCounts = ui.text("", secondary = true)
    private val start = ui.action("Start ride", primary = true) { requestStart() }
    private val startWithRoutine = ui.action("Start with routine") { chooseStartRoutine() }
    private val routineResult = ui.text("", secondary = true).apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val stop = ui.action("Stop ride") { send(RideSessionService.STOP) }
    private val marker = ui.action("Add highlight marker") {
        RideSessionService.dispatch(SessionAction.ADD_HIGHLIGHT) {
            if (it.state == TargetDelivery.State.FAILED) message(it.detail)
        }
    }
    private val savedRide = ui.action("Choose a ride") { chooseRide() }
    private val savedSummary = ui.text("", secondary = true)
    private val export = ui.action("Export ride") { chooseExport() }
    private val settings = activity.getSharedPreferences("ride_ui", Context.MODE_PRIVATE)

    init {
        ui.heading(parent, "Ride sessions", "Record rides and export telemetry for Cameraderie.")
        val current = ui.card(parent, "Ride logging")
        ui.row(current, start, startWithRoutine)
        ui.row(current, marker, stop)
        ui.add(current, rideStatus, 8)
        ui.add(current, liveCounts, 4)
        ui.add(current, routineResult, 4)
        val history = ui.card(parent, "Saved rides")
        ui.add(history, savedRide)
        ui.add(history, savedSummary, 8)
        ui.add(history, export, 8)
        render(RideSessionService.Status())
        RideSessionService.state.observe(activity, ::render)
        reload()
    }

    fun save(out: Bundle) {
        out.putString("ride_selected_id", selectedId)
        out.putString("ride_export_id", pendingExport)
        out.putBoolean("ride_routine_result", showRoutineResult)
        out.putString("ride_routine_error", routineError)
    }

    private fun precise() = activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun chooseStartRoutine() {
        val service = bridge()
        if (service?.active != true) {
            message("Turn on the bridge to start a ride with a routine.")
            return
        }
        val profileId = service.activeRemoteProfile.id
        val choices = service.routines
        MaterialAlertDialogBuilder(activity).setTitle("Start ride with routine")
            .setItems(choices.map(service::routineName).toTypedArray()) { _, index ->
                if (bridge() !== service || !service.active || service.activeRemoteProfile.id != profileId) {
                    message("The remote changed. Choose a routine again.")
                } else {
                    requestStart(choices[index], service)
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun requestStart(routine: RoutineRef? = null, service: BridgeService? = null) {
        if (starting || RideSessionService.state.value?.let { it.rideId != null || it.saving } == true) return
        if (!precise()) {
            MaterialAlertDialogBuilder(activity).setTitle("Record ride location?")
                .setMessage("OpenBridge saves route, speed, elevation, and timestamps on this phone until you stop the ride, including with the screen off.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Continue") { _, _ ->
                    askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }.show()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && !settings.getBoolean("asked_notifications", false) &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            settings.edit().putBoolean("asked_notifications", true).apply()
            askNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        starting = true
        start.isEnabled = false
        startWithRoutine.isEnabled = false
        showRoutineResult = false
        routineError = null
        routineResult.visibility = View.GONE
        try {
            val request = if (routine != null && service != null) {
                val trigger = service.prepareRideStartRoutine(routine)
                RideSessionService.startCommand(activity) { id ->
                    routineError = trigger(id)
                    showRoutineResult = true
                    renderRoutine(service)
                }
            } else RideSessionService.command(activity, RideSessionService.START)
            // The visible Ride sessions screen starts the service. It promotes itself only
            // after checking location and creating the ride.
            activity.startService(request)
        } catch (_: RuntimeException) {
            starting = false
            start.isEnabled = true
            startWithRoutine.isEnabled = true
            message("Couldn’t start logging. Keep OpenBridge visible and try again.")
        }
    }

    private fun send(action: String) {
        val id = RideSessionService.state.value?.rideId ?: return
        activity.startService(RideSessionService.command(activity, action, id))
    }

    private fun render(status: RideSessionService.Status) {
        val active = status.rideId != null
        if (active || status.message.isNotEmpty()) starting = false
        (start.parent as View).visibility = if (active) View.GONE else View.VISIBLE
        start.isEnabled = !starting && !status.saving
        startWithRoutine.isEnabled = start.isEnabled
        (marker.parent as View).visibility = if (active) View.VISIBLE else View.GONE
        if (rideStatus.text.toString() != status.message) rideStatus.text = status.message
        rideStatus.visibility = if (status.message.isEmpty()) View.GONE else View.VISIBLE
        liveCounts.visibility = if (active) View.VISIBLE else View.GONE
        liveCounts.text = "${status.fixes} samples · ${status.markers} markers · ${status.gaps} GPS gaps"
        if (wasActive && !active && !status.saving) reload()
        if (active || status.saving) wasActive = true else wasActive = false
    }

    fun renderRoutine(service: BridgeService) {
        val detail = if (showRoutineResult) routineError ?: service.takeMacroFeedback else ""
        if (routineResult.text.toString() != detail) routineResult.text = detail
        routineResult.visibility = if (detail.isBlank()) View.GONE else View.VISIBLE
    }

    private fun reload() {
        RideStore.worker.execute {
            val results = runCatching { RideStore.get(app).finished() }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                rides = results.getOrDefault(emptyList())
                loaded = results.isSuccess
                if (selectedId !in rides.map(Ride::id)) selectedId = rides.firstOrNull()?.id
                showSelected()
            }
        }
    }

    private fun showSelected() {
        val ride = rides.firstOrNull { it.id == selectedId }
        savedRide.isEnabled = rides.isNotEmpty()
        export.isEnabled = ride != null
        savedRide.text = ride?.let(::label) ?: "Choose a ride"
        savedSummary.text = when {
            !loaded -> "Saved rides couldn’t be loaded."
            ride == null -> "No saved rides."
            else -> "Loading ride…"
        }
        if (ride != null) RideStore.worker.execute {
            val result = runCatching { RideStore.get(app).track(ride) }.getOrNull()
            activity.runOnUiThread {
                if (!activity.isDestroyed && selectedId == ride.id) {
                    savedSummary.text = if (result == null) "Ride details couldn’t be loaded." else {
                        "${result.fixes.size} samples · ${result.markers.size} markers · ${result.gpsGapCount()} GPS gaps"
                    }
                }
            }
        }
    }

    private fun chooseRide() {
        val choices = rides
        MaterialAlertDialogBuilder(activity).setTitle("Saved rides").setItems(choices.map(::label).toTypedArray()) { _, index ->
            selectedId = choices[index].id
            showSelected()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun chooseExport() {
        val id = selectedId ?: return
        MaterialAlertDialogBuilder(activity).setTitle("Export ride").setItems(RideFormat.entries.map { it.name }.toTypedArray()) { _, index ->
            val format = RideFormat.entries[index]
            try {
                pendingExport = id
                val ride = rides.first { it.id == id }
                exports.getValue(format).launch("OpenBridge-ride-${ride.started}.${format.extension}")
            } catch (_: android.content.ActivityNotFoundException) {
                pendingExport = null
                message("File picker unavailable.")
            }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun label(ride: Ride): String {
        val date = DateFormat.getDateTimeInstance().format(Date(ride.started))
        return if (ride.interrupted) "$date · Interrupted" else date
    }

    private fun message(text: String) {
        if (!activity.isDestroyed) Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
    }
}

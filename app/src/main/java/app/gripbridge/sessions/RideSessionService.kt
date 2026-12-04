package app.gripbridge.sessions

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.ResultReceiver
import android.os.SystemClock
import androidx.lifecycle.MutableLiveData
import app.gripbridge.MainActivity
import app.gripbridge.R
import app.gripbridge.core.SessionAction
import app.gripbridge.core.TargetDelivery
import java.util.concurrent.atomic.AtomicBoolean

internal class RideSessionService : Service(), LocationListener {
    private val main = Handler(Looper.getMainLooper())
    private val manager by lazy { getSystemService(LocationManager::class.java) }
    private var recording: Recording? = null

    private class Recording(val ride: Ride, startedNanos: Long) {
        var fixes = 0
        var markers = 0
        var gpsEnabled = true
        val gaps = RideGpsGaps(startedNanos, ride.started)
        // Accessed only on RideStore.worker, alongside queued writes and finalization.
        var telemetryWriteFailed = false
    }

    private val gapCheck = Runnable { recording?.let(::refreshStatus) }

    private fun refreshStatus(current: Recording) {
        val now = SystemClock.elapsedRealtimeNanos()
        val delay = current.gaps.millisUntilGap(now)
        val message = when {
            !current.gpsEnabled -> "GPS is disabled. Waiting for location."
            delay == 0L -> "GPS gap. Waiting for a fix."
            current.gaps.lastFixNanos == null -> "Waiting for GPS."
            else -> "Recording location."
        }
        publish(current, message, now)
        main.removeCallbacks(gapCheck)
        if (delay > 0) main.postDelayed(gapCheck, delay)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> if (recording == null) startRide(startId, intent.startReply())
            STOP -> recording?.takeIf { it.ride.id == intent.getStringExtra(RIDE_ID) }?.let { finish(false) }
        }
        if (recording == null && intent?.action != START) stopSelf(startId)
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startRide(startId: Int, reply: ResultReceiver?) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED ||
            !manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            state.value = Status(message = "Enable GPS and allow precise location before starting a ride.")
            stopSelf(startId)
            return
        }
        val startedId = try {
            val startedNanos = SystemClock.elapsedRealtimeNanos()
            val ride = RideStore.get(this).begin(System.currentTimeMillis())
            val current = Recording(ride, startedNanos)
            recording = current
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Ride logging", NotificationManager.IMPORTANCE_LOW)
            )
            startForeground(NOTIFICATION, notification(ride), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            activeRecorder = this
            refreshStatus(current)
            ride.id
        } catch (_: RuntimeException) {
            finish(true, "Couldn’t start ride logging. Check location access and phone storage.")
            return
        }
        reply?.send(0, Bundle().apply { putString(RIDE_ID, startedId) })
    }

    override fun onLocationChanged(location: Location) {
        val current = recording ?: return
        if (location.latitude !in -90.0..90.0 || location.longitude !in -180.0..180.0) return
        val receivedNanos = SystemClock.elapsedRealtimeNanos()
        val time = current.gaps.addFix(location.elapsedRealtimeNanos, receivedNanos) ?: return
        val fix = RideFix(time, location.latitude, location.longitude,
            location.altitude.takeIf { location.hasAltitude() && it.isFinite() },
            location.speed.takeIf { location.hasSpeed() && it.isFinite() && it >= 0 },
            location.accuracy.takeIf { location.hasAccuracy() && it.isFinite() && it >= 0 }, current.gaps.segment)
        write(current) { it.addFix(current.ride, fix) }
        current.fixes++
        refreshStatus(current)
    }

    override fun onProviderEnabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) recording?.let {
            it.gpsEnabled = true
            refreshStatus(it)
        }
    }

    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) recording?.let {
            it.gpsEnabled = false
            refreshStatus(it)
        }
    }

    private fun execute(current: Recording, action: SessionAction, deadline: Long,
        receivedAtNanos: Long?, canceled: () -> Boolean, complete: (TargetDelivery) -> Unit) {
        if (recording !== current) {
            complete(TargetDelivery.failed("Ride ended or changed. Start the action again."))
            return
        }
        val time = current.gaps.highlightTimestamp(receivedAtNanos, SystemClock.elapsedRealtimeNanos())
        if (time == null) {
            complete(TargetDelivery.failed("The input timestamp is outside this ride. Press again."))
            return
        }
        RideStore.worker.execute {
            if (canceled() || SystemClock.elapsedRealtime() >= deadline) {
                main.post { complete(TargetDelivery.failed("Ride highlight expired before saving.")) }
                return@execute
            }
            val saved = runCatching {
                when (action) {
                    SessionAction.ADD_HIGHLIGHT -> RideStore.get(applicationContext).addMarker(current.ride, time)
                }
            }.isSuccess
            main.post {
                if (saved) {
                    if (recording === current) {
                        current.markers++
                        refreshStatus(current)
                    }
                    complete(TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Ride highlight saved."))
                } else {
                    complete(TargetDelivery.failed("Couldn’t save the ride highlight."))
                }
            }
        }
    }

    private fun write(current: Recording, block: (RideStore) -> Unit) {
        RideStore.worker.execute {
            if (current.telemetryWriteFailed) return@execute
            try {
                block(RideStore.get(applicationContext))
            } catch (_: RuntimeException) {
                current.telemetryWriteFailed = true
                main.post {
                    if (recording === current) finish(true, "Ride stopped because telemetry couldn’t be saved.")
                }
            }
        }
    }

    private fun finish(interrupted: Boolean, message: String = "Ride saved.") {
        val current = recording
        recording = null
        if (activeRecorder === this) activeRecorder = null
        main.removeCallbacks(gapCheck)
        if (current != null) {
            manager.removeUpdates(this)
            val ended = current.gaps.timestamp(SystemClock.elapsedRealtimeNanos())
            val saving = Status(saving = true, message = "Saving ride…")
            state.value = saving
            RideStore.worker.execute {
                val incomplete = current.telemetryWriteFailed
                val saved = runCatching {
                    RideStore.get(applicationContext).finish(current.ride, ended, interrupted || incomplete)
                }.isSuccess
                main.post {
                    if (state.value === saving) state.value = Status(message = when {
                        !saved -> "Couldn’t finish saving this ride."
                        incomplete && !interrupted -> "Ride saved with incomplete telemetry."
                        else -> message
                    })
                }
            }
        } else state.value = Status(message = message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (recording != null) finish(true, "Ride interrupted.")
        super.onDestroy()
    }

    private fun publish(current: Recording, message: String, now: Long = SystemClock.elapsedRealtimeNanos()) {
        val next = Status(current.ride.id, current.fixes, current.markers, current.gaps.count(now), message = message)
        if (state.value != next) state.value = next
    }

    private fun notification(ride: Ride): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).setAction(OPEN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 0, command(this, STOP, ride.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle("OpenBridge ride recording")
            .setContentText("Saving GPS samples on this phone")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop ride", stop).build())
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    data class Status(val rideId: String? = null, val fixes: Int = 0, val markers: Int = 0,
        val gaps: Int = 0, val saving: Boolean = false, val message: String = "")

    class PreparedAction internal constructor(
        private val dispatch: (Long, () -> Boolean, (TargetDelivery) -> Unit) -> Unit,
    ) {
        private val canceled = AtomicBoolean()
        fun cancel() { canceled.set(true) }
        fun send(deadline: Long, complete: (TargetDelivery) -> Unit) = dispatch(deadline, canceled::get, complete)
    }

    companion object {
        const val OPEN = "app.gripbridge.OPEN_SESSIONS"
        const val START = "app.gripbridge.START_RIDE"
        const val STOP = "app.gripbridge.STOP_RIDE"
        private const val RIDE_ID = "ride_id"
        private const val START_REPLY = "ride_start_reply"
        private const val CHANNEL = "ride_logging"
        private const val NOTIFICATION = 512
        val state = MutableLiveData(Status())
        private var activeRecorder: RideSessionService? = null

        /** Called on the main thread. A shortcut can mark an active ride. */
        fun dispatch(action: SessionAction, receivedAtNanos: Long? = null, complete: (TargetDelivery) -> Unit) {
            prepare(action, receivedAtNanos).send(Long.MAX_VALUE, complete)
        }

        fun prepare(action: SessionAction, receivedAtNanos: Long? = null): PreparedAction {
            val recorder = activeRecorder
            val current = recorder?.recording
            return PreparedAction { deadline, canceled, complete ->
                if (recorder == null || current == null) {
                    complete(TargetDelivery.failed("Start a ride in Sessions first."))
                } else recorder.execute(current, action, deadline, receivedAtNanos, canceled, complete)
            }
        }

        fun command(context: Context, action: String, id: String? = null) =
            Intent(context, RideSessionService::class.java).setAction(action).putExtra(RIDE_ID, id)

        fun startCommand(context: Context, onStarted: (String) -> Unit): Intent {
            val reply = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    if (resultCode == 0) resultData?.getString(RIDE_ID)?.let(onStarted)
                }
            }
            return command(context, START).putExtra(START_REPLY, reply)
        }

        private fun Intent.startReply(): ResultReceiver? =
            if (android.os.Build.VERSION.SDK_INT >= 33) getParcelableExtra(START_REPLY, ResultReceiver::class.java)
            else @Suppress("DEPRECATION") getParcelableExtra(START_REPLY)
    }
}

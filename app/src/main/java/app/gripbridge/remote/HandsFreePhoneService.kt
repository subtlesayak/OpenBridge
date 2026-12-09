package app.gripbridge.remote

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import app.gripbridge.MainActivity
import app.gripbridge.R
import app.gripbridge.core.TargetDelivery
import app.gripbridge.core.TargetDelivery.State
import app.gripbridge.interop.ActionRequest
import app.gripbridge.interop.HandsFreeAction
import app.gripbridge.interop.HandsFreeAuthorization
import app.gripbridge.interop.HandsFreeBinding
import app.gripbridge.interop.InputEvent
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** The arm is live in memory only. Input events can act only through an existing foreground service. */
@SuppressLint("MissingPermission")
internal class HandsFreePhoneService : Service() {
    data class ArmStatus(val binding: HandsFreeBinding?, val detail: String)

    private data class ArmRequest(val binding: HandsFreeBinding, val controlLabel: String, val value: String,
                                  val voiceLimitMillis: Int)
    private class Arm(val settings: ArmRequest, nowNanos: Long) {
        val expiresAtNanos = nowNanos + ARM_MS * 1_000_000L
        val authorization = HandsFreeAuthorization(settings.binding, nowNanos, expiresAtNanos)
    }
    private data class VoiceNote(val uri: Uri, val file: ParcelFileDescriptor, val recorder: MediaRecorder)
    private class SosRequest(val action: ActionRequest, val complete: (TargetDelivery) -> Unit) {
        val token: String = UUID.randomUUID().toString()
        var location: CancellationSignal? = null
        var sentCallback: PendingIntent? = null
        var sentTimeout: Runnable? = null
    }
    private val handler = Handler(Looper.getMainLooper())
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var arm: Arm? = null
    private var voice: VoiceNote? = null
    private val voiceTimeout = Runnable { finishVoice(atLimit = true) }
    private var sos: SosRequest? = null
    private var nextTelephonyAction = 0L
    private var smsReceiverRegistered = false
    private val smsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val current = sos ?: return
            if (current.sentCallback == null || intent.action != SMS_RESULT ||
                intent.getStringExtra("token") != current.token) return
            val result = if (resultCode == Activity.RESULT_OK) TargetDelivery(State.ACKNOWLEDGED, "Android reports the SOS text was sent.")
                else TargetDelivery.failed("Android could not send the SOS text.")
            finishSos(current, result)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            end("Hands-free phone actions disarmed.")
            return START_NOT_STICKY
        }
        val requested = pendingArm
        pendingArm = null
        if (requested == null || arm != null) {
            if (arm == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val type = when (requested.binding.action) {
            HandsFreeAction.VOICE_NOTE -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            HandsFreeAction.SOS_TEXT -> ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            HandsFreeAction.CALL_CONTACT -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        try {
            val detail = "Armed · ${requested.binding.action.capability.label} · ${requested.controlLabel}"
            startForeground(NOTIFICATION, notification(detail), type)
            arm = Arm(requested, SystemClock.elapsedRealtimeNanos())
            active = this
            publishStatus(detail)
            handler.postDelayed({ end("Hands-free arm expired.") }, ARM_MS)
        } catch (_: RuntimeException) {
            end("Couldn’t arm hands-free. Open Assignments and check permissions.")
        }
        return START_NOT_STICKY
    }

    private fun run(binding: HandsFreeBinding, event: InputEvent, request: ActionRequest,
                    complete: (TargetDelivery) -> Unit) {
        val current = arm ?: return complete(TargetDelivery.failed("Arm this control in Assignments first."))
        if (request.cancellationReason != null || SystemClock.elapsedRealtime() >= request.deadlineMs)
            return complete(TargetDelivery.failed("The hands-free action expired."))
        when (current.authorization.accept(binding, event, SystemClock.elapsedRealtimeNanos())) {
            HandsFreeAuthorization.Decision.DIFFERENT_BINDING ->
                return complete(TargetDelivery.failed("Arm this control in Assignments first."))
            HandsFreeAuthorization.Decision.EXPIRED -> {
                end("Hands-free arm expired.")
                return complete(TargetDelivery.failed("Hands-free arm expired."))
            }
            HandsFreeAuthorization.Decision.STALE ->
                return complete(TargetDelivery.failed("Use ${current.settings.controlLabel} again."))
            HandsFreeAuthorization.Decision.ACCEPTED -> Unit
        }
        if (missingPermissions(this, binding.action).isNotEmpty() || !notificationsAvailable(this)) {
            end("Hands-free access changed. Check permissions before arming again.")
            return complete(TargetDelivery.failed(status))
        }
        if (binding.action == HandsFreeAction.VOICE_NOTE) {
            complete(if (voice == null) startVoice(current.settings) else checkNotNull(finishVoice()))
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now < nextTelephonyAction || sos != null) {
            return complete(TargetDelivery.failed("Wait before trying this phone action again."))
        }
        nextTelephonyAction = now + TELEPHONY_COOLDOWN_MS
        if (binding.action == HandsFreeAction.CALL_CONTACT) complete(placeCall(current.settings.value))
        else requestLocation(current, request, complete)
    }

    private fun placeCall(number: String): TargetDelivery = try {
        if (getSystemService(TelephonyManager::class.java).isEmergencyNumber(number)) {
            report(TargetDelivery.failed("Choose a personal contact for hands-free calls."))
        } else {
            getSystemService(TelecomManager::class.java)
                .placeCall(Uri.fromParts("tel", number, null), Bundle.EMPTY)
            report(TargetDelivery.sent("Call requested from Android."))
        }
    } catch (_: RuntimeException) {
        report(TargetDelivery.failed("Android couldn’t place the call. Check calling permission and SIM settings."))
    }

    private fun requestLocation(armed: Arm, request: ActionRequest, complete: (TargetDelivery) -> Unit) {
        val operation = SosRequest(request, complete)
        sos = operation
        request.onCancel {
            if (sos === operation) {
                val submitted = operation.sentCallback != null
                clearSos(operation)
                report(if (submitted) "SOS interrupted. Check Messages for its status." else "SOS canceled before sending.")
            }
        }
        if (sos !== operation) return
        val manager = getSystemService(LocationManager::class.java)
        val precise = allowed(Manifest.permission.ACCESS_FINE_LOCATION)
        val provider = when {
            precise && manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> null
        }
        if (provider == null) {
            sendSos(armed, operation, null)
            return
        }
        val signal = CancellationSignal()
        operation.location = signal
        try {
            manager.getCurrentLocation(provider, LocationRequest.Builder(0L).setDurationMillis(LOCATION_TIMEOUT_MS).build(),
                signal, mainExecutor) { location ->
                if (sos !== operation || operation.location !== signal) return@getCurrentLocation
                operation.location = null
                sendSos(armed, operation, location?.takeIf(::freshLocation))
            }
            report("Getting current location for SOS…")
        } catch (_: RuntimeException) {
            operation.location = null
            sendSos(armed, operation, null)
        }
    }

    private fun freshLocation(location: Location): Boolean {
        val ageNanos = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        return ageNanos in 0..60_000_000_000L &&
            location.latitude in -90.0..90.0 && location.longitude in -180.0..180.0
    }

    private fun sendSos(armed: Arm, operation: SosRequest, location: Location?) {
        if (sos !== operation || arm !== armed) return
        if (operation.action.cancellationReason != null || SystemClock.elapsedRealtime() >= operation.action.deadlineMs ||
            SystemClock.elapsedRealtimeNanos() >= armed.expiresAtNanos) {
            return finishSos(operation, TargetDelivery.failed("SOS expired before sending."))
        }
        if (missingPermissions(this, HandsFreeAction.SOS_TEXT).isNotEmpty() || !notificationsAvailable(this)) {
            end("Hands-free access changed. Check permissions before arming again.")
            return
        }
        val subscription = SubscriptionManager.getDefaultSmsSubscriptionId()
        if (!SubscriptionManager.isValidSubscriptionId(subscription))
            return finishSos(operation, TargetDelivery.failed("Choose a default SMS SIM before sending an SOS text."))
        val position = location?.let {
            "https://maps.google.com/?q=%.5f,%.5f".format(Locale.ROOT, it.latitude, it.longitude)
        } ?: "Location unavailable."
        try {
            val number = armed.settings.value
            if (getSystemService(TelephonyManager::class.java).isEmergencyNumber(number))
                return finishSos(operation, TargetDelivery.failed("Choose a personal contact for SOS texts."))
            if (!smsReceiverRegistered) {
                val filter = IntentFilter(SMS_RESULT)
                ContextCompat.registerReceiver(this, smsReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
                smsReceiverRegistered = true
            }
            val callback = PendingIntent.getBroadcast(this, NOTIFICATION,
                Intent(SMS_RESULT).setPackage(packageName).putExtra("token", operation.token),
                PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            operation.sentCallback = callback
            getSystemService(SmsManager::class.java).createForSubscriptionId(subscription)
                .sendTextMessage(number, null, "SOS: I need help. $position", callback, null)
            val timeout = Runnable {
                finishSos(operation, TargetDelivery(State.UNKNOWN, "Android did not confirm sending the SOS text."))
            }
            operation.sentTimeout = timeout
            handler.postDelayed(timeout, SMS_RESULT_TIMEOUT_MS)
            report(if (location == null) "SOS text requested without a location." else "SOS text with location requested.")
        } catch (_: RuntimeException) {
            finishSos(operation, TargetDelivery.failed("Android couldn’t request the SOS text. Check SMS permission and service."))
        }
    }

    private fun finishSos(operation: SosRequest, result: TargetDelivery) {
        if (sos !== operation) return
        clearSos(operation)
        operation.complete(report(result))
    }

    private fun clearSos(operation: SosRequest) {
        sos = null
        operation.location?.cancel()
        operation.sentCallback?.cancel()
        operation.sentTimeout?.let(handler::removeCallbacks)
    }

    private fun startVoice(request: ArmRequest): TargetDelivery {
        val voiceLimit = request.voiceLimitMillis
        var uri: Uri? = null
        var file: ParcelFileDescriptor? = null
        var recorder: MediaRecorder? = null
        try {
            val name = SimpleDateFormat("'Voice note' yyyy-MM-dd HH-mm-ss'.m4a'", Locale.ROOT).format(Date())
            uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/OpenBridge")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }) ?: throw IOException("No recording destination")
            file = contentResolver.openFileDescriptor(uri, "w") ?: throw IOException("No recording file")
            val next = MediaRecorder(this)
            recorder = next
            next.setAudioSource(MediaRecorder.AudioSource.MIC)
            next.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            next.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            next.setOutputFile(file.fileDescriptor)
            // The app finalizes first. The recorder's own limit caps capture if its handler stalls.
            next.setMaxDuration(voiceLimit + VOICE_LIMIT_GRACE_MS)
            next.setOnInfoListener { source, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED && voice?.recorder === source)
                    finishVoice(atLimit = true)
            }
            next.setOnErrorListener { source, _, _ ->
                if (voice?.recorder === source) finishVoice()
            }
            next.prepare()
            next.start()
            voice = VoiceNote(uri, file, next)
            handler.postDelayed(voiceTimeout, voiceLimit.toLong())
            return report(TargetDelivery(State.ACKNOWLEDGED, "Recording voice note · use ${request.controlLabel} again to save."))
        } catch (_: Exception) {
            runCatching { recorder?.release() }
            runCatching { file?.close() }
            uri?.let { runCatching { contentResolver.delete(it, null, null) } }
            return report(TargetDelivery.failed("Couldn’t start the voice note. Check microphone access and storage."))
        }
    }

    private fun finishVoice(atLimit: Boolean = false): TargetDelivery? {
        val note = voice ?: return null
        voice = null
        handler.removeCallbacks(voiceTimeout)
        val stopped = runCatching { note.recorder.stop() }.isSuccess
        runCatching { note.recorder.release() }
        runCatching { note.file.close() }
        // Android may have already finalized a valid file before the limit/error callback arrived.
        if (!stopped && !containsAudio(note.uri)) {
            // Preserve a note reached at the limit if the platform has not finished finalizing it.
            if (!atLimit) runCatching { contentResolver.delete(note.uri, null, null) }
            return report(if (atLimit) TargetDelivery(State.UNKNOWN,
                "Couldn’t verify the voice note at its time limit. The pending file was kept.")
            else TargetDelivery.failed("The voice note had no playable audio."))
        }
        val published = runCatching {
            contentResolver.update(note.uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null) == 1
        }.getOrDefault(false)
        val result = if (published) TargetDelivery(State.ACKNOWLEDGED,
            if (atLimit) "Voice note saved in Music/OpenBridge · time limit reached." else "Voice note saved in Music/OpenBridge.")
        else TargetDelivery.failed("Couldn’t publish the voice note. The pending file was kept.")
        return report(result)
    }

    private fun containsAudio(uri: Uri): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(this, uri, null)
            val audioTrack = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return false
            extractor.selectTrack(audioTrack)
            extractor.sampleSize > 0
        } catch (_: Exception) {
            false
        } finally {
            extractor.release()
        }
    }

    private fun notification(detail: String = status): Notification {
        val open = PendingIntent.getActivity(this, NOTIFICATION,
            Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, NOTIFICATION,
            Intent(this, HandsFreePhoneService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle("Hands-free phone actions")
            .setContentText(detail)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Disarm", stop).build())
            .build()
    }

    private fun report(message: String) {
        publishStatus(message)
        if (active === this) notifications.notify(NOTIFICATION, notification())
    }

    private fun report(result: TargetDelivery): TargetDelivery = result.also { report(it.detail) }

    private fun end(reason: String) {
        val voiceResult = finishVoice()?.detail
        if (active === this) active = null
        arm = null
        publishStatus(listOfNotNull(reason, voiceResult).joinToString(" "))
        handler.removeCallbacksAndMessages(null)
        sos?.let { operation ->
            val result = if (operation.sentCallback == null) TargetDelivery.failed("SOS canceled before sending.")
                else TargetDelivery(State.UNKNOWN, "SOS interrupted. Check Messages for its status.")
            clearSos(operation)
            operation.complete(result)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (arm != null) end("Hands-free phone actions disarmed.")
        if (smsReceiverRegistered) unregisterReceiver(smsReceiver)
        super.onDestroy()
    }

    companion object {
        private const val STOP = "app.gripbridge.HANDS_FREE_STOP"
        private const val SMS_RESULT = "app.gripbridge.HANDS_FREE_SMS_RESULT"
        private const val CHANNEL = "casio_hands_free"
        private const val NOTIFICATION = 43
        private const val LOCATION_TIMEOUT_MS = 15_000L
        private const val TELEPHONY_COOLDOWN_MS = 30_000L
        private const val SMS_RESULT_TIMEOUT_MS = 30_000L
        const val SOS_TIMEOUT_MS = LOCATION_TIMEOUT_MS + SMS_RESULT_TIMEOUT_MS + 1_000L
        private const val ARM_MS = 4 * 60 * 60 * 1000L
        private const val VOICE_LIMIT_MS = 60 * 60 * 1000
        private const val VOICE_LIMIT_GRACE_MS = 5_000

        private var pendingArm: ArmRequest? = null
        private var active: HandsFreePhoneService? = null
        private const val DISARMED = "Hands-free phone actions disarmed."
        private val state = MutableLiveData(ArmStatus(null, DISARMED))
        val armStatus: LiveData<ArmStatus> get() = state
        val status get() = state.value?.detail ?: DISARMED
        val armedBinding get() = active?.arm?.settings?.binding ?: pendingArm?.binding
        val armed get() = armedBinding != null

        private fun publishStatus(detail: String) {
            state.value = ArmStatus(armedBinding, detail)
        }

        fun missingPermissions(context: Context, action: HandsFreeAction): Array<String> = buildList {
            when (action) {
                HandsFreeAction.VOICE_NOTE -> add(Manifest.permission.RECORD_AUDIO)
                HandsFreeAction.CALL_CONTACT -> add(Manifest.permission.CALL_PHONE)
                HandsFreeAction.SOS_TEXT -> {
                    add(Manifest.permission.SEND_SMS)
                    if (!context.allowed(Manifest.permission.ACCESS_COARSE_LOCATION)) {
                        add(Manifest.permission.ACCESS_COARSE_LOCATION)
                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filterNot { context.allowed(it) }.toTypedArray()

        fun arm(activity: ComponentActivity, binding: HandsFreeBinding, controlLabel: String, value: String,
                voiceLimitMillis: Int = VOICE_LIMIT_MS): String? {
            if (armed) return "Disarm the current hands-free action first."
            require(binding.action.normalize(value) == value)
            require(voiceLimitMillis in 1..VOICE_LIMIT_MS)
            if (activity.isFinishing || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
                activity.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
                return "Open and unlock OpenBridge to arm this control."
            if (missingPermissions(activity, binding.action).isNotEmpty()) return "Allow the required permissions before arming."
            val manager = activity.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Hands-free phone actions", NotificationManager.IMPORTANCE_LOW))
            if (!notificationsAvailable(activity)) return "Enable hands-free notifications to arm this action."
            pendingArm = ArmRequest(binding, controlLabel, value, voiceLimitMillis)
            return try {
                activity.startForegroundService(Intent(activity, HandsFreePhoneService::class.java))
                publishStatus("Arming hands-free…")
                null
            } catch (_: RuntimeException) {
                pendingArm = null
                publishStatus("Couldn’t start hands-free.")
                "Couldn’t start hands-free. Keep OpenBridge visible and try again."
            }
        }

        fun trigger(binding: HandsFreeBinding, event: InputEvent, request: ActionRequest, complete: (TargetDelivery) -> Unit) {
            val service = active
            if (service == null) complete(TargetDelivery.failed("Arm this control in Assignments first."))
            else service.run(binding, event, request, complete)
        }

        fun disarm(context: Context) {
            if (!armed) return
            pendingArm = null
            val service = active
            if (service == null) publishStatus(DISARMED) else service.end(DISARMED)
            context.stopService(Intent(context, HandsFreePhoneService::class.java))
        }

        private fun Context.allowed(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

        private fun notificationsAvailable(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance
                ?.let { it != NotificationManager.IMPORTANCE_NONE } == true
        }
    }
}

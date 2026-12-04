package app.gripbridge.remote

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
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
import app.gripbridge.MainActivity
import app.gripbridge.R
import app.gripbridge.core.CnctCommand.Shortcut
import org.avmedia.gshockapi.io.IO.WatchButton
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The arm is live in memory only. A Casio event never starts a service or grants permission. */
@SuppressLint("MissingPermission")
internal class CasioHandsFreeService : Service() {
    private data class Arm(val gesture: WatchButton, val action: Shortcut, val value: String, val voiceLimitMillis: Int) {
        val gestureLabel get() = if (gesture == WatchButton.FIND_PHONE) "FIND" else "CNCT"
    }
    private data class VoiceNote(val uri: Uri, val file: ParcelFileDescriptor, val recorder: MediaRecorder)
    private val handler = Handler(Looper.getMainLooper())
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var arm: Arm? = null
    private var lastGestureAtNanos = 0L
    private var expiresAt = 0L
    private var voice: VoiceNote? = null
    private val voiceTimeout = Runnable { finishVoice(atLimit = true) }
    private var locationRequest: CancellationSignal? = null
    private var nextTelephonyAction = 0L
    private var smsResult: PendingIntent? = null
    private var smsSuccess: (() -> Unit)? = null
    private var smsResultToken = 0
    private var smsReceiverRegistered = false
    private val smsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (smsResult == null || intent.action != SMS_RESULT ||
                intent.getIntExtra("token", -1) != smsResultToken) return
            val success = smsSuccess
            clearSmsResult()
            if (resultCode == Activity.RESULT_OK) success?.invoke()
            report(if (resultCode == Activity.RESULT_OK) "SOS text sent by Android." else "Android could not send the SOS text.")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            end("Casio hands-free disarmed.")
            return START_NOT_STICKY
        }
        val requested = pendingArm
        pendingArm = null
        if (requested == null || arm != null) {
            if (arm == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val type = when (requested.action) {
            Shortcut.VOICE_NOTE -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            Shortcut.SOS_TEXT -> ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        try {
            arm = requested
            status = "Armed · ${requested.action.label}"
            startForeground(NOTIFICATION, notification(), type)
            lastGestureAtNanos = SystemClock.elapsedRealtimeNanos()
            expiresAt = lastGestureAtNanos / 1_000_000L + ARM_MS
            active = this
            handler.postDelayed({ end("Casio hands-free arm expired.") }, ARM_MS)
        } catch (_: RuntimeException) {
            end("Couldn’t arm Casio hands-free. Open Remote and check permissions.")
        }
        return START_NOT_STICKY
    }

    private fun run(request: Arm, receivedAtNanos: Long, onSuccess: () -> Unit): String {
        if (request !== arm) return "Arm this Casio action in Remote first."
        if (SystemClock.elapsedRealtime() >= expiresAt) {
            val expired = "Casio hands-free arm expired."
            end(expired)
            return expired
        }
        if (receivedAtNanos <= lastGestureAtNanos || receivedAtNanos > SystemClock.elapsedRealtimeNanos()) {
            return "Hold ${request.gestureLabel} again."
        }
        lastGestureAtNanos = receivedAtNanos
        return when (request.action) {
            Shortcut.VOICE_NOTE -> if (voice == null) startVoice(onSuccess) else finishVoice(onSuccess = onSuccess)
            Shortcut.CALL_CONTACT, Shortcut.SOS_TEXT -> {
                val now = SystemClock.elapsedRealtime()
                if (now < nextTelephonyAction || locationRequest != null || smsResult != null)
                    return "Wait before trying the Casio phone action again."
                nextTelephonyAction = now + TELEPHONY_COOLDOWN_MS
                if (request.action == Shortcut.CALL_CONTACT) placeCall(request.value, onSuccess) else requestLocation(request, onSuccess)
            }
            else -> "Casio hands-free action unavailable."
        }
    }

    private fun placeCall(number: String, onSuccess: () -> Unit): String = try {
        if (getSystemService(TelephonyManager::class.java).isEmergencyNumber(number)) {
            report("Choose a personal contact for Casio calls.")
        } else {
            getSystemService(TelecomManager::class.java)
                .placeCall(Uri.fromParts("tel", number, null), Bundle.EMPTY)
            onSuccess()
            report("Call requested from Android.")
        }
    } catch (_: RuntimeException) {
        report("Android couldn’t place the call. Check calling permission and SIM settings.")
    }

    private fun requestLocation(request: Arm, onSuccess: () -> Unit): String {
        val manager = getSystemService(LocationManager::class.java)
        val precise = allowed(Manifest.permission.ACCESS_FINE_LOCATION)
        val provider = when {
            precise && manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> return sendSos(request.value, null, onSuccess)
        }
        val signal = CancellationSignal()
        locationRequest = signal
        try {
            manager.getCurrentLocation(provider, LocationRequest.Builder(0L).setDurationMillis(LOCATION_TIMEOUT_MS).build(),
                signal, mainExecutor) { location ->
                if (locationRequest !== signal || arm !== request) return@getCurrentLocation
                locationRequest = null
                if (SystemClock.elapsedRealtime() >= expiresAt) {
                    end("Casio hands-free arm expired.")
                    return@getCurrentLocation
                }
                sendSos(request.value, location?.takeIf(::freshLocation), onSuccess)
            }
        } catch (_: RuntimeException) {
            locationRequest = null
            return sendSos(request.value, null, onSuccess)
        }
        return report("Getting current location for SOS…")
    }

    private fun freshLocation(location: Location): Boolean {
        val ageNanos = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        return ageNanos in 0..60_000_000_000L &&
            location.latitude in -90.0..90.0 && location.longitude in -180.0..180.0
    }

    private fun sendSos(number: String, location: Location?, onSuccess: () -> Unit): String {
        val subscription = SubscriptionManager.getDefaultSmsSubscriptionId()
        if (!SubscriptionManager.isValidSubscriptionId(subscription))
            return report("Choose a default SMS SIM before sending an SOS text.")
        val position = location?.let {
            "https://maps.google.com/?q=%.5f,%.5f".format(Locale.ROOT, it.latitude, it.longitude)
        } ?: "Location unavailable."
        try {
            if (getSystemService(TelephonyManager::class.java).isEmergencyNumber(number))
                return report("Choose a personal contact for SOS texts.")
            if (!smsReceiverRegistered) {
                val filter = IntentFilter(SMS_RESULT)
                ContextCompat.registerReceiver(this, smsReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
                smsReceiverRegistered = true
            }
            val token = ++smsResultToken
            val callback = PendingIntent.getBroadcast(this, token,
                Intent(SMS_RESULT).setPackage(packageName).putExtra("token", token),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            smsResult = callback
            smsSuccess = onSuccess
            getSystemService(SmsManager::class.java).createForSubscriptionId(subscription)
                .sendTextMessage(number, null, "SOS: I need help. $position", callback, null)
            handler.postDelayed({
                if (smsResultToken == token && smsResult != null) {
                    clearSmsResult()
                    report("Android did not confirm sending the SOS text.")
                }
            }, TELEPHONY_COOLDOWN_MS)
        } catch (_: RuntimeException) {
            clearSmsResult()
            return report("Android couldn’t request the SOS text. Check SMS permission and service.")
        }
        return report(if (location == null) "SOS text requested without a location." else "SOS text with location requested.")
    }

    private fun clearSmsResult() {
        smsResult?.cancel()
        smsResult = null
        smsSuccess = null
    }

    private fun startVoice(onSuccess: () -> Unit): String {
        val request = checkNotNull(arm)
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
            onSuccess()
            handler.postDelayed(voiceTimeout, voiceLimit.toLong())
            return report("Recording voice note · hold ${request.gestureLabel} to save.")
        } catch (_: Exception) {
            runCatching { recorder?.release() }
            runCatching { file?.close() }
            uri?.let { runCatching { contentResolver.delete(it, null, null) } }
            return report("Couldn’t start the voice note. Check microphone access and storage.")
        }
    }

    private fun finishVoice(atLimit: Boolean = false, onSuccess: () -> Unit = {}): String {
        val note = voice ?: return status
        voice = null
        handler.removeCallbacks(voiceTimeout)
        val stopped = runCatching { note.recorder.stop() }.isSuccess
        runCatching { note.recorder.release() }
        runCatching { note.file.close() }
        // Android may have already finalized a valid file before the limit/error callback arrived.
        if (!stopped && !containsAudio(note.uri)) {
            // Preserve a note reached at the limit if the platform has not finished finalizing it.
            if (!atLimit) runCatching { contentResolver.delete(note.uri, null, null) }
            return report(if (atLimit) "Couldn’t verify the voice note at its time limit. The pending file was kept."
                else "The voice note had no playable audio.")
        }
        val published = runCatching {
            contentResolver.update(note.uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null) == 1
        }.getOrDefault(false)
        if (published) onSuccess()
        return report(when {
            !published -> "Couldn’t publish the voice note. The pending file was kept."
            atLimit -> "Voice note saved in Music/OpenBridge · time limit reached."
            else -> "Voice note saved in Music/OpenBridge."
        })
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

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, NOTIFICATION,
            Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, NOTIFICATION,
            Intent(this, CasioHandsFreeService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle("Casio hands-free")
            .setContentText(status)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Disarm", stop).build())
            .build()
    }

    private fun report(message: String): String {
        status = message
        if (active === this) notifications.notify(NOTIFICATION, notification())
        return message
    }

    private fun end(reason: String) {
        val voiceResult = if (voice != null) finishVoice() else null
        if (active === this) active = null
        status = listOfNotNull(reason, voiceResult).joinToString(" ")
        arm = null
        handler.removeCallbacksAndMessages(null)
        locationRequest?.cancel()
        locationRequest = null
        clearSmsResult()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (arm != null) end("Casio hands-free disarmed.")
        if (smsReceiverRegistered) unregisterReceiver(smsReceiver)
        super.onDestroy()
    }

    companion object {
        private const val STOP = "app.gripbridge.CASIO_HANDS_FREE_STOP"
        private const val SMS_RESULT = "app.gripbridge.CASIO_SMS_RESULT"
        private const val CHANNEL = "casio_hands_free"
        private const val NOTIFICATION = 43
        private const val LOCATION_TIMEOUT_MS = 15_000L
        private const val TELEPHONY_COOLDOWN_MS = 30_000L
        private const val ARM_MS = 4 * 60 * 60 * 1000L
        private const val VOICE_LIMIT_MS = 60 * 60 * 1000
        private const val VOICE_LIMIT_GRACE_MS = 5_000

        private var pendingArm: Arm? = null
        private var active: CasioHandsFreeService? = null
        @Volatile var status: String = "Casio hands-free disarmed."
            private set
        val armed get() = pendingArm != null || active != null

        fun missingPermissions(context: Context, action: Shortcut): Array<String> = buildList {
            when (action) {
                Shortcut.VOICE_NOTE -> add(Manifest.permission.RECORD_AUDIO)
                Shortcut.CALL_CONTACT -> add(Manifest.permission.CALL_PHONE)
                Shortcut.SOS_TEXT -> {
                    add(Manifest.permission.SEND_SMS)
                    if (!context.allowed(Manifest.permission.ACCESS_COARSE_LOCATION)) {
                        add(Manifest.permission.ACCESS_COARSE_LOCATION)
                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                    }
                }
                else -> Unit
            }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filterNot { context.allowed(it) }.toTypedArray()

        fun arm(context: Context, gesture: WatchButton, action: Shortcut, value: String,
                voiceLimitMillis: Int = VOICE_LIMIT_MS): String? {
            if (armed) return "Disarm the current Casio action first."
            require(gesture == WatchButton.LOWER_LEFT || gesture == WatchButton.FIND_PHONE)
            require(action.handsFree && action.normalize(value) == value)
            require(voiceLimitMillis in 1..VOICE_LIMIT_MS)
            if (missingPermissions(context, action).isNotEmpty()) return "Allow the required permissions before arming."
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Casio hands-free", NotificationManager.IMPORTANCE_LOW))
            if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL).importance == NotificationManager.IMPORTANCE_NONE)
                return "Enable Casio hands-free notifications to arm this action."
            pendingArm = Arm(gesture, action, value, voiceLimitMillis)
            return try {
                context.startForegroundService(Intent(context, CasioHandsFreeService::class.java))
                status = "Arming Casio hands-free…"
                null
            } catch (_: RuntimeException) {
                pendingArm = null
                "Couldn’t start Casio hands-free. Keep OpenBridge visible and try again."
            }
        }

        fun trigger(gesture: WatchButton, action: Shortcut, value: String,
                    receivedAtNanos: Long, onSuccess: () -> Unit): String =
            active?.let { service ->
                service.arm?.takeIf { it.gesture == gesture && it.action == action && it.value == value }
                    ?.let { service.run(it, receivedAtNanos, onSuccess) }
            }
                ?: "Arm this Casio action in Remote first."

        fun disarm(context: Context) {
            if (!armed) return
            if (pendingArm != null) status = "Casio hands-free disarmed."
            pendingArm = null
            active?.end("Casio hands-free disarmed.")
            context.stopService(Intent(context, CasioHandsFreeService::class.java))
        }

        private fun Context.allowed(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }
}

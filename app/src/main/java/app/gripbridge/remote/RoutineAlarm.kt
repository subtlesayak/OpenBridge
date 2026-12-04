package app.gripbridge.remote

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.UUID

/** A wakeup for the currently armed in-memory routine, owned by the running bridge. */
internal class RoutineAlarm(private val context: Context, private val onDue: () -> Unit) {
    private val manager = context.getSystemService(AlarmManager::class.java)
    private val action = "${context.packageName}.ROUTINE_ALARM"
    private var wakeup: Wakeup? = null
    private data class Wakeup(val id: String, val intent: PendingIntent)

    val canWake get() = manager.canScheduleExactAlarms()
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val expected = wakeup ?: return
            if (intent.action == action && intent.identifier == expected.id) onDue()
        }
    }

    fun register() {
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun schedule(atElapsedMs: Long): Boolean {
        if (!manager.canScheduleExactAlarms()) return false
        cancel()
        val id = UUID.randomUUID().toString()
        val pending = PendingIntent.getBroadcast(context, 0,
            Intent(action).setPackage(context.packageName).setIdentifier(id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        return try {
            manager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsedMs, pending)
            wakeup = Wakeup(id, pending)
            true
        } catch (_: SecurityException) {
            pending.cancel()
            false
        }
    }

    fun cancel() {
        val current = wakeup ?: return
        wakeup = null
        manager.cancel(current.intent)
        current.intent.cancel()
    }

    fun close() {
        cancel()
        context.unregisterReceiver(receiver)
    }
}

internal fun nextRoutineClockTime(now: ZonedDateTime, selected: LocalTime): ZonedDateTime {
    val date = now.toLocalDate()
    val today = date.atTime(selected).atZone(now.zone)
    if (today.isAfter(now)) return today
    val laterToday = today.withLaterOffsetAtOverlap()
    return if (laterToday.isAfter(now)) laterToday else date.plusDays(1).atTime(selected).atZone(now.zone)
}

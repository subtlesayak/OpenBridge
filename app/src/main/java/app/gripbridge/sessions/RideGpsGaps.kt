package app.gripbridge.sessions

import java.util.concurrent.TimeUnit

internal const val GPS_GAP_MILLIS = 10_000L

internal class RideGpsGaps(private val startedNanos: Long, private val startedMillis: Long) {
    var lastFixNanos: Long? = null
        private set
    var segment = 0
        private set
    private var initialGap = 0

    fun timestamp(atNanos: Long): Long =
        startedMillis + TimeUnit.NANOSECONDS.toMillis(atNanos - startedNanos)

    fun highlightTimestamp(receivedAtNanos: Long?, handledAtNanos: Long): Long? {
        val time = receivedAtNanos ?: handledAtNanos
        if (time !in startedNanos..handledAtNanos) return null
        return timestamp(time)
    }

    fun addFix(atNanos: Long, receivedNanos: Long = atNanos): Long? {
        val fixNanos = minOf(atNanos, receivedNanos)
        val previous = lastFixNanos
        if (fixNanos < startedNanos || (previous != null && fixNanos <= previous)) return null
        val fixMillis = timestamp(fixNanos)
        if (fixMillis - timestamp(previous ?: startedNanos) >= GPS_GAP_MILLIS) {
            if (previous == null) initialGap = 1 else segment++
        }
        lastFixNanos = fixNanos
        return fixMillis
    }

    fun millisUntilGap(nowNanos: Long): Long =
        (GPS_GAP_MILLIS - (timestamp(nowNanos) - timestamp(lastFixNanos ?: startedNanos))).coerceAtLeast(0)

    fun isOpen(nowNanos: Long): Boolean = millisUntilGap(nowNanos) == 0L

    fun count(nowNanos: Long): Int = initialGap + segment + if (isOpen(nowNanos)) 1 else 0
}

internal fun RideTrack.gpsGapCount(): Int {
    val ended = checkNotNull(ride.ended)
    val first = fixes.firstOrNull() ?: return if (ended - ride.started >= GPS_GAP_MILLIS) 1 else 0
    val last = fixes.last()
    val initial = if (first.time - ride.started >= GPS_GAP_MILLIS) 1 else 0
    val trailing = if (ended - last.time >= GPS_GAP_MILLIS) 1 else 0
    return initial + last.segment + trailing
}

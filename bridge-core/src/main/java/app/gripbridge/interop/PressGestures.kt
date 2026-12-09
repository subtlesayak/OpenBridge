package app.gripbridge.interop

/** Classifies observed down and up events on one monotonic clock. */
class PressGestures<Key>(private val tapWindowMs: Long, private val holdMs: Long) {
    data class Activation<Key>(val key: Key, val gesture: Gesture, val receivedAtMs: Long)

    private data class Sequence(
        val firstDownAt: Long,
        val maxTaps: Int,
        var downAt: Long?,
        var taps: Int = 0,
        var deadline: Long? = null,
    )

    private val sequences = mutableMapOf<Key, Sequence>()
    val nextDeadline get() = sequences.values.mapNotNull(Sequence::deadline).minOrNull()

    fun down(key: Key, atMs: Long, gestures: Set<Gesture>): List<Activation<Key>> {
        val sequence = sequences[key]
        if (sequence?.downAt != null) return emptyList()
        val previous = if (sequence != null && sequence.deadline?.let { atMs >= it } == true) {
            finish(key, sequence, tapGesture(sequence.taps))
        } else null
        val pending = sequences[key]
        if (pending != null) {
            pending.downAt = atMs
            pending.deadline = null
            return emptyList()
        }
        if (gestures.none { it != Gesture.ACTIVATE }) {
            return listOfNotNull(previous, Activation(key, Gesture.ACTIVATE, atMs))
        }
        val maxTaps = when {
            Gesture.TRIPLE_PRESS in gestures -> 3
            Gesture.DOUBLE_PRESS in gestures -> 2
            else -> 1
        }
        sequences[key] = Sequence(atMs, maxTaps, downAt = atMs)
        return listOfNotNull(previous)
    }

    fun up(key: Key, atMs: Long, canceled: Boolean = false): Activation<Key>? {
        val sequence = sequences[key] ?: return null
        val down = sequence.downAt ?: return null
        if (canceled || atMs < down) {
            sequences.remove(key)
            return null
        }
        if (atMs - down >= holdMs) return finish(key, sequence, Gesture.LONG_PRESS)
        sequence.taps++
        if (sequence.taps >= sequence.maxTaps) return finish(key, sequence, tapGesture(sequence.taps))
        sequence.downAt = null
        sequence.deadline = atMs + tapWindowMs
        return null
    }

    fun expire(nowMs: Long): List<Activation<Key>> =
        sequences.filterValues { it.deadline?.let { deadline -> nowMs >= deadline } == true }
            .map { (key, sequence) -> finish(key, sequence, tapGesture(sequence.taps)) }

    fun clear(matches: (Key) -> Boolean = { true }) {
        sequences.keys.removeAll(matches)
    }

    private fun finish(key: Key, sequence: Sequence, gesture: Gesture): Activation<Key> {
        sequences.remove(key)
        return Activation(key, gesture, sequence.firstDownAt)
    }

    private fun tapGesture(count: Int) = when (count) {
        3 -> Gesture.TRIPLE_PRESS
        2 -> Gesture.DOUBLE_PRESS
        else -> Gesture.ACTIVATE
    }
}

package app.gripbridge.remote

import android.os.SystemClock
import android.util.Log
import app.gripbridge.NativeChecks
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Observe connection reasons from the existing bond without routing any action. */
class CasioButtonProbe {
    @Test fun readConnectionReason() {
        val runner = NativeChecks.instance
        val received = CountDownLatch(runner.casioButtonCount)
        val observations = mutableListOf<String>()
        lateinit var watch: CasioWatchInput
        var listening = false
        runner.runOnMainSync {
            watch = CasioWatchInput(runner.targetContext, onButton = { button, scanNanos ->
                if (received.count > 0) {
                    val readMs = (SystemClock.elapsedRealtimeNanos() - scanNanos) / 1_000_000
                    val observation = "${button.name}, scan_to_read_ms=$readMs"
                    observations.add(observation)
                    runner.casioButtonResult = observations.joinToString(" | ")
                    Log.i("CasioButtonProbe", "Observation ${observations.size}: $observation")
                    received.countDown()
                }
            }, log = { Log.i("CasioButtonProbe", it) })
            watch.pairedWatches().singleOrNull()?.let {
                watch.start(it.address)
                listening = watch.isListening
                if (listening) Log.i("CasioButtonProbe", "Listening for a watch connection")
            }
        }
        try {
            check(listening) { "Could not start listening for one already bonded ABL-100WE watch." }
            check(received.await(60L * runner.casioButtonCount, TimeUnit.SECONDS)) {
                "Received ${runner.casioButtonCount - received.count} of ${runner.casioButtonCount} connection reasons."
            }
        } finally {
            runner.runOnMainSync { watch.stop() }
        }
    }
}

package dev.rexios.watch_connectivity_garmin

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Collects what each device answered to one message.
 *
 * Has no SDK types, so it can be unit tested.
 */
internal class SendAnswers(private val deviceIds: Set<Long>) {
    /** [failures] holds the reason for each device that did not accept. */
    class Outcome(val accepted: Boolean, val failures: Map<Long, String>)

    private val latch = CountDownLatch(deviceIds.size)
    private val answers = ConcurrentHashMap<Long, String>()

    fun accepted(deviceId: Long) = answer(deviceId, ACCEPTED)

    fun failed(deviceId: Long, reason: String) = answer(deviceId, reason)

    // The SDK can answer twice for one device, e.g. when a message is too
    // large. The second answer must not count for another device.
    private fun answer(deviceId: Long, answer: String) {
        if (answers.putIfAbsent(deviceId, answer) == null) {
            latch.countDown()
        }
    }

    /** Waits for every device. Answers that come later change nothing. */
    fun await(timeoutMillis: Long): Outcome {
        latch.await(timeoutMillis, TimeUnit.MILLISECONDS)
        val results = deviceIds.associateWith { answers[it] ?: "TIMEOUT" }
        return Outcome(
            accepted = results.containsValue(ACCEPTED),
            failures = results.filterValues { it != ACCEPTED },
        )
    }

    private companion object {
        const val ACCEPTED = "ACCEPTED"
    }
}

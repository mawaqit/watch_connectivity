package dev.rexios.watch_connectivity_garmin

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The questions "is this application installed on this device?" in flight.
 *
 * Garmin Connect's answers carry no request id, and the SDK keeps one listener
 * per device and application, so an answer goes to whoever asked last. Callers
 * therefore share a question, or let the running one end before asking again.
 *
 * [now] is in nanoseconds. Has no SDK types, so it can be unit tested.
 */
internal class AppStatusQueries(
    private val now: () -> Long,
    private val runningWaitMillis: Long = 2_000,
) {
    private data class Key(val deviceId: Long, val applicationId: String)

    private class Query(val askedAt: Long) {
        private val latch = CountDownLatch(1)
        private val status = AtomicReference<String?>()

        @Volatile
        var replacedBy: Query? = null
            private set

        // The first answer wins
        fun answer(status: String) {
            if (this.status.compareAndSet(null, status)) {
                latch.countDown()
            }
        }

        /** Ends this query. Whoever still waits for it goes on with [query]. */
        fun replaceWith(query: Query) {
            replacedBy = query
            answer(REPLACED)
        }

        /** Returns null when there was no answer in time. */
        fun await(nanos: Long): String? {
            latch.await(nanos, TimeUnit.NANOSECONDS)
            return status.get()
        }
    }

    // Answers and releases come on the main thread, so they take no lock:
    // asking holds it during a blocking call to Garmin Connect.
    private val queries = ConcurrentHashMap<Key, Query>()
    private val askLock = Any()

    /** Joins a question younger than 10 seconds, otherwise asks. */
    fun recent(
        deviceId: Long,
        applicationId: String,
        timeoutMillis: Long,
        ask: (answer: (String) -> Unit) -> Unit,
    ): String {
        val key = Key(deviceId, applicationId)
        val query = synchronized(askLock) {
            queries[key]?.takeIf { now() - it.askedAt < JOIN_NANOS } ?: start(key, ask)
        }
        return await(query, timeoutMillis)
    }

    /**
     * Joins only a question asked after [since]. An older one gets a moment to
     * end first, so that its answer is not taken for the new question's.
     */
    fun askedSince(
        since: Long,
        deviceId: Long,
        applicationId: String,
        timeoutMillis: Long,
        ask: (answer: (String) -> Unit) -> Unit,
    ): String {
        val key = Key(deviceId, applicationId)
        queries[key]?.takeIf { it.askedAt <= since }
            ?.await(TimeUnit.MILLISECONDS.toNanos(runningWaitMillis))
        val query = synchronized(askLock) {
            queries[key]?.takeIf { it.askedAt > since } ?: start(key, ask)
        }
        return await(query, timeoutMillis)
    }

    /** Answers "unknown" for [deviceId], or for every device when null. */
    fun releaseQueries(deviceId: Long? = null) {
        for ((key, query) in queries) {
            if (deviceId == null || key.deviceId == deviceId) {
                end(key, query, UNKNOWN)
            }
        }
    }

    private fun start(key: Key, ask: (answer: (String) -> Unit) -> Unit): Query {
        val query = Query(now())
        queries.put(key, query)?.replaceWith(query)
        try {
            ask { status -> end(key, query, status) }
        } catch (e: Exception) {
            // It will never be answered, so nobody may join it
            end(key, query, UNKNOWN)
            throw e
        }
        return query
    }

    private fun end(key: Key, query: Query, status: String) {
        queries.remove(key, query)
        query.answer(status)
    }

    // A timeout keeps the query, because its answer may still come
    private fun await(query: Query, timeoutMillis: Long): String {
        val deadline = now() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        var current = query
        while (true) {
            val status = current.await(deadline - now()) ?: return UNKNOWN
            if (status != REPLACED) {
                return status
            }
            current = current.replacedBy ?: return UNKNOWN
        }
    }

    private companion object {
        const val UNKNOWN = "unknown"
        const val REPLACED = "replaced"
        val JOIN_NANOS = TimeUnit.SECONDS.toNanos(10)
    }
}

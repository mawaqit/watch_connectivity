package dev.rexios.watch_connectivity_garmin

import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class AppStatusQueriesTest {
    private val clock = AtomicLong(TimeUnit.HOURS.toNanos(1))
    private val executor = Executors.newCachedThreadPool()

    /** The answer callback of every question asked, oldest first. */
    private val asked = CopyOnWriteArrayList<(String) -> Unit>()
    private var queries = AppStatusQueries(clock::get, runningWaitMillis = 5_000)

    @After
    fun tearDown() {
        executor.shutdownNow()
    }

    private fun advance(seconds: Long) = clock.addAndGet(TimeUnit.SECONDS.toNanos(seconds))

    private fun recent(device: Long = 1, timeoutMillis: Long = 5_000): Future<String> =
        executor.submit(Callable {
            queries.recent(device, "app", timeoutMillis) { asked.add(it) }
        })

    private fun askedSince(since: Long, timeoutMillis: Long = 5_000): Future<String> =
        executor.submit(Callable {
            queries.askedSince(since, 1, "app", timeoutMillis) { asked.add(it) }
        })

    private fun waitForQuestions(count: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (asked.size < count && System.nanoTime() < deadline) Thread.sleep(2)
        assertEquals("questions asked", count, asked.size)
    }

    /** Long enough for a call to reach its wait. */
    private fun settle() = Thread.sleep(100)

    private fun Future<String>.now() = get(2, TimeUnit.SECONDS)

    @Test
    fun `the first answer wins`() {
        val status = queries.recent(1, "app", 1_000) { answer ->
            answer("installed")
            answer("notInstalled")
        }
        assertEquals("installed", status)
    }

    @Test
    fun `recent joins a young question without asking again`() {
        val first = recent()
        waitForQuestions(1)
        advance(9)
        val second = recent()
        settle()
        assertEquals(1, asked.size)
        asked[0]("installed")
        assertEquals("installed", first.now())
        assertEquals("installed", second.now())
    }

    @Test
    fun `recent asks again when the question is old, and the first caller gets that answer`() {
        val first = recent(timeoutMillis = 30_000)
        waitForQuestions(1)
        advance(10)
        val second = recent()
        waitForQuestions(2)
        settle()
        asked[1]("installed")
        assertEquals("installed", second.now())
        assertEquals("installed", first.now())
    }

    @Test
    fun `other devices have their own question`() {
        val first = recent(device = 1)
        waitForQuestions(1)
        val second = recent(device = 2)
        waitForQuestions(2)
        asked[1]("notInstalled")
        assertEquals("notInstalled", second.now())
        assertFalse(first.isDone)
    }

    @Test
    fun `an old answer does not reach a newer question`() {
        val old = recent()
        waitForQuestions(1)
        advance(1)
        val newer = askedSince(clock.get())
        settle()
        assertEquals("waits for the running question", 1, asked.size)

        advance(1)
        asked[0]("notInstalled")
        assertEquals("notInstalled", old.now())
        waitForQuestions(2)
        assertFalse(newer.isDone)
        asked[0]("notInstalled")
        assertFalse(newer.isDone)
        asked[1]("installed")
        assertEquals("installed", newer.now())
    }

    @Test
    fun `an unanswered old question is replaced after the wait`() {
        queries = AppStatusQueries(clock::get, runningWaitMillis = 50)
        val old = recent()
        waitForQuestions(1)
        advance(1)
        val newer = askedSince(clock.get())
        waitForQuestions(2)
        asked[0]("notInstalled")
        settle()
        assertFalse(newer.isDone)
        asked[1]("installed")
        assertEquals("installed", newer.now())
        assertEquals("installed", old.now())
    }

    @Test
    fun `askedSince joins a question asked after its call began`() {
        val since = clock.get()
        advance(1)
        val first = recent()
        waitForQuestions(1)
        val second = askedSince(since)
        settle()
        assertEquals(1, asked.size)
        asked[0]("installed")
        assertEquals("installed", first.now())
        assertEquals("installed", second.now())
    }

    @Test
    fun `two callers waiting for an old question share the next one`() {
        val old = recent()
        waitForQuestions(1)
        advance(1)
        val callers = List(2) { askedSince(clock.get()) }
        settle()
        advance(1)
        asked[0]("notInstalled")
        old.now()
        waitForQuestions(2)
        settle()
        assertEquals(2, asked.size)
        asked[1]("installed")
        callers.forEach { assertEquals("installed", it.now()) }
    }

    @Test
    fun `a timeout is unknown and keeps the question`() {
        assertEquals("unknown", recent(timeoutMillis = 50).now())
        val joined = recent()
        settle()
        assertEquals(1, asked.size)
        asked[0]("installed")
        assertEquals("installed", joined.now())
    }

    @Test
    fun `release answers only the given device`() {
        val first = recent(device = 1)
        waitForQuestions(1)
        val second = recent(device = 2)
        waitForQuestions(2)
        queries.releaseQueries(1)
        assertEquals("unknown", first.now())
        assertFalse(second.isDone)
        queries.releaseQueries()
        assertEquals("unknown", second.now())

        recent(device = 1)
        waitForQuestions(3)
    }

    @Test
    fun `a question that can't be asked is thrown and forgotten`() {
        assertThrows(IllegalStateException::class.java) {
            queries.recent(1, "app", 1_000) { throw IllegalStateException() }
        }
        val next = recent()
        waitForQuestions(1)
        settle()
        asked[0]("installed")
        assertEquals("installed", next.now())
    }

    @Test
    fun `callers of a replaced question are released when the next can't be asked`() {
        val old = recent(timeoutMillis = 30_000)
        waitForQuestions(1)
        advance(10)
        assertThrows(IllegalStateException::class.java) {
            queries.recent(1, "app", 1_000) { throw IllegalStateException() }
        }
        assertEquals("unknown", old.now())
        assertEquals(1, asked.size)
    }
}

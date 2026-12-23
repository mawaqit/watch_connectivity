package dev.rexios.watch_connectivity_garmin

import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendAnswersTest {
    @Test
    fun `one device accepting is enough`() {
        val answers = SendAnswers(setOf(1, 2))
        answers.accepted(1)
        answers.failed(2, "FAILURE_DURING_TRANSFER")

        val outcome = answers.await(1_000)

        assertTrue(outcome.accepted)
        assertEquals(mapOf(2L to "FAILURE_DURING_TRANSFER"), outcome.failures)
    }

    @Test
    fun `it fails when no device accepted`() {
        val answers = SendAnswers(setOf(1, 2))
        answers.failed(1, "FAILURE_UNKNOWN")
        answers.failed(2, "FAILURE_DURING_TRANSFER")

        val outcome = answers.await(1_000)

        assertFalse(outcome.accepted)
        assertEquals(listOf("FAILURE_UNKNOWN", "FAILURE_DURING_TRANSFER"), outcome.failures.values.toList())
    }

    @Test
    fun `a second answer from one device does not count for another`() {
        val answers = SendAnswers(setOf(1, 2))
        answers.failed(1, "FAILURE_MESSAGE_TOO_LARGE")
        answers.accepted(1)
        thread {
            Thread.sleep(100)
            answers.accepted(2)
        }

        val outcome = answers.await(2_000)

        assertTrue(outcome.accepted)
        assertEquals(mapOf(1L to "FAILURE_MESSAGE_TOO_LARGE"), outcome.failures)
    }

    @Test
    fun `a device that never answers is a timeout`() {
        val answers = SendAnswers(setOf(1, 2))
        answers.accepted(1)
        val outcome = answers.await(50)
        assertTrue(outcome.accepted)
        assertEquals(mapOf(2L to "TIMEOUT"), outcome.failures)

        val silent = SendAnswers(setOf(1)).await(50)
        assertFalse(silent.accepted)
        assertEquals(mapOf(1L to "TIMEOUT"), silent.failures)
    }

    @Test
    fun `a late answer changes nothing`() {
        val answers = SendAnswers(setOf(1))
        val outcome = answers.await(50)
        answers.accepted(1)

        assertFalse(outcome.accepted)
        assertEquals(mapOf(1L to "TIMEOUT"), outcome.failures)
    }
}

package org.kena.app.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.kena.core.CardId
import org.kena.core.LfCard

@OptIn(ExperimentalCoroutinesApi::class)
class ScanOutputTest {
    private var now = 10_000L
    private val output = ScanOutput { now }
    private val a = LfCard.of(1, 24)
    private val b = LfCard.of(2, 24)

    @Test
    fun `the same card from one source within a second and a half is one scan`() {
        assertTrue(output.card("camera", a))
        now += 1000
        assertFalse(output.card("camera", a))
        // Still in view, so still the same scan.
        now += 1000
        assertFalse(output.card("camera", a))
        now += ScanOutput.REPEAT_MILLIS
        assertTrue(output.card("camera", a))
    }

    @Test
    fun `another card or another source is not held back`() {
        assertTrue(output.card("camera", a))
        assertTrue(output.card("camera", b))
        assertTrue(output.card("nfc", a))
        assertFalse(output.card("camera", a), "two cards in view do not take turns")
    }

    @Test
    fun `nothing is replayed to a new collector`() = runTest(UnconfinedTestDispatcher()) {
        output.card("nfc", a)
        output.problem(ScanProblem.Unreadable)
        val cards = mutableListOf<CardId>()
        val problems = mutableListOf<ScanProblem>()
        val jobs = listOf(launch { output.cards.collect { cards += it } }, launch { output.problems.collect { problems += it } })
        assertEquals(emptyList(), cards)
        assertEquals(emptyList(), problems)
        output.card("nfc", b)
        assertEquals(listOf<CardId>(b), cards)
        jobs.forEach { it.cancel() }
    }

    @Test
    fun `a slow collector gets every scan made while it was busy, up to the buffer`() = runTest {
        val slow = mutableListOf<CardId>()
        val job = launch {
            output.cards.collect {
                delay(1000)
                slow += it
            }
        }
        testScheduler.runCurrent()
        // Sending never suspends, so this loop finishes while the collector is still on the first card.
        val sent = (0 until ScanOutput.BUFFER + 10).map { LfCard.of(it.toLong(), 24) }
        sent.forEach { output.card("reader:1", it) }
        advanceUntilIdle()
        // On overflow the oldest waiting cards go.
        assertEquals<List<CardId>>(sent.takeLast(ScanOutput.BUFFER), slow)
        job.cancel()
    }
}

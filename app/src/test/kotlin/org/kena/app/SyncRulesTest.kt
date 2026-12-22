package org.kena.app

import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkInfo.State
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.kena.app.data.HUB_HAS_COPY
import org.kena.app.data.SyncState
import org.kena.app.data.Unsent
import org.kena.app.sync.SyncSchedule
import org.kena.app.sync.heldBack

class HeldBackTest {
    private fun mark(id: String, replaces: String? = null, period: Int? = 1, state: SyncState = SyncState.WAITING, refusal: String? = null) =
        Unsent(id, replaces, "learner-$id", "8a", "2027-01-20", period, state, refusal, 0, null)

    private fun submitted(id: String, replaces: String? = null, period: Int? = 1, group: String = "8a", date: String = "2027-01-20") =
        Unsent(id, replaces, null, group, date, period, SyncState.WAITING, null, 0, null)

    private fun other(id: String, replaces: String? = null, state: SyncState = SyncState.WAITING) =
        Unsent(id, replaces, "learner-$id", null, null, null, state, null, 0, null)

    @Test
    fun nothingIsHeldBackWithoutAStuckEvent() {
        assertEquals(emptySet(), heldBack(listOf(mark("a"), mark("b", replaces = "a"), submitted("s"), other("i")), emptyList()))
    }

    @Test
    fun aStuckEventHoldsBackAWholeChainOfCorrections() {
        val rows = listOf(other("a"), other("b", "a"), other("c", "b"), other("d"), other("e", "d"))
        assertEquals(setOf("a", "b", "c"), heldBack(rows, listOf("a")))
    }

    @Test
    fun aStuckMarkHoldsBackOnlyItsOwnRegister() {
        val rows = listOf(
            mark("a"), mark("b"), submitted("same"), submitted("later", replaces = "same"),
            submitted("rollCall", period = null), submitted("otherPeriod", period = 2),
            submitted("otherGroup", group = "8b"), submitted("otherDay", date = "2027-01-21"),
        )
        assertEquals(setOf("a", "same", "later"), heldBack(rows, listOf("a")))
    }

    @Test
    fun aCorrectionThatCannotGoHoldsBackTheRegisterToo() {
        // The original is not a mark of this register here; only its correction names the session.
        val rows = listOf(other("a"), mark("b", replaces = "a"), submitted("s"))
        assertEquals(setOf("a", "b", "s"), heldBack(rows, listOf("a")))
    }

    @Test
    fun aRollCallWithoutAPeriodIsARegisterToo() {
        val rows = listOf(mark("a", period = null), submitted("s", period = null), submitted("p"))
        assertEquals(setOf("a", "s"), heldBack(rows, listOf("a")))
    }

    @Test
    fun anEventSetAsideIsStuckUnlessTheHubHasACopy() {
        val aside = SyncState.SET_ASIDE
        assertEquals(setOf("a", "s"), heldBack(listOf(mark("a", state = aside), submitted("s")), emptyList()))
        // The hub leaves that learner open. A correction still has to wait for its original.
        assertEquals(
            setOf("a"),
            heldBack(listOf(mark("a", state = aside, refusal = HUB_HAS_COPY), submitted("s")), emptyList()),
        )
        assertEquals(
            setOf("a", "b", "s"),
            heldBack(listOf(mark("a", state = aside, refusal = HUB_HAS_COPY), mark("b", "a"), submitted("s")), emptyList()),
        )
    }

    @Test
    fun aStuckIncidentHoldsBackNoRegister() {
        assertEquals(setOf("i"), heldBack(listOf(other("i"), mark("a"), submitted("s")), listOf("i")))
    }
}

class SyncScheduleTest {
    private fun work(state: State, attempts: Int = 0) =
        WorkInfo(UUID.randomUUID(), state, emptySet(), Data.EMPTY, Data.EMPTY, attempts)

    private fun policy(vararg work: WorkInfo) = SyncSchedule.policy(work.toList())

    @Test
    fun aRunThatIsDueSoonIsLeftAlone() {
        assertNull(policy(work(State.ENQUEUED)))
        assertNull(policy(work(State.SUCCEEDED), work(State.ENQUEUED)))
        assertNull(policy(work(State.RUNNING), work(State.BLOCKED)))
    }

    @Test
    fun aRunWaitingAfterAFailureIsBroughtForward() {
        assertEquals(ExistingWorkPolicy.REPLACE, policy(work(State.ENQUEUED, attempts = 1)))
        assertEquals(ExistingWorkPolicy.REPLACE, policy(work(State.ENQUEUED, attempts = 4), work(State.BLOCKED)))
    }

    @Test
    fun aRunGoingOnIsFollowedByAnother() {
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, policy(work(State.RUNNING)))
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, policy(work(State.RUNNING, attempts = 2)))
    }

    @Test
    fun withNothingOpenANewRunStarts() {
        assertEquals(ExistingWorkPolicy.KEEP, policy())
        assertEquals(ExistingWorkPolicy.KEEP, policy(work(State.SUCCEEDED), work(State.CANCELLED), work(State.FAILED)))
    }

    @Test
    fun theNextTryComesFiveSecondsAfterARecordButThirtyAfterAFailure() {
        val now = 1_000_000L
        assertEquals(5, SyncSchedule.delaySeconds(null, now))
        assertEquals(30, SyncSchedule.delaySeconds(now, now))
        assertEquals(20, SyncSchedule.delaySeconds(now - 10_000, now))
        assertEquals(5, SyncSchedule.delaySeconds(now - 27_000, now))
        assertEquals(5, SyncSchedule.delaySeconds(now - 3_600_000, now))
    }
}

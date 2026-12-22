package org.kena.app.scan

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.kena.core.CardId

/**
 * The scanner's two flows. Nothing is replayed, and sending never waits: a slow collector has [BUFFER] places,
 * after which the oldest waiting item is dropped. Call from one thread.
 */
internal class ScanOutput(private val clock: () -> Long) : CardSource {
    private val cardFlow = MutableSharedFlow<CardId>(0, BUFFER, BufferOverflow.DROP_OLDEST)
    private val problemFlow = MutableSharedFlow<ScanProblem>(0, BUFFER, BufferOverflow.DROP_OLDEST)
    override val cards: Flow<CardId> = cardFlow.asSharedFlow()
    override val problems: Flow<ScanProblem> = problemFlow.asSharedFlow()

    private val seen = mutableMapOf<Pair<String, CardId>, Long>()

    /**
     * Sends a card unless [source] saw the same one less than [REPEAT_MILLIS] ago, so a card held in front of
     * a camera or reader is one scan. True if it was sent.
     */
    fun card(source: String, card: CardId): Boolean {
        val now = clock()
        seen.values.removeAll { now - it >= REPEAT_MILLIS }
        val repeat = seen.put(source to card, now) != null
        if (!repeat) cardFlow.tryEmit(card)
        return !repeat
    }

    fun problem(problem: ScanProblem) {
        problemFlow.tryEmit(problem)
    }

    companion object {
        const val REPEAT_MILLIS = 1500L
        const val BUFFER = 64
    }
}

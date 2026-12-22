package org.kena.core

sealed interface ScanResult {
    data class Found(val learner: LearnerId) : ScanResult

    /** A partial 125 kHz read fits several learners. The teacher chooses by photo; the app never guesses. */
    data class Ambiguous(val learners: Set<LearnerId>) : ScanResult

    /** The card was blocked, for example because it was lost. */
    data class Blocked(val learner: LearnerId) : ScanResult

    data object Unknown : ScanResult
}

sealed interface LinkCheck {
    data object Allowed : LinkCheck
    data object AlreadyLinked : LinkCheck

    /** Refused: this card belongs to another learner. */
    data class Taken(val learner: LearnerId) : LinkCheck

    /** Allowed after a warning: another learner's card looks the same to some readers. */
    data class LooksLike(val learners: Set<LearnerId>) : LinkCheck

    /** Refused: this chip gives a different number on every tap. */
    data object Unusable : LinkCheck
}

class CardDirectory(private val cards: Collection<LinkedCard>) {
    fun find(scanned: CardId): ScanResult {
        val possible = cards.filter { it.card.couldBe(scanned) }
        val certain = possible.filter { it.card.certainlyIs(scanned) }
        val matches = certain.ifEmpty { possible }
        val active = matches.filter { it.active }.mapTo(mutableSetOf()) { it.learner }
        // Blocked cards count here too: a short read may be someone's lost card, not the active one it resembles.
        val everyone = matches.mapTo(mutableSetOf()) { it.learner }
        return when {
            matches.isEmpty() -> ScanResult.Unknown
            certain.isEmpty() && everyone.size > 1 -> ScanResult.Ambiguous(everyone)
            active.size == 1 -> ScanResult.Found(active.single())
            active.size > 1 -> ScanResult.Ambiguous(active)
            else -> ScanResult.Blocked(matches.last().learner)
        }
    }

    fun checkLink(card: CardId, learner: LearnerId): LinkCheck {
        if (card is HfCard && card.changesEveryTap) return LinkCheck.Unusable
        val active = cards.filter { it.active }
        active.firstOrNull { it.card == card }?.let {
            return if (it.learner == learner) LinkCheck.AlreadyLinked else LinkCheck.Taken(it.learner)
        }
        val similar = active
            .filter { it.learner != learner && card is LfCard && it.card is LfCard && it.card.looksLike(card) }
            .mapTo(mutableSetOf()) { it.learner }
        return if (similar.isEmpty()) LinkCheck.Allowed else LinkCheck.LooksLike(similar)
    }

    private fun CardId.certainlyIs(other: CardId) =
        this == other && (this !is LfCard || bits == LfCard.FULL_BITS)
}

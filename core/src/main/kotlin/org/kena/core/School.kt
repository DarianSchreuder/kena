package org.kena.core

import kotlinx.serialization.Serializable

/**
 * Records the hub sends to phones. `active = false` replaces deletion, so a phone that was offline
 * still learns that a record is no longer in use.
 */
@Serializable
data class Learner(
    val id: LearnerId,
    /** Kept as text, because leading zeros matter. */
    val sasamsNumber: String,
    val surname: String,
    val firstNames: String,
    val grade: Int,
    /** Null until a photo is taken. Changes when the photo changes. */
    val photoVersion: String? = null,
    val active: Boolean = true,
)

@Serializable
enum class GroupKind { REGISTER_CLASS, SUBJECT }

@Serializable
data class Group(
    val id: GroupId,
    val name: String,
    val kind: GroupKind,
    val members: List<LearnerId>,
    val active: Boolean = true,
)

@Serializable
enum class Role {
    TEACHER, CLERK, DESIGNATED, PRINCIPAL;

    /** SA-SAMS lets only the principal or a designated person capture level 5 misconduct. */
    val mayConfirmLevel5: Boolean get() = this == PRINCIPAL || this == DESIGNATED

    val mayCorrectOthers: Boolean get() = this != TEACHER
}

@Serializable
data class Person(val id: PersonId, val name: String, val role: Role, val active: Boolean = true)

@Serializable
data class LinkedCard(val card: CardId, val learner: LearnerId, val active: Boolean = true)

@Serializable
enum class IncidentKind { MERIT, DEMERIT }

/** Copied from the school's SA-SAMS menu 1.11. */
@Serializable
data class IncidentCode(
    val code: String,
    val description: String,
    val kind: IncidentKind,
    /** 1 to 5 for misconduct, null for a merit. */
    val level: Int?,
    val points: Int,
    val active: Boolean = true,
) {
    init {
        require((kind == IncidentKind.DEMERIT) == (level != null)) { "Misconduct needs a level and a merit has none" }
        require(level == null || level in 1..5) { "Level must be 1 to 5" }
    }
}

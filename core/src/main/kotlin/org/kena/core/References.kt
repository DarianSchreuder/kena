package org.kena.core

/** Every learner this event names, in no particular order. */
fun Payload.learners(): Set<LearnerId> = when (this) {
    is Payload.Attendance -> setOf(learner)
    is Payload.Submitted -> roster.toSet()
    is Payload.Incident -> setOf(learner)
    is Payload.CardLinked -> setOf(learner)
    is Payload.GroupSaved -> members.toSet()
    is Payload.IncidentReview, is Payload.CardBlocked, is Payload.Withdrawn -> emptySet()
}

/** The group this event is about. */
fun Payload.group(): GroupId? = when (this) {
    is Payload.Attendance -> session.group
    is Payload.Submitted -> session.group
    is Payload.GroupSaved -> group
    else -> null
}

/** The same record with the IDs of another hub put in. Nothing else changes. */
fun Payload.withIds(learner: (LearnerId) -> LearnerId, group: (GroupId) -> GroupId): Payload = when (this) {
    is Payload.Attendance -> copy(session = session.copy(group = group(session.group)), learner = learner(this.learner))
    is Payload.Submitted -> copy(session = session.copy(group = group(session.group)), roster = roster.map(learner))
    is Payload.Incident -> copy(learner = learner(this.learner))
    is Payload.CardLinked -> copy(learner = learner(this.learner))
    is Payload.GroupSaved -> copy(group = group(this.group), members = members.map(learner))
    is Payload.IncidentReview, is Payload.CardBlocked, is Payload.Withdrawn -> this
}

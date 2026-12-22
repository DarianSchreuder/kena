package org.kena.app.data

import org.kena.core.CardId
import org.kena.core.Event
import org.kena.core.GroupKind
import org.kena.core.IncidentCode
import org.kena.core.IncidentKind
import org.kena.core.KenaJson
import org.kena.core.Learner
import org.kena.core.LearnerId
import org.kena.core.LinkedCard
import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.core.Role
import org.kena.core.TimedEvent

fun Learner.toRow() = LearnerRow(id.value, sasamsNumber, surname, firstNames, grade, photoVersion, active)

fun Person.toRow() = PersonRow(id.value, name, role.name, active)

/** A role this app does not know gets the fewest rights. */
fun PersonRow.toPerson() = Person(PersonId(id), name, Role.entries.find { it.name == role } ?: Role.TEACHER, active)

fun IncidentCode.toRow() = IncidentCodeRow(code, description, kind.name, level, points, active)

fun IncidentCodeRow.toCode(): IncidentCode =
    IncidentCode(code, description, IncidentKind.valueOf(kind), level, points, active)

/** Null for a card text this app cannot read. */
fun CardRow.toCard(): LinkedCard? =
    runCatching { CardId.parse(card) }.getOrNull()?.let { LinkedCard(it, LearnerId(learnerId), active) }

val GroupRow.isRegisterClass get() = kind == GroupKind.REGISTER_CLASS.name

fun EventRow.event(): Event = KenaJson.decodeFromString(json)

/** The phone's best idea of hub time, which is all it needs to order its own events. */
fun EventRow.timed(): TimedEvent = event().let { TimedEvent(it, it.phoneTimeMillis + it.clockOffsetMillis) }

package org.kena.app.data

import androidx.room.withTransaction
import org.kena.core.ChangesReply
import org.kena.core.Group
import org.kena.core.GroupKind
import org.kena.core.LinkedCard

/** Saves one page of changes and its cursor together, so an interrupted download carries on where it stopped. */
suspend fun KenaDatabase.applyPage(page: ChangesReply) = withTransaction {
    if (page.reset) clearDownloaded()
    val school = school()
    school.putLearners(page.learners.map { it.toRow() })
    page.groups.forEach { replaceGroup(it) }
    page.cards.forEach { saveCard(it) }
    school.putPeople(page.people.map { it.toRow() })
    school.putCodes(page.codes.map { it.toRow() })
    hubLink().setCursor(page.cursor)
    if (page.reset) {
        // A restored hub may have lost the copies it had of events it could not store.
        events().wakeAll()
        if (hubLink().get()?.carryOver == true) events().recallElsewhere()
    }
}

/** Clears only copies of hub records. Events, settings and photos the hub does not have yet stay. */
suspend fun KenaDatabase.clearDownloaded() = withTransaction {
    val school = school()
    school.clearLearners()
    school.clearGroups()
    school.clearAllMembers()
    school.clearCards()
    school.clearPeople()
    school.clearCodes()
    school.clearDownloadedPhotos()
}

internal suspend fun KenaDatabase.replaceGroup(group: Group) {
    val school = school()
    school.putGroup(GroupRow(group.id.value, group.name, group.kind.name, group.active))
    school.clearMembers(group.id.value)
    school.putMembers(group.members.map { GroupMemberRow(group.id.value, it.value) })
}

/** An active card has one owner, so it is taken from anyone else who seemed to have it. */
internal suspend fun KenaDatabase.saveCard(card: LinkedCard) {
    if (card.active) school().removeOtherOwners(card.card.text, card.learner.value)
    school().putCard(CardRow(card.card.text, card.learner.value, card.active))
}

/** A subject group, the only kind a phone may save. */
internal fun subjectGroup(payload: org.kena.core.Payload.GroupSaved) =
    Group(payload.group, payload.name, GroupKind.SUBJECT, payload.members)

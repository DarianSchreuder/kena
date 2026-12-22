package org.kena.hub.web

import kotlinx.html.h2
import kotlinx.html.h3
import kotlinx.html.hiddenInput
import kotlinx.html.button
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.td
import kotlinx.html.ul
import org.kena.core.CarriedKind
import org.kena.core.DeviceId
import org.kena.core.PersonId
import org.kena.hub.data.CarriedChoice
import org.kena.hub.data.CarriedMatch
import org.kena.hub.packs.bySurname
import org.kena.hub.packs.listName

private const val NOT_HERE = "not-here"

private fun CarriedKind.words() = when (this) {
    CarriedKind.PERSON -> "Person"
    CarriedKind.LEARNER -> "Learner"
    CarriedKind.REGISTER_CLASS -> "Register class"
    CarriedKind.SUBJECT_GROUP -> "Group"
}

private fun CarriedMatch.words() =
    name.ifEmpty { "Name not known (ID $oldId)" } + number?.let { " ($it)" }.orEmpty()

internal val carriedRoutes = listOf(
    get("/carried", Access.ADMIN) {
        val people = data.people().associateBy { it.id }
        val phones = data.carriedRecords()
        val learners = data.learners().sortedWith(bySurname)
        val groups = data.groups().sortedBy { it.name }
        val here = learners.associate { it.id.value to "${it.listName} (${it.sasamsNumber})" } +
            groups.associate { it.id.value to it.name }
        session()
        Reply.Page("Records from a lost hub") {
            p {
                +"Phones that were used with a hub that is gone hand over their records here. They count only once you "
                +"accept them. Import the learners first, so that the hub can recognise them."
            }
            if (phones.isEmpty()) p { +"No records have been handed over." }
            phones.forEach { phone ->
                val owner = people[phone.person]?.name ?: "Unknown person"
                h2 { +"$owner's phone" }
                phone.records.forEach { records ->
                    val made = records.oldName.ifEmpty { "someone whose name the phone does not know" }
                    val waiting = records.total - records.accepted
                    h3 { +"Made by $made" }
                    p {
                        +"${records.total} records from ${time(records.firstMillis)} to ${time(records.lastMillis)}. "
                        +"${records.accepted} accepted, $waiting waiting."
                    }
                    if (records.notes.isNotEmpty()) {
                        ul { records.notes.forEach { (note, count) -> li { +"$count left behind: $note" } } }
                    }
                    if (waiting > 0) {
                        val same = records.oldName.trim().equals(owner.trim(), ignoreCase = true)
                        if (!same) {
                            warning(
                                "The phone says $made made these, but it is paired for $owner here. If they are two " +
                                    "people, do not accept. Pair the phone for the person who made them instead, with the " +
                                    "lost hub box ticked.",
                            )
                        }
                        post("/carried/accept", classes = "row") {
                            hiddenInput(name = "device") { value = phone.device.value }
                            hiddenInput(name = "person") { value = records.oldPerson.value }
                            if (!same) checkbox("same", "I have checked that $made and $owner are the same person", checked = false)
                            button { +"Accept as $owner's records" }
                        }
                    }
                }
                val (known, open) = phone.names.partition { it.newId != null }
                h3 { +"Not recognised" }
                listing(listOf("What", "On the lost hub", "On this hub"), open, "Everything was recognised.") { name ->
                    cell(name.kind.words())
                    cell(name.words())
                    td {
                        val options = if (name.kind == CarriedKind.LEARNER) {
                            learners.map { it.id.value to here.getValue(it.id.value) }
                        } else {
                            groups.map { it.id.value to it.name }
                        }
                        post("/carried/match", classes = "row") {
                            hiddenInput(name = "device") { value = phone.device.value }
                            hiddenInput(name = "kind") { value = name.kind.name }
                            hiddenInput(name = "old") { value = name.oldId }
                            choice(
                                "new", "Choose",
                                listOf("" to "Leave its records waiting", NOT_HERE to "Not on this hub: keep it as unknown") + options,
                            )
                            button { +"Save" }
                        }
                    }
                }
                h3 { +"Recognised" }
                listing(listOf("What", "On the lost hub", "On this hub", ""), known, "Nothing yet.") { name ->
                    cell(name.kind.words())
                    cell(name.words())
                    cell(
                        here[name.newId]
                            ?: if (name.chosen) "Kept as unknown" else "Comes with these records",
                    )
                    td {
                        if (name.chosen) {
                            action(
                                "/carried/match", "Undo", "device" to phone.device.value, "kind" to name.kind.name,
                                "old" to name.oldId, "new" to "",
                            )
                        }
                    }
                }
            }
        }
    },

    post("/carried/match", Access.ADMIN) {
        val kind = CarriedKind.entries.firstOrNull { it.name == form["kind"] } ?: refuse("There is no such record.")
        val choice = when (val new = form["new"]) {
            "" -> null
            NOT_HERE -> CarriedChoice.NotHere
            else -> CarriedChoice.Is(new)
        }
        data.matchCarried(DeviceId(form["device"]), kind, form["old"], choice)
        redirect("/carried", "Saved. It applies to records you accept from now on.")
    },

    post("/carried/accept", Access.ADMIN) {
        val device = DeviceId(form["device"])
        val phone = data.carriedRecords().firstOrNull { it.device == device } ?: refuse("There is no such phone.")
        val records = phone.records.firstOrNull { it.oldPerson.value == form["person"] } ?: refuse("There are no such records.")
        val owner = data.people().firstOrNull { it.id == phone.person }?.name.orEmpty()
        if (!records.oldName.trim().equals(owner.trim(), ignoreCase = true) && form["same"] != "yes") {
            refuse("The names differ. Check that it is the same person, tick the box and try again.")
        }
        val count = data.acceptCarried(device, PersonId(form["person"]), checkNotNull(user).login.username)
        val left = records.total - records.accepted - count
        redirect("/carried", "$count records accepted." + if (left > 0) " $left are still waiting: see why below." else "")
    },
)

package org.kena.hub.web

import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.h2
import kotlinx.html.hiddenInput
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.ul
import org.kena.core.AttendanceStatus
import org.kena.core.GroupId
import org.kena.core.LearnerId
import org.kena.core.Payload
import org.kena.core.SessionKey
import org.kena.core.current
import org.kena.hub.packs.listName
import org.kena.hub.packs.registerClasses

private const val MAX_CONFLICTS_SHOWN = 100

private fun AttendanceStatus.words() = name.lowercase().replaceFirstChar(Char::uppercase)

internal val registerRoutes = listOf(
    get("/registers", Access.OFFICE) {
        val date = date(query("date"))
        val names = data.people().associate { it.id to it.name }
        val groups = data.groups()
        val groupById = groups.associateBy { it.id }
        val sessions = bySession(data.registerEvents(date, date)).mapValues { it.value.current() }
        fun submission(session: SessionKey) = sessions[session].orEmpty().lastOrNull { it.event.payload is Payload.Submitted }
        fun markers(session: SessionKey) = sessions[session].orEmpty()
            .filter { it.event.payload is Payload.Attendance }
            .map { names[it.event.person] ?: "Unknown" }
        val classes = registerClasses(groups, data.learners()).filter { it.active && it.members.isNotEmpty() }
        val periods = sessions.keys
            .filter { !it.isRollCall && submission(it) == null && markers(it).isNotEmpty() }
            .sortedWith(compareBy({ groupById[it.group]?.name }, { it.period }))
        Reply.Page("Registers for ${date.words()}") {
            form(action = "/registers", classes = "row") {
                field("date", "Date", date.toString(), InputType.date)
                button { +"Show" }
            }
            h2 { +"Morning roll call" }
            listing(listOf("Class", "State", "By"), classes, "No register classes yet.") { group ->
                val session = SessionKey(group.id, date)
                val submitted = submission(session)
                val markers = markers(session)
                cell(group.name)
                when {
                    submitted != null -> {
                        cell("Submitted ${time(submitted.hubTimeMillis)}")
                        cell(names[submitted.event.person] ?: "Unknown")
                    }
                    markers.isNotEmpty() -> {
                        cell("Not submitted: ${markers.size} marks")
                        cell(markers.distinct().joinToString())
                    }
                    else -> {
                        cell("Not started")
                        cell("")
                    }
                }
            }
            h2 { +"Period registers with marks but not submitted" }
            listing(listOf("Group", "Period", "Marks", "By"), periods, "None.") {
                cell(groupById[it.group]?.name ?: "Unknown group")
                cell(it.period.toString())
                cell(markers(it).size.toString())
                cell(markers(it).distinct().joinToString())
            }
        }
    },

    get("/conflicts", Access.OFFICE) {
        val people = data.people().associateBy { it.id }
        val learners = data.learners().associateBy { it.id }
        val conflicts = conflicts()
        session()
        Reply.Page("Conflicts") {
            p { +"Teachers recorded different marks. Find out what happened, then record it here." }
            if (conflicts.isEmpty()) p { +"No conflicts." }
            conflicts.take(MAX_CONFLICTS_SHOWN).forEach { conflict ->
                val session = conflict.session
                val which = if (session.isRollCall) "roll call" else "period ${session.period}"
                div("box") {
                    h2 {
                        +"${learners[conflict.learner]?.listName ?: "Unknown learner"}: "
                        +"${conflict.group?.name ?: "unknown group"} $which, ${session.date.words()}"
                    }
                    ul {
                        conflict.marks.forEach { timed ->
                            val mark = timed.event.payload as Payload.Attendance
                            li {
                                +"${people[timed.event.person]?.name ?: "Unknown"} marked ${mark.status.words()}"
                                mark.reason?.let { +" ($it)" }
                                +" on ${time(timed.hubTimeMillis)}"
                                if (timed.timeUncertain) +" (the phone's clock was changed, so this time may be wrong)"
                            }
                        }
                    }
                    post("/conflicts/settle", classes = "row") {
                        hiddenInput(name = "group") { value = session.group.value }
                        hiddenInput(name = "date") { value = session.date.toString() }
                        hiddenInput(name = "period") { value = session.period?.toString().orEmpty() }
                        hiddenInput(name = "learner") { value = conflict.learner.value }
                        choice("status", "What happened", AttendanceStatus.entries.map { it.name to it.words() })
                        field("reason", "Reason (optional)", required = false)
                        button { +"Record" }
                    }
                }
            }
            if (conflicts.size > MAX_CONFLICTS_SHOWN) p("quiet") { +"Showing the oldest $MAX_CONFLICTS_SHOWN." }
        }
    },

    post("/conflicts/settle", Access.OFFICE) {
        val by = me()
        val period = form["period"].takeIf { it.isNotEmpty() }
            ?.let { it.toIntOrNull()?.takeIf { p -> p in 1..12 } ?: refuse("That period is not right.") }
        val session = SessionKey(GroupId(form["group"]), date(form["date"]), period)
        val status = AttendanceStatus.entries.firstOrNull { it.name == form["status"] } ?: refuse("Choose what happened.")
        val reason = form["reason"].trim().take(200).ifEmpty { null }
        settle(by, Payload.Attendance(session, LearnerId(form["learner"]), status, reason))
        redirect("/conflicts", "Recorded.")
    },
)

package org.kena.hub.web

import kotlinx.html.details
import kotlinx.html.h2
import kotlinx.html.li
import kotlinx.html.summary
import kotlinx.html.td
import kotlinx.html.ul
import org.kena.core.Group
import org.kena.core.GroupId
import org.kena.core.GroupKind
import org.kena.hub.packs.bySurname
import org.kena.hub.packs.listName
import org.kena.hub.packs.registerClasses

internal val groupRoutes = listOf(
    get("/groups", Access.OFFICE) {
        val learners = data.learners()
        val byId = learners.associateBy { it.id }
        val groups = data.groups()
        val classes = registerClasses(groups, learners)
        val subjects = groups.filter { it.kind == GroupKind.SUBJECT }.sortedBy { it.name }
        session()
        Reply.Page("Groups") {
            fun list(heading: String, list: List<Group>, canChange: Boolean) {
                h2 { +heading }
                listing(listOf("Group", "Learners", "State", ""), list) { group ->
                    cell(group.name)
                    td {
                        details {
                            summary { +"${group.members.size}" }
                            ul { group.members.mapNotNull(byId::get).sortedWith(bySurname).forEach { li { +it.listName } } }
                        }
                    }
                    cell(if (group.active) "In use" else "Not in use")
                    td {
                        if (canChange) {
                            action(
                                "/groups/active", if (group.active) "Stop using" else "Use again",
                                "group" to group.id.value, "active" to (!group.active).toString(),
                            )
                        }
                    }
                }
            }
            list("Register classes (from the import)", classes, canChange = false)
            list("Subject groups", subjects, canChange = true)
        }
    },

    post("/groups/active", Access.OFFICE) {
        val id = GroupId(form["group"])
        if (data.groups().none { it.id == id && it.kind == GroupKind.SUBJECT }) refuse("There is no such subject group.")
        data.setGroupActive(id, form["active"] == "true")
        redirect("/groups", "Saved.")
    },
)

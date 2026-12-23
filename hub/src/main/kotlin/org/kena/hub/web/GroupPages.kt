package org.kena.hub.web

import kotlinx.html.*
import org.kena.core.Group
import org.kena.core.GroupId
import org.kena.core.GroupKind
import org.kena.hub.packs.bySurname
import org.kena.hub.packs.listName
import org.kena.hub.packs.registerClasses

private val NUMBER = Regex("""\d+""")

internal val groupRoutes = listOf(
    get("/groups", Access.OFFICE) {
        val learners = data.learners()
        val byId = learners.associateBy { it.id }
        val groups = data.groups()
        val classes = registerClasses(groups, learners)
        val subjects = groups.filter { it.kind == GroupKind.SUBJECT }.sortedWith(compareBy({ g -> NUMBER.find(g.name)?.value?.toIntOrNull() ?: 99 }, { g -> g.name }))
        session()
        Reply.Page("Groups") {
            fun list(heading: String, list: List<Group>, canChange: Boolean) {
                h2 { +heading }
                listing(listOf("Group", "Learners", "State", ""), list, look = "tiles cards") { group ->
                    cell(group.name)
                    td {
                        popup("group-${groups.indexOf(group)}", "${group.members.size} learners", group.name, "link") {
                            ol { group.members.mapNotNull(byId::get).sortedWith(bySurname).forEach { li { +it.listName } } }
                        }
                    }
                    td { if (!group.active) pill("Not in use", Tone.QUIET) }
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
            list("Subject groups, made by teachers", subjects, canChange = true)
            list("Register classes, from the import", classes, canChange = false)
        }
    },

    post("/groups/active", Access.OFFICE) {
        val id = GroupId(form["group"])
        if (data.groups().none { it.id == id && it.kind == GroupKind.SUBJECT }) refuse("There is no such subject group.")
        data.setGroupActive(id, form["active"] == "true")
        redirect("/groups", "Saved.")
    },
)

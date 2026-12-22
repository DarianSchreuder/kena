package org.kena.hub.web

import java.util.UUID
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.details
import kotlinx.html.h2
import kotlinx.html.hiddenInput
import kotlinx.html.p
import kotlinx.html.summary
import kotlinx.html.td
import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.core.Role
import org.kena.hub.data.HubLogin

internal fun Role.words() = when (this) {
    Role.TEACHER -> "Teacher"
    Role.CLERK -> "Clerk"
    Role.DESIGNATED -> "Designated person"
    Role.PRINCIPAL -> "Principal"
}

/** Someone must always be able to sign in and manage the hub. */
private fun keepsAnAdmin(logins: List<HubLogin>, people: List<Person>) {
    val active = people.filter { it.active }.mapTo(mutableSetOf()) { it.id }
    if (logins.none { it.isAdmin && (it.person == null || it.person in active) }) {
        refuse("This would leave the hub without an administrator who can sign in.")
    }
}

private fun Context.personForm(on: FlowContent, person: Person?) = with(on) {
    post("/people/save", classes = "row") {
        if (person != null) {
            hiddenInput(name = "id") { value = person.id.value }
        }
        field("name", "Name", person?.name.orEmpty())
        choice("role", "Role", Role.entries.map { it.name to it.words() }, person?.role?.name.orEmpty())
        checkbox("active", "At the school", person?.active ?: true)
        button { +if (person == null) "Add person" else "Save" }
    }
}

internal val peopleRoutes = listOf(
    get("/people", Access.ADMIN) {
        val people = data.people().sortedWith(compareBy<Person> { !it.active }.thenBy { it.name })
        val names = people.associate { it.id to it.name }
        val logins = data.logins().sortedBy { it.username }
        session()
        Reply.Page("People and logins") {
            h2 { +"People" }
            listing(listOf("Name", "Role", "State", ""), people, "Nobody yet.") { person ->
                cell(person.name)
                cell(person.role.words())
                cell(if (person.active) "At the school" else "Left")
                td {
                    details {
                        summary { +"Change" }
                        personForm(this, person)
                    }
                }
            }
            h2 { +"Add a person" }
            personForm(this, null)

            h2 { +"Logins for these pages" }
            listing(listOf("User name", "Person", "Administrator", ""), logins) { login ->
                cell(login.username)
                cell(login.person?.let(names::get) ?: "Not linked")
                cell(if (login.isAdmin) "Yes" else "No")
                td { action("/logins/delete", "Delete", "username" to login.username) }
            }
            h2 { +"Add or change a login" }
            p("quiet") {
                +"Giving an existing user name replaces that login, password and all. Teachers need none: they use the phone app."
            }
            post("/logins/save", classes = "stack") {
                field("username", "User name")
                field("password", "Password (at least $MIN_PASSWORD_LENGTH characters)", type = InputType.password)
                choice(
                    "person", "Person",
                    listOf("" to "Not linked") + people.filter { it.active }.map { it.id.value to "${it.name} (${it.role.words()})" },
                )
                checkbox("admin", "Administrator", checked = false)
                button { +"Save login" }
            }
        }
    },

    post("/people/save", Access.ADMIN) {
        val people = data.people()
        val id = form["id"]
        if (id.isNotEmpty() && people.none { it.id.value == id }) refuse("There is no such person.")
        val person = Person(
            PersonId(id.ifEmpty { UUID.randomUUID().toString() }),
            checkName(form["name"]),
            Role.entries.firstOrNull { it.name == form["role"] } ?: refuse("Choose a role."),
            active = form["active"] == "yes",
        )
        keepsAnAdmin(data.logins(), people.filter { it.id != person.id } + person)
        data.savePerson(person)
        redirect("/people", "Saved.")
    },

    post("/logins/save", Access.ADMIN) {
        val username = form["username"].trim()
        val password = form["password"]
        checkNewLogin(username, password)
        val people = data.people()
        val person = form["person"].takeIf { it.isNotEmpty() }?.let { chosen ->
            people.firstOrNull { it.id.value == chosen && it.active }?.id ?: refuse("Choose a person who is at the school.")
        }
        val login = HubLogin(username, person, isAdmin = form["admin"] == "yes")
        keepsAnAdmin(data.logins().filter { !it.username.equals(username, ignoreCase = true) } + login, people)
        data.saveLogin(login, password)
        sessions.endAllFor(username)
        redirect("/people", "Login saved.")
    },

    post("/logins/delete", Access.ADMIN) {
        val username = form["username"]
        val logins = data.logins()
        if (logins.none { it.username == username }) refuse("There is no such login.")
        keepsAnAdmin(logins.filter { it.username != username }, data.people())
        data.deleteLogin(username)
        sessions.endAllFor(username)
        redirect("/people", "Login deleted.")
    },
)

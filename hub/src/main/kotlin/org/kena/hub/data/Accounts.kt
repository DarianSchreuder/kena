package org.kena.hub.data

import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.core.Role

/** People and the logins for the hub's web pages. */
internal class Accounts(private val db: Db, private val passwords: Passwords) {
    fun hasLogins(): Boolean = db.exists("SELECT 1 FROM hub_login")

    fun logins(): List<HubLogin> = db.query("SELECT username, person_id, is_admin FROM hub_login ORDER BY username") {
        HubLogin(it.getString(1), it.getString(2)?.let(::PersonId), it.getBoolean(3))
    }

    fun checkLogin(username: String, password: String): HubLogin? {
        val found = db.read {
            db.first(
                "SELECT username, person_id, is_admin, password_hash, coalesce(active, 1) FROM hub_login " +
                    "LEFT JOIN person ON person.id = person_id WHERE username = ?",
                username.trim(),
            ) {
                val login = HubLogin(it.getString(1), it.getString(2)?.let(::PersonId), it.getBoolean(3))
                Triple(login, it.getString(4), it.getBoolean(5))
            }
        }
        // Hashed outside the database lock: it is slow on purpose.
        val right = password.length <= MAX_PASSWORD && passwords.matches(password, found?.second ?: passwords.dummy)
        return found?.takeIf { right && it.third }?.first
    }

    fun saveLogin(login: HubLogin, password: String) {
        val username = login.username.trim()
        if (username.isEmpty() || username.length > 60) throw HubDataException("Choose a user name of 1 to 60 characters.")
        if (password.length < MIN_PASSWORD) throw HubDataException("The password needs at least $MIN_PASSWORD characters.")
        if (password.length > MAX_PASSWORD) throw HubDataException("The password is too long.")
        val hash = passwords.hash(password)
        db.write {
            login.person?.let { requirePerson(it) }
            db.update(
                "INSERT INTO hub_login VALUES (?, ?, ?, ?) ON CONFLICT (username) DO UPDATE SET " +
                    "username = excluded.username, person_id = excluded.person_id, is_admin = excluded.is_admin, " +
                    "password_hash = excluded.password_hash",
                username, login.person?.value, login.isAdmin, hash,
            )
            requireAnAdmin()
        }
    }

    fun deleteLogin(username: String): Unit = db.write {
        db.update("DELETE FROM hub_login WHERE username = ?", username.trim())
        requireAnAdmin()
    }

    fun people(after: Long = -1, upTo: Long = Long.MAX_VALUE): List<Person> = db.query(
        "SELECT id, name, role, active FROM person WHERE changed_at > ? AND changed_at <= ? ORDER BY name, id",
        after, upTo,
    ) {
        Person(PersonId(it.getString(1)), it.getString(2), Role.valueOf(it.getString(3)), it.getBoolean(4))
    }

    fun person(id: PersonId): Person? = db.first("SELECT name, role, active FROM person WHERE id = ?", id.value) {
        Person(id, it.getString(1), Role.valueOf(it.getString(2)), it.getBoolean(3))
    }

    fun requirePerson(id: PersonId): Person = person(id) ?: throw HubDataException("That person is not on the hub.")

    fun requireActivePerson(id: PersonId): Person =
        requirePerson(id).takeIf { it.active } ?: throw HubDataException("That person is no longer active.")

    fun savePerson(person: Person): Unit = db.write {
        if (person.id.value.isBlank() || person.name.isBlank()) throw HubDataException("A person needs a name.")
        val hadAdmin = hasAdmin()
        db.update(
            "INSERT INTO person VALUES (?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET name = excluded.name, " +
                "role = excluded.role, active = excluded.active, changed_at = excluded.changed_at",
            person.id.value, person.name.trim(), person.role.name, person.active, db.nextChange(),
        )
        // People can be added before the first login exists.
        if (hadAdmin) requireAnAdmin()
    }

    private fun hasAdmin(): Boolean = db.exists(
        "SELECT 1 FROM hub_login LEFT JOIN person ON person.id = person_id WHERE is_admin = 1 AND coalesce(active, 1) = 1",
    )

    private fun requireAnAdmin() {
        if (!hasAdmin()) throw HubDataException("The hub must keep at least one administrator who can log in.")
    }

    private companion object {
        const val MIN_PASSWORD = 8
        const val MAX_PASSWORD = 200
    }
}

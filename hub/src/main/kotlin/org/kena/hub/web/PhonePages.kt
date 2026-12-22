package org.kena.hub.web

import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.h2
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.td
import kotlinx.html.ul
import kotlinx.serialization.encodeToString
import org.kena.core.DeviceId
import org.kena.core.KenaJson

internal val phoneRoutes = listOf(
    get("/phones", Access.ADMIN) {
        val people = data.people()
        val names = people.associate { it.id to it.name }
        val phones = data.phones().sortedWith(compareBy({ it.revoked }, { names[it.person] }))
        val addresses = data.hubAddresses()
        session()
        Reply.Page("Phones") {
            h2 { +"Pair a phone" }
            post("/phones/invite", classes = "row") {
                choice(
                    "person", "Whose phone is it?",
                    people.filter { it.active }.sortedBy { it.name }.map { it.id.value to "${it.name} (${it.role.words()})" },
                )
                checkbox("carry", "The hub it was used with is lost: take over its records", checked = false)
                button { +"Show pairing code" }
            }
            p("quiet") {
                +"Tick the box only if that hub is gone and there is no backup to restore, and only for the person who "
                +"used the phone. The records wait under "
                a(href = "/carried") { +"Lost hub" }
                +" until you accept them."
            }

            val held = phones.filter { it.held && !it.revoked }
            if (held.isNotEmpty()) {
                h2 { +"Confirm after the restore" }
                warning(
                    "This hub was restored from a backup, so it does not know which phones were revoked after that " +
                        "backup was made. Confirm only phones you know are still with their owner. Revoke every phone " +
                        "that was lost, stolen or handed in. Until then each phone keeps its records and waits.",
                )
                p("quiet") { +"Also check People and logins: changes made after the backup are gone as well." }
                listing(listOf("Person", "Phone", "Paired", "Last seen before the restore", "", ""), held) { phone ->
                    cell(names[phone.person] ?: "Unknown person")
                    cell(phone.name)
                    cell(time(phone.pairedAtMillis))
                    cell(phone.lastSeenMillis?.let(::time) ?: "Never")
                    td { action("/phones/confirm", "Confirm", "device" to phone.id.value) }
                    td { action("/phones/revoke", "Revoke", "device" to phone.id.value) }
                }
            }

            h2 { +"Paired phones" }
            listing(listOf("Person", "Phone", "Paired", "Last seen", "State", ""), phones, "No phones yet.") { phone ->
                cell(names[phone.person] ?: "Unknown person")
                cell(phone.name)
                cell(time(phone.pairedAtMillis))
                cell(phone.lastSeenMillis?.let(::time) ?: "Never")
                cell(
                    when {
                        phone.revoked -> "Revoked"
                        phone.held -> "Waiting to be confirmed"
                        phone.elsewhere > 0 && !phone.mayCarry ->
                            "In use. Holds ${phone.elsewhere} records made for another hub"
                        else -> "In use"
                    },
                )
                td { if (!phone.revoked) action("/phones/revoke", "Revoke", "device" to phone.id.value) }
            }

            h2 { +"Hub address" }
            p { +"Phones are told this address when they pair: ${addresses.firstOrNull() ?: "none found"}" }
            if (addresses.size > 1) p("quiet") { +"Other addresses of this PC: ${addresses.drop(1).joinToString()}" }
            post("/phones/address", classes = "row") {
                field("url", "Address, such as https://192.168.1.10:8443 (empty to let the hub guess)", type = InputType.text, required = false)
                button { +"Save address" }
            }
        }
    },

    post("/phones/invite", Access.ADMIN) {
        val person = data.people().firstOrNull { it.id.value == form["person"] && it.active } ?: refuse("Choose a person.")
        val invite = data.invite(person.id, carryOver = form["carry"] == "yes")
        Reply.Page("Pair ${person.name}'s phone") {
            p { +"Open Kena on the phone and scan this code. It works once, for 10 minutes." }
            div("invite") { qrCode(KenaJson.encodeToString(invite)) }
            p { +"If the camera does not work, type these on the phone instead:" }
            ul {
                li { +"Hub address: ${invite.url}" }
                li { +"Fingerprint: ${invite.pin}" }
                li { +"Pairing code: ${invite.code}" }
            }
            p { a(href = "/phones") { +"Done" } }
        }
    },

    post("/phones/revoke", Access.ADMIN) {
        val device = DeviceId(form["device"])
        if (data.phones().none { it.id == device }) refuse("There is no such phone.")
        data.revokePhone(device)
        redirect("/phones", "Revoked. The phone can no longer send or receive.")
    },

    post("/phones/confirm", Access.ADMIN) {
        val device = DeviceId(form["device"])
        if (data.phones().none { it.id == device && !it.revoked }) refuse("There is no such phone.")
        data.confirmPhone(device)
        redirect("/phones", "Confirmed. The phone carries on by itself.")
    },

    post("/phones/address", Access.ADMIN) {
        val url = form["url"].trim().trimEnd('/')
        if (url.isNotEmpty() && !HUB_URL.matches(url)) refuse("Write the address like https://192.168.1.10:8443")
        data.setHubAddress(url.ifEmpty { null })
        redirect("/phones", "Saved.")
    },
)

private val HUB_URL = Regex("""https://(\[[0-9a-fA-F:]+]|[A-Za-z0-9.\-]+)(:\d{1,5})?""")

package org.kena.hub.web

import kotlinx.html.*
import kotlinx.serialization.encodeToString
import org.kena.core.DeviceId
import org.kena.core.KenaJson
import org.kena.hub.data.Phone

private fun Context.revokeButton(on: FlowContent, id: String, phone: Phone) = with(on) {
    careful(
        id, "/phones/revoke", "Revoke", "Revoke this phone?",
        "Do this when a phone is lost, stolen or handed in. It can no longer send or receive, and has to be paired again to be used.",
        "device" to phone.id.value,
    )
}

internal val phoneRoutes = listOf(
    get("/phones", Access.ADMIN) {
        val people = data.people()
        val names = people.associate { it.id to it.name }
        val phones = data.phones().sortedWith(compareBy({ it.revoked }, { names[it.person] }))
        val addresses = data.hubAddresses()
        session()
        Reply.Page("Phones") {
            div("bar") {
                popup("pair", "Pair a phone", "Pair a phone", "main", Icon.ADD) {
                    post("/phones/invite", classes = "stack") {
                        choice(
                            "person", "Whose phone is it?",
                            people.filter { it.active }.sortedBy { it.name }.map { it.id.value to "${it.name} (${it.role.words()})" },
                        )
                        details {
                            summary { +"The hub it was used with is lost" }
                            p("quiet") {
                                +"Tick this only if that hub is gone and there is no backup to restore, and only for the person who "
                                +"used the phone. The records wait under Lost hub until you accept them."
                            }
                            checkbox("carry", "Take over its records", checked = false)
                        }
                        button { +"Show pairing code" }
                    }
                }
                span("end quiet") { +"Hub address: ${addresses.firstOrNull() ?: "none found"}" }
                popup("address", "Change", "Hub address") {
                    p { +"Phones are told this address when they pair. Leave it empty to let the hub guess." }
                    if (addresses.size > 1) p("quiet") { +"Other addresses of this PC: ${addresses.drop(1).joinToString()}" }
                    post("/phones/address", classes = "stack") {
                        field("url", "Address, such as https://192.168.1.10:8443", type = InputType.text, required = false)
                        button { +"Save address" }
                    }
                }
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
                    td { action("/phones/confirm", "Confirm", "device" to phone.id.value, style = "good") }
                    td { revokeButton(this, "held-${phones.indexOf(phone)}", phone) }
                }
            }

            if (held.isNotEmpty()) h2 { +"All phones" }
            listing(listOf("Person", "Phone", "Paired", "Last seen", "State", ""), phones, "No phones yet.") { phone ->
                cell(names[phone.person] ?: "Unknown person")
                cell(phone.name)
                cell(time(phone.pairedAtMillis))
                cell(phone.lastSeenMillis?.let(::time) ?: "Never")
                when {
                    phone.revoked -> pillCell("Revoked", Tone.QUIET)
                    phone.held -> pillCell("Waiting to be confirmed", Tone.WAIT)
                    phone.elsewhere > 0 && !phone.mayCarry ->
                        pillCell("In use. Holds ${phone.elsewhere} records made for another hub", Tone.WAIT)
                    else -> pillCell("In use", Tone.GOOD)
                }
                td { if (!phone.revoked) revokeButton(this, "revoke-${phones.indexOf(phone)}", phone) }
            }
        }
    },

    post("/phones/invite", Access.ADMIN) {
        val person = data.people().firstOrNull { it.id.value == form["person"] && it.active } ?: refuse("Choose a person.")
        val invite = data.invite(person.id, carryOver = form["carry"] == "yes")
        Reply.Page("Pair ${person.name}'s phone") {
            div("box invite") {
                qrCode(KenaJson.encodeToString(invite))
                div("facts-side") {
                    h2 { +"Open Kena on the phone and scan this code" }
                    p { +"It works once, for 10 minutes." }
                    details {
                        summary { +"The camera does not work" }
                        p { +"Type these on the phone instead:" }
                        dl("facts") {
                            dt { +"Hub address" }
                            dd { +invite.url }
                            dt { +"Fingerprint" }
                            dd { +invite.pin }
                            dt { +"Pairing code" }
                            dd { +invite.code }
                        }
                    }
                }
            }
            p { a(href = "/phones", classes = "button main") { +"Done" } }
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

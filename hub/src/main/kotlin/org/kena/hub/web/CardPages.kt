package org.kena.hub.web

import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import kotlinx.html.*
import org.kena.core.GroupId
import org.kena.core.Learner
import org.kena.core.LearnerId
import org.kena.core.Payload
import org.kena.core.QrCard
import org.kena.hub.packs.bySurname
import org.kena.hub.packs.classNames
import org.kena.hub.packs.registerClasses

internal const val CARDS_PER_SHEET = 10

private fun Context.activeQrCards(): Map<LearnerId, QrCard> = data.cards()
    .filter { it.active }
    .mapNotNull { linked -> (linked.card as? QrCard)?.let { linked.learner to it } }
    .toMap()

private fun Context.classMembers(group: String): List<Learner> {
    val found = data.groups().firstOrNull { it.id == GroupId(group) }
        ?: refuse("There is no such class.", HttpStatusCode.NotFound)
    val members = found.members.toSet()
    return data.learners().filter { it.id in members && it.active }
}

private fun Context.made(count: Int) = if (count == 0) "No new cards were needed." else "$count new cards made."

internal val cardRoutes = listOf(
    get("/cards", Access.OFFICE) {
        val learners = data.learners()
        val active = learners.filter { it.active }.mapTo(mutableSetOf()) { it.id }
        val have = activeQrCards().keys
        val classes = registerClasses(data.groups(), learners).filter { it.active }
        session()
        Reply.Page("Cards") {
            p("quiet") { +"Make cards for a class, then print its sheet. Single cards are on each learner's page." }
            listing(listOf("Class", "Learners", "Without a card", "", ""), classes, "Import learners first.", "tiles cards") { group ->
                val members = group.members.filter { it in active }
                val without = members.count { it !in have }
                cell(group.name)
                cell("${members.size} learners")
                pillCell(if (without == 0) "All made" else "$without to make", if (without == 0) Tone.GOOD else Tone.WAIT)
                td { if (without > 0) action("/cards/issue", "Make cards", "group" to group.id.value, style = "main") }
                td {
                    if (without < members.size) {
                        a(href = "/cards/print?group=${group.id.value.encodeURLParameter()}", classes = "button") {
                            icon(Icon.PRINT)
                            +"Print sheet"
                        }
                    }
                }
            }
        }
    },

    post("/cards/issue", Access.OFFICE) {
        val by = me()
        val group = form["group"]
        val wanted = if (group.isNotEmpty()) classMembers(group) else listOf(learner(form["learner"]))
        if (wanted.any { !it.active }) refuse("This learner is not at the school.")
        val cards = data.issueQrCards(wanted.map { it.id }, by)
        redirect(if (group.isNotEmpty()) "/cards" else learnerPath(wanted.single().id), made(cards.size))
    },

    post("/cards/block", Access.OFFICE) {
        val by = me()
        val learner = learner(form["learner"])
        val linked = data.cards().firstOrNull { it.learner == learner.id && it.active && it.card.text == form["card"] }
            ?: refuse("That card is not in use.")
        data.record(by, Payload.CardBlocked(linked.card))
        redirect(learnerPath(learner.id), "The card is blocked.")
    },

    post("/cards/reissue", Access.OFFICE) {
        val by = me()
        val learner = learner(form["learner"])
        if (!learner.active) refuse("This learner is not at the school.")
        data.cards()
            .filter { it.learner == learner.id && it.active && it.card is QrCard }
            .forEach { data.record(by, Payload.CardBlocked(it.card)) }
        data.issueQrCards(listOf(learner.id), by)
        redirect(learnerPath(learner.id), "The old card is blocked. Print the new one.")
    },

    get("/cards/print", Access.OFFICE) {
        val group = query("group")
        val wanted = if (group.isNotEmpty()) classMembers(group) else listOf(learner(query("learner")))
        val cards = activeQrCards()
        val classes = classNames(data.groups())
        val printed = wanted.filter { it.id in cards && it.active }
            .sortedWith(compareBy<Learner> { classes[it.id].orEmpty() }.then(bySurname))
        if (printed.isEmpty()) refuse("No cards to print yet. Make the cards first.")
        Reply.Page("Cards to print", bare = true) {
            p("noprint") {
                a(href = "/cards") { +"Back to Cards" }
                +". To print, press Ctrl+P, choose A4 and a scale of 100%."
            }
            printed.chunked(CARDS_PER_SHEET).forEach { sheet ->
                div("sheet") {
                    sheet.forEach { learner ->
                        div("card") {
                            qrCode(cards.getValue(learner.id).token)
                            div("who") {
                                div("name") { +"${learner.firstNames} ${learner.surname}" }
                                div("class") { +classes[learner.id].orEmpty() }
                            }
                        }
                    }
                }
            }
        }
    },
)

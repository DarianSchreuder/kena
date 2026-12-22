package org.kena.hub.web

import kotlinx.html.FlowContent
import kotlinx.html.FormEncType
import kotlinx.html.FORM
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.TR
import kotlinx.html.a
import kotlinx.html.body
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.h1
import kotlinx.html.head
import kotlinx.html.header
import kotlinx.html.hiddenInput
import kotlinx.html.html
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.link
import kotlinx.html.main
import kotlinx.html.meta
import kotlinx.html.nav
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.select
import kotlinx.html.span
import kotlinx.html.stream.appendHTML
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.title
import kotlinx.html.tr

private val officeMenu = listOf(
    "/learners" to "Learners",
    "/groups" to "Groups",
    "/cards" to "Cards",
    "/registers" to "Registers",
    "/conflicts" to "Conflicts",
    "/problems" to "Problems",
    "/packs/attendance" to "Attendance pack",
    "/packs/incidents" to "Incident pack",
)
private val adminMenu = listOf(
    "/people" to "People and logins",
    "/phones" to "Phones",
    "/carried" to "Lost hub",
    "/codes" to "Incident codes",
    "/import" to "Import learners",
    "/backup" to "Backup",
)

internal fun renderPage(page: Reply.Page, user: User?, csrf: String?, message: String?): String = buildString {
    append("<!DOCTYPE html>\n")
    appendHTML().html {
        attributes["lang"] = "en"
        head {
            meta(charset = "utf-8")
            meta(name = "viewport", content = "width=device-width, initial-scale=1")
            title("${page.title} - Kena")
            link(rel = "stylesheet", href = "/kena.css")
        }
        body(classes = if (page.bare) "bare" else null) {
            if (page.bare) {
                page.body(this)
            } else {
                header {
                    a(href = "/", classes = "brand") { +"Kena hub" }
                    if (user != null && csrf != null) {
                        span { +"Signed in as ${user.person?.name ?: user.login.username}" }
                        postForm(csrf, "/logout") { button { +"Sign out" } }
                    }
                }
                if (user != null) {
                    val menu = officeMenu.takeIf { user.isOffice }.orEmpty() +
                        listOfNotNull(("/reviews" to "Level 5").takeIf { user.isReviewer }) +
                        adminMenu.takeIf { user.isAdmin }.orEmpty()
                    nav { menu.forEach { (path, name) -> a(href = path) { +name } } }
                }
                main {
                    h1 { +page.title }
                    if (message != null) p("message") { +message }
                    page.body(this)
                }
            }
        }
    }
}

internal fun FlowContent.errorBody(message: String) {
    p("warning") { +message }
    p { a(href = "/") { +"Go to the start page" } }
}

/** Every form that changes something is made here, so that none lacks the token. */
internal fun FlowContent.postForm(
    csrf: String,
    action: String,
    files: Boolean = false,
    classes: String? = null,
    block: FORM.() -> Unit,
) {
    val encType = if (files) FormEncType.multipartFormData else null
    form(action = action, encType = encType, method = FormMethod.post, classes = classes) {
        hiddenInput(name = "csrf") { value = csrf }
        block()
    }
}

internal fun FlowContent.field(
    name: String,
    label: String,
    value: String = "",
    type: InputType = InputType.text,
    required: Boolean = true,
) = label {
    +label
    input(type = type, name = name) {
        this.value = value
        this.required = required
    }
}

internal fun FlowContent.choice(name: String, label: String, options: List<Pair<String, String>>, selected: String = "") =
    label {
        +label
        select {
            this.name = name
            options.forEach { (value, text) ->
                option {
                    this.value = value
                    this.selected = value == selected
                    +text
                }
            }
        }
    }

internal fun FlowContent.checkbox(name: String, label: String, checked: Boolean) = label("check") {
    input(type = InputType.checkBox, name = name) {
        value = "yes"
        this.checked = checked
    }
    +label
}

/** A table with headings; a note instead when there is nothing to list. */
internal fun <T> FlowContent.listing(
    headings: List<String>,
    rows: Collection<T>,
    empty: String = "Nothing to show.",
    row: TR.(T) -> Unit,
) {
    if (rows.isEmpty()) {
        p("quiet") { +empty }
        return
    }
    table {
        thead { tr { headings.forEach { th { +it } } } }
        tbody { rows.forEach { item -> tr { row(item) } } }
    }
}

internal fun TR.cell(text: String) = td { +text }

internal fun FlowContent.warning(text: String) = div("warning") { +text }

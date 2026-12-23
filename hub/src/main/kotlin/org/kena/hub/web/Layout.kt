package org.kena.hub.web

import kotlinx.html.*
import kotlinx.html.stream.appendHTML

/** A page in the menu. The first of [tabs] is where the menu leads; the others are shown as tabs on the page. */
private class Section(val name: String, val icon: Icon, vararg val tabs: Triple<String, String, Access>) {
    fun holds(path: String) = tabs.any { path == it.first || it.first != "/" && path.startsWith("${it.first}/") }
}

private fun section(name: String, icon: Icon, path: String, access: Access) = Section(name, icon, Triple(path, name, access))

/** In the order the work is done, so that the menu also says what comes next. */
private val menu = listOf(
    "Every day" to listOf(
        section("Today", Icon.HOME, "/", Access.HOME),
        section("Registers", Icon.FACT_CHECK, "/registers", Access.OFFICE),
        Section(
            "Check", Icon.RULE,
            Triple("/conflicts", "Conflicts", Access.OFFICE), Triple("/problems", "Problems", Access.OFFICE),
        ),
        Section(
            "Type into SA-SAMS", Icon.KEYBOARD,
            Triple("/packs/attendance", "Absent learners", Access.OFFICE),
            Triple("/packs/incidents", "Merits and misconduct", Access.OFFICE),
            Triple("/packs/fixes", "To fix", Access.OFFICE),
        ),
        section("Level 5", Icon.GAVEL, "/reviews", Access.REVIEWER),
    ),
    "School" to listOf(
        section("Learners", Icon.PERSON_SEARCH, "/learners", Access.OFFICE),
        section("Cards", Icon.ID_CARD, "/cards", Access.OFFICE),
        section("Groups", Icon.GROUPS, "/groups", Access.OFFICE),
        section("Incident codes", Icon.LABEL, "/codes", Access.ADMIN),
        section("Import learners", Icon.UPLOAD_FILE, "/import", Access.ADMIN),
    ),
    "This hub" to listOf(
        section("People and logins", Icon.MANAGE_ACCOUNTS, "/people", Access.ADMIN),
        Section(
            "Phones", Icon.PHONE_ANDROID,
            Triple("/phones", "Phones", Access.ADMIN), Triple("/carried", "Lost hub", Access.ADMIN),
        ),
        section("Backup", Icon.BACKUP, "/backup", Access.ADMIN),
    ),
)

private fun FlowContent.sideMenu(user: User, path: String) = nav("side") {
    a(href = "/", classes = "brand") {
        span("logo") { icon(Icon.CHECK) }
        +"Kena hub"
    }
    menu.forEach { (heading, sections) ->
        val mine = sections.filter { section -> section.tabs.any { user.may(it.third) } }
        if (mine.isNotEmpty()) {
            p { +heading }
            mine.forEach { section ->
                a(href = section.tabs.first().first, classes = if (section.holds(path)) "here" else null) {
                    icon(section.icon)
                    +section.name
                }
            }
        }
    }
}

/** [path] is where the page was asked for, to show the place in the menu. */
internal fun renderPage(page: Reply.Page, user: User?, csrf: String?, message: String?, path: String): String = buildString {
    append("<!DOCTYPE html>\n")
    appendHTML().html {
        attributes["lang"] = "en"
        head {
            meta(charset = "utf-8")
            meta(name = "viewport", content = "width=device-width, initial-scale=1")
            title("${page.title} - Kena")
            link(rel = "stylesheet", href = "/kena.css")
        }
        body(classes = if (page.bare) "bare" else if (user == null) "out" else "in") {
            if (page.bare) {
                page.body(this)
                return@body
            }
            if (user != null) sideMenu(user, path)
            div("page") {
                if (user != null) {
                    header {
                        if (user.isOffice) {
                            form(action = "/learners", classes = "find") {
                                icon(Icon.SEARCH)
                                input(type = InputType.search, name = "q") {
                                    placeholder = "Find a learner by name, number or class"
                                    attributes["aria-label"] = "Find a learner"
                                }
                            }
                        }
                        span("me") { +(user.person?.name ?: user.login.username) }
                        if (csrf != null) {
                            postForm(csrf, "/logout") {
                                button(classes = "plain") {
                                    icon(Icon.LOGOUT)
                                    +"Sign out"
                                }
                            }
                        }
                    }
                }
                main {
                    if (user == null) div("brand") { span("logo") { icon(Icon.CHECK) }; +"Kena hub" }
                    h1 { +page.title }
                    val tabs = menu.flatMap { it.second }.find { it.holds(path) }?.tabs.orEmpty()
                    if (user != null && tabs.size > 1) {
                        div("tabs") {
                            tabs.filter { user.may(it.third) }.forEach { (to, name) ->
                                a(href = to, classes = if (path == to || path.startsWith("$to/")) "here" else null) { +name }
                            }
                        }
                    }
                    if (message != null) p("message") { +message }
                    page.body(this)
                }
            }
        }
    }
}

internal enum class Tone { GOOD, WAIT, BAD, INFO, QUIET }

/** A short state in colour. The words say it too, for those who cannot tell the colours apart. */
internal fun FlowOrPhrasingContent.pill(text: String, tone: Tone) = span("pill ${tone.name.lowercase()}") { +text }

internal fun TR.pillCell(text: String, tone: Tone) = td { pill(text, tone) }

/**
 * A button that opens a small window over the page, with a form or a question in it. The browser does this by itself:
 * the hub's pages have no scripts. Browsers too old for it show the content below the button.
 */
internal fun FlowContent.popup(id: String, label: String, title: String, style: String = "", icon: Icon? = null, block: DIV.() -> Unit) {
    button(type = ButtonType.button, classes = style.ifEmpty { null }) {
        attributes["popovertarget"] = id
        icon?.let { icon(it) }
        +label
    }
    div("popup") {
        this.id = id
        attributes["popover"] = "auto"
        div("top") {
            strong { +title }
            button(type = ButtonType.button, classes = "plain") {
                attributes["popovertarget"] = id
                attributes["popovertargetaction"] = "hide"
                attributes["aria-label"] = "Close"
                icon(Icon.CLOSE)
            }
        }
        block()
    }
}

/** How far along something is, in words and as a bar. */
internal fun FlowContent.progressBar(done: Int, of: Int) = progress {
    max = maxOf(of, 1).toString()
    value = done.toString()
}

/** Earlier and later day, with the date itself between them. [path] is the page the date belongs to. */
internal fun FlowContent.dayPicker(path: String, date: java.time.LocalDate, today: java.time.LocalDate) = div("days noprint") {
    a(href = "$path?date=${date.minusDays(1)}", classes = "button") { icon(Icon.CHEVRON_LEFT); +"Day before" }
    form(action = path, classes = "row") {
        input(type = InputType.date, name = "date") {
            value = date.toString()
            attributes["aria-label"] = "Date"
        }
        button { +"Show" }
    }
    if (date < today) {
        a(href = "$path?date=${date.plusDays(1)}", classes = "button") { +"Day after"; icon(Icon.CHEVRON_RIGHT) }
        a(href = path, classes = "button") { +"Today" }
    }
}

internal fun FlowContent.errorBody(message: String) {
    p("warning") { +message }
    p { a(href = "/", classes = "button") { +"Go to the start page" } }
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
    look: String? = null,
    row: TR.(T) -> Unit,
) {
    if (rows.isEmpty()) {
        p("quiet") { +empty }
        return
    }
    table(look) {
        thead { tr { headings.forEach { th { +it } } } }
        tbody { rows.forEach { item -> tr { row(item) } } }
    }
}

internal fun TR.cell(text: String) = td { +text }

internal fun FlowContent.warning(text: String) = div("warning") { +text }

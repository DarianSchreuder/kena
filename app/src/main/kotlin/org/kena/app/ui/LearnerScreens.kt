package org.kena.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.kena.app.R
import org.kena.app.data.PhotoRow
import org.kena.app.data.allowedToReplace
import org.kena.app.data.timed
import org.kena.app.data.toPerson
import org.kena.core.CardId
import org.kena.core.EventId
import org.kena.core.IncidentCode
import org.kena.core.IncidentKind
import org.kena.core.IncidentResult
import org.kena.core.LearnerId
import org.kena.core.LinkCheck
import org.kena.core.LinkedCard
import org.kena.core.Payload
import org.kena.core.Person
import org.kena.core.PersonId
import org.kena.core.Role
import org.kena.core.ScanResult
import org.kena.core.TimedEvent
import org.kena.core.buildIncidents
import org.kena.core.current

/** Finding a learner by name, class, number or card. [onPick] says what happens next. */
@Composable
fun FindLearnerScreen(
    title: String,
    subtitle: String?,
    tab: Tab?,
    onBack: (() -> Unit)?,
    onSetUpReader: () -> Unit,
    onPick: (LearnerId) -> Unit,
) {
    val scanner = LocalScanner.current
    val school = rememberSchool() ?: return
    var search by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var camera by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var choices by rememberSaveable { mutableStateOf<List<String>?>(null) }

    OnScan { card ->
        message = ""
        when (val result = school.directory.find(card)) {
            is ScanResult.Found -> onPick(result.learner)
            is ScanResult.Ambiguous -> choices = result.learners.map { it.value }
            is ScanResult.Blocked -> message = "Blocked card. It was ${school.name(result.learner)}'s."
            ScanResult.Unknown -> message = "This card is not linked to anyone."
        }
    }

    val groups = school.groups.filter { it.active }.inOrder()
    val within = groups.find { it.id.value == group }
    val found = school.search(search).filter { within == null || it.id in within.members }

    Screen(title, onBack, subtitle, tab, scroll = false, actions = {
        Dropdown(
            "Class or group",
            within,
            listOf<Grouping?>(null) + groups,
            { it?.name ?: "All classes" },
            { group = it?.id?.value },
            small = true,
        )
    }) {
        SearchBox(search, { search = it }, if (within == null) "Name or number" else "Search in ${within.name}", camera) { camera = !camera }
        if (camera) scanner.CameraPreview(Modifier.fillMaxWidth().height(170.dp).clip(MaterialTheme.shapes.medium))
        ScanProblems(onSetUpReader)
        if (message.isNotEmpty()) Note(message, LocalColors.current.bad)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surface),
        ) {
            if (found.isEmpty()) {
                item {
                    Muted(
                        if (school.learners.isEmpty()) "No learners yet. Sync with the hub first." else "Nobody found. Check the spelling or the class.",
                        Modifier.padding(16.dp),
                    )
                }
            }
            items(found, key = { it.id.value }) { pupil ->
                Box(Modifier.padding(horizontal = 12.dp)) {
                    LearnerRow(school, pupil.id, { onPick(pupil.id) }) {
                        Glyph(R.drawable.ic_chevron_right, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                HorizontalDivider(Modifier.padding(start = 66.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }

    choices?.let { ids ->
        ChooseByPhoto(
            school,
            ids.map(::LearnerId),
            onChoose = {
                choices = null
                onPick(it)
            },
            onCancel = { choices = null },
        )
    }
}

/** This person's own events about one learner, and who this person is. */
private class History(val events: List<TimedEvent>, val author: Person)

@Composable
private fun rememberHistory(person: String, learner: LearnerId): History? {
    val app = LocalApp.current
    val rows by remember(learner) { app.db.events().watchLearner(person, learner.value) }.collectAsState(null)
    val row by remember(person) { app.db.school().watchPerson(person) }.collectAsState(null)
    val events = remember(rows) { rows?.map { it.timed() } } ?: return null
    return History(events, row?.toPerson() ?: Person(PersonId(person), "", Role.TEACHER))
}

private fun History.incidents(school: School, learner: LearnerId): List<IncidentResult> =
    buildIncidents(events, { author.role.takeIf { _ -> it == author.id } }, { school.code(it)?.level })
        .filter { it.incident.learner == learner }
        .reversed()

@Composable
fun ProfileScreen(
    learner: LearnerId,
    person: String,
    onBack: () -> Unit,
    onIncident: (correcting: EventId?) -> Unit,
    onLinkCard: () -> Unit,
) {
    val app = LocalApp.current
    val scanner = LocalScanner.current
    val school = rememberSchool() ?: return
    val history = rememberHistory(person, learner) ?: return
    var takingPhoto by rememberSaveable { mutableStateOf(false) }
    var blocking by rememberSaveable { mutableStateOf<String?>(null) }
    var withdrawing by rememberSaveable { mutableStateOf<String?>(null) }
    var part by rememberSaveable { mutableStateOf("Today") }
    val pupil = school.learners[learner]
    val name = school.name(learner)
    val incidents = history.incidents(school, learner)
    val cards = school.cards.filter { it.learner == learner }
    val today = history.events.current()
        .mapNotNull { it.event.payload as? Payload.Attendance }
        .filter { it.learner == learner && it.session.date == app.today() }

    Screen("Learner", onBack, dock = { MainButton("Log incident", { onIncident(null) }, icon = R.drawable.ic_flag) }) {
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Photo(learner, name, 84.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(name, style = MaterialTheme.typography.titleLarge)
                    Muted(listOfNotNull(school.classOf(learner), pupil?.let { "Grade ${it.grade}" }).joinToString(" · "))
                    pupil?.let { Muted("Number ${it.number}") }
                    if (pupil?.active == false) Pill("No longer at the school", LocalColors.current.bad)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondButton("Take photo", { takingPhoto = true }, Modifier.weight(1f), icon = R.drawable.ic_photo_camera)
                SecondButton("Link a card", onLinkCard, Modifier.weight(1f), icon = R.drawable.ic_credit_card)
            }
        }
        Segments(
            listOf("Today", "Incidents", "Cards"),
            part,
            {
                when (it) {
                    "Incidents" -> "Incidents (${incidents.size})"
                    "Cards" -> "Cards (${cards.size})"
                    else -> it
                }
            },
            { part = it },
        )
        when (part) {
            "Today" -> Panel {
                if (today.isEmpty()) Muted("You have not marked this learner today.")
                today.forEach { mark ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(sessionType(mark.session.period), style = MaterialTheme.typography.titleSmall)
                            Muted(school.group(mark.session.group)?.name.orEmpty())
                        }
                        Pill(mark.status.text(), mark.status.tone())
                    }
                }
            }
            "Cards" -> Panel(gap = 4.dp) {
                if (cards.isEmpty()) Muted("No cards yet.")
                cards.forEach { card ->
                    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(card.kindText(), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        if (card.active) {
                            TextButton({ blocking = card.card.text }) { Text("Block", color = MaterialTheme.colorScheme.error) }
                        } else {
                            Pill("Blocked", LocalColors.current.bad)
                        }
                    }
                }
            }
            else -> {
                if (incidents.isEmpty()) Panel { Muted("You have not recorded any for this learner.") }
                incidents.forEach { result ->
                    val event = result.event.event
                    val code = school.code(result.incident.code)
                    val mayWithdraw = allowedToReplace(event, Payload.Withdrawn("-"), history.author, school.codes)
                    Panel(gap = 4.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(code?.description ?: result.incident.code, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            CodePill(code)
                        }
                        Muted(listOfNotNull(result.incident.place, result.incident.note, result.state.text()).joinToString(" · "))
                        Row {
                            if (allowedToReplace(event, result.incident, history.author, school.codes)) {
                                TextButton({ onIncident(event.id) }) { Text("Correct") }
                            }
                            if (mayWithdraw) {
                                TextButton({ withdrawing = event.id.value }) { Text("Withdraw", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                        if (!mayWithdraw) Muted("Only the principal can withdraw a level 5 incident.")
                    }
                }
            }
        }
    }

    if (takingPhoto) {
        Overlay({ takingPhoto = false }) {
            Text("Photo of $name", style = MaterialTheme.typography.titleLarge)
            scanner.PhotoCamera(Modifier.fillMaxWidth().aspectRatio(0.8f)) { jpeg ->
                takingPhoto = false
                app.scope.launch {
                    app.db.school().putPhoto(PhotoRow(learner.value, null, jpeg))
                    app.sendSoon()
                }
            }
            SecondButton("Cancel", { takingPhoto = false })
        }
    }

    blocking?.let { text ->
        Confirm(
            "Block this card?",
            "It will stop working, for example because it was lost. Only the hub can undo this.",
            "Block card",
            onYes = {
                blocking = null
                app.scope.launch { app.recorder.record(Payload.CardBlocked(CardId.parse(text))) }
            },
            onNo = { blocking = null },
        )
    }

    withdrawing?.let { id ->
        Confirm(
            "Withdraw this incident?",
            "Use this if it should not have been recorded. The history is kept.",
            "Withdraw incident",
            onYes = {
                withdrawing = null
                app.scope.launch { app.recorder.record(Payload.Withdrawn("Recorded by mistake"), EventId(id)) }
            },
            onNo = { withdrawing = null },
        )
    }
}

@Composable
private fun CodePill(code: IncidentCode?) {
    val level = code?.level
    val colors = LocalColors.current
    when {
        code == null -> Unit
        level == null -> Pill("Merit", colors.good)
        else -> Pill("Level $level", if (level >= 4) colors.bad else colors.warning)
    }
}

/** Usual places, to save typing. Anything else can still be typed. */
private val places = listOf("Classroom", "Corridor", "Playground", "Sports field", "Toilets", "School gate", "Bus or taxi")

/** A new incident, or a correction of the one named [correcting]. [kind] is what was pressed to get here. */
@Composable
fun IncidentScreen(
    learner: LearnerId,
    person: String,
    correcting: EventId?,
    kind: IncidentKind?,
    onBack: () -> Unit,
    onSaved: () -> Unit,
) {
    val app = LocalApp.current
    val notices = LocalNotices.current
    val school = rememberSchool() ?: return
    val history = rememberHistory(person, learner) ?: return
    val original = correcting?.let { id -> history.incidents(school, learner).find { it.event.event.id == id } }
    var code by rememberSaveable { mutableStateOf<String?>(null) }
    var merit by rememberSaveable { mutableStateOf(kind == IncidentKind.MERIT) }
    var note by rememberSaveable { mutableStateOf("") }
    var place by rememberSaveable { mutableStateOf("") }
    var started by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var placing by remember { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(original != null) {
        if (original != null && !started) {
            code = original.incident.code
            merit = original.incident.level == null
            note = original.incident.note.orEmpty()
            place = original.incident.place.orEmpty()
            started = true
        }
    }

    val chosen = code?.let(school::code)
    val incident = chosen?.let {
        Payload.Incident(learner, it.code, it.level, it.points, note.trim().ifEmpty { null }, place.trim().ifEmpty { null })
    }
    val allowed = incident != null &&
        (correcting == null || original != null && allowedToReplace(original.event.event, incident, history.author, school.codes))
    val options = school.codes.filter { it.active && (it.level == null) == merit }.sortedWith(compareBy({ it.level }, { it.code }))

    fun save() {
        if (incident == null) return
        confirming = false
        saving = true
        app.scope.launch {
            app.recorder.record(incident, correcting)
            notices.show("Saved for ${school.name(learner)}")
            onSaved()
        }
    }

    Screen(
        if (correcting == null) "Log incident" else "Correct incident",
        onBack,
        dock = {
            MainButton(
                if (merit) "Save merit" else "Save misconduct",
                // A merit is saved at once. Misconduct is worth one more look.
                { if (merit && correcting == null) save() else confirming = true },
                enabled = allowed && !saving,
                icon = R.drawable.ic_check,
            )
        },
    ) {
        Panel(padding = 10.dp) { LearnerRow(school, learner, null, size = 52.dp) }
        Segments(listOf(true, false), merit, { if (it) "Merit" else "Misconduct" }, {
            if (merit != it) code = null
            merit = it
        })
        if (school.codes.none { it.active }) Note("No incident codes yet. Sync with the hub first.", LocalColors.current.warning)
        ChoiceField(
            "What happened?",
            chosen?.let { it.description + (it.level?.let { level -> " (level $level)" } ?: "") },
            { choosing = true },
            hint = if (merit) "Choose a merit" else "Choose what was done",
            icon = if (merit) R.drawable.ic_star else R.drawable.ic_flag,
        )
        if (chosen?.level == 5) Note("Level 5: it waits for the principal to confirm it.", LocalColors.current.warning)
        if (incident != null && !allowed) Note("Only the principal can change a level 5 incident to a lower one.", LocalColors.current.bad)
        Box {
            Field(place, { place = it.take(100) }, "Where? (if you like)", icon = R.drawable.ic_location_on, trailing = {
                IconButton({ placing = true }) { Glyph(R.drawable.ic_expand_more, "Usual places") }
            })
            DropdownMenu(placing, { placing = false }) {
                places.forEach {
                    DropdownMenuItem({ Text(it) }, {
                        place = it
                        placing = false
                    })
                }
            }
        }
        Field(note, { note = it.take(500) }, "Note (if you like)", singleLine = false, icon = R.drawable.ic_edit)
    }

    if (choosing) ChooseCode(options, code, { choosing = false }) {
        code = it.code
        choosing = false
    }

    if (confirming && incident != null) {
        Overlay({ confirming = false }) {
            Text("Save this incident?", style = MaterialTheme.typography.titleLarge)
            LearnerRow(school, learner, null, size = 64.dp) { CodePill(chosen) }
            Text(chosen.description, style = MaterialTheme.typography.titleMedium)
            if (chosen.level == 5) Muted("Level 5: it waits for the principal to confirm it.")
            MainButton("Save", ::save)
            SecondButton("Go back", { confirming = false })
        }
    }
}

/** The codes of the school, under their levels, with a search when there are many. */
@Composable
private fun ChooseCode(options: List<IncidentCode>, chosen: String?, onClose: () -> Unit, onChoose: (IncidentCode) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    Overlay(onClose) {
        Text("What happened?", style = MaterialTheme.typography.titleLarge)
        if (options.size > 8) SearchBox(search, { search = it }, "Search", camera = false, onCamera = null)
        Column {
            options.filter { "${it.code} ${it.description}".contains(search.trim(), ignoreCase = true) }.forEachIndexed { i, option ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    Modifier.fillMaxWidth().clickable { onChoose(option) }.heightIn(min = 54.dp).padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(option.description, style = MaterialTheme.typography.titleSmall)
                        Muted(option.code)
                    }
                    CodePill(option)
                    if (option.code == chosen) Glyph(R.drawable.ic_check)
                }
            }
        }
    }
}

/** What to tell the teacher about adding [card], and whether it can be added at all. */
fun linkMessage(school: School, card: CardId, learner: LearnerId): Pair<LinkCheck, String> {
    val check = school.directory.checkLink(card, learner)
    val kind = LinkedCard(card, learner).kindText()
    return check to when (check) {
        LinkCheck.Allowed -> "$kind added."
        LinkCheck.AlreadyLinked -> "This card is already linked to this learner."
        is LinkCheck.Taken -> "Refused: this card belongs to ${school.name(check.learner)}. Block it there first."
        is LinkCheck.LooksLike ->
            "Some card readers cannot tell this card from the card of " +
                "${check.learners.joinToString { school.name(it) }}. They would then ask which learner it is."
        LinkCheck.Unusable -> "This chip gives a different number on every tap, so it cannot be used as a card."
    }
}

/** Collects one or more cards, such as a QR code and a chip, and links them in one step. */
@Composable
fun LinkCardScreen(learner: LearnerId, firstCard: String?, onBack: () -> Unit, onSetUpReader: () -> Unit) {
    val app = LocalApp.current
    val scanner = LocalScanner.current
    val notices = LocalNotices.current
    val school = rememberSchool() ?: return
    var cards by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var message by rememberSaveable { mutableStateOf("") }
    var lookalike by rememberSaveable { mutableStateOf<String?>(null) }
    var camera by rememberSaveable { mutableStateOf(false) }
    var started by rememberSaveable { mutableStateOf(false) }

    fun add(card: CardId) {
        if (lookalike != null) return
        if (card.text in cards) {
            message = "That card is already in the list."
            return
        }
        val (check, text) = linkMessage(school, card, learner)
        message = text
        if (check == LinkCheck.Allowed) cards = cards + card.text
        if (check is LinkCheck.LooksLike) lookalike = card.text
    }
    OnScan { add(it) }
    LaunchedEffect(Unit) {
        if (!started) firstCard?.let { add(CardId.parse(it)) }
        started = true
    }

    fun save() {
        // Checked again, as a download may have brought another owner meanwhile.
        val parsed = cards.map(CardId::parse)
        val taken = parsed.firstOrNull { school.directory.checkLink(it, learner) is LinkCheck.Taken }
        if (taken != null) {
            message = linkMessage(school, taken, learner).second
            cards = cards - taken.text
        } else {
            app.scope.launch { app.recorder.record(Payload.CardLinked(learner, parsed)) }
            notices.show("Card linked")
            onBack()
        }
    }

    Screen("Link a card", onBack, dock = { MainButton("Save", ::save, enabled = cards.isNotEmpty(), icon = R.drawable.ic_check) }) {
        Panel(padding = 10.dp) { LearnerRow(school, learner, null, size = 52.dp) }
        Muted("Scan the cards to link: the QR code, and the chip if there is one. Then save.")
        if (camera) scanner.CameraPreview(Modifier.fillMaxWidth().height(200.dp).clip(MaterialTheme.shapes.medium))
        SecondButton(if (camera) "Stop camera" else "Scan with camera", { camera = !camera }, icon = R.drawable.ic_qr_code_scanner)
        ScanProblems(onSetUpReader)
        if (message.isNotEmpty()) Note(message, LocalColors.current.neutral, R.drawable.ic_credit_card)
        if (cards.isNotEmpty()) {
            Panel(gap = 0.dp) {
                cards.forEach { text ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(LinkedCard(CardId.parse(text), learner).kindText(), Modifier.weight(1f))
                        TextButton({ cards = cards - text }) { Text("Remove") }
                    }
                }
            }
        }
    }

    lookalike?.let { text ->
        Confirm(
            "Cards look alike",
            message,
            "Add anyway",
            onYes = {
                cards = cards + text
                lookalike = null
                message = "Card added."
            },
            onNo = {
                lookalike = null
                message = "Card not added."
            },
        )
    }
}

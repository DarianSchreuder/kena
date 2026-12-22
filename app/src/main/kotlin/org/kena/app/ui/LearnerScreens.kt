package org.kena.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.kena.app.data.PhotoRow
import org.kena.app.data.allowedToReplace
import org.kena.app.data.timed
import org.kena.app.data.toPerson
import org.kena.core.CardId
import org.kena.core.EventId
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
fun FindLearnerScreen(title: String, onBack: () -> Unit, onSetUpReader: () -> Unit, onPick: (LearnerId) -> Unit) {
    val scanner = LocalScanner.current
    val school = rememberSchool() ?: return
    var search by rememberSaveable { mutableStateOf("") }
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

    Screen(title, onBack, scroll = false) {
        OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), label = { Text("Name or class") }, singleLine = true)
        OutlinedButton({ camera = !camera }) { Text(if (camera) "Stop camera" else "Scan with camera") }
        if (camera) scanner.CameraPreview(Modifier.widthIn(max = 240.dp).fillMaxWidth().aspectRatio(1.5f))
        ScanProblems(onSetUpReader)
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
        if (school.learners.isEmpty()) Text("No learners yet. Sync with the hub first.")
        LazyColumn(Modifier.weight(1f)) {
            items(school.search(search), key = { it.id.value }) { pupil ->
                LearnerRow(school, pupil.id, { onPick(pupil.id) })
                HorizontalDivider()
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
    val pupil = school.learners[learner]
    val name = school.name(learner)
    val incidents = history.incidents(school, learner)
    val today = history.events.current()
        .mapNotNull { it.event.payload as? Payload.Attendance }
        .filter { it.learner == learner && it.session.date == app.today() }

    Screen(name, onBack) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Photo(learner, name, 128.dp)
            Column {
                school.classOf(learner)?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                pupil?.let { Text("Grade ${it.grade}") }
                if (pupil?.active == false) Text("No longer at the school")
            }
        }
        OutlinedButton({ takingPhoto = true }) { Text("Take photo") }
        Button({ onIncident(null) }, Modifier.fillMaxWidth()) { Text("Log incident") }

        Text("Today, as you marked it", style = MaterialTheme.typography.titleMedium)
        if (today.isEmpty()) Text("Not recorded")
        today.forEach { mark ->
            val where = school.group(mark.session.group)?.name.orEmpty()
            Text("${sessionType(mark.session.period)} $where: ${mark.status.text()}")
        }

        Text("Cards", style = MaterialTheme.typography.titleMedium)
        val cards = school.cards.filter { it.learner == learner }
        if (cards.isEmpty()) Text("No cards yet.")
        cards.forEach { card ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(card.kindText() + if (card.active) "" else " (blocked)", Modifier.weight(1f))
                if (card.active) TextButton({ blocking = card.card.text }) { Text("Block") }
            }
        }
        OutlinedButton(onLinkCard, Modifier.fillMaxWidth()) { Text("Link a card") }

        Text("Incidents you recorded", style = MaterialTheme.typography.titleMedium)
        if (incidents.isEmpty()) Text("None.")
        incidents.forEach { result ->
            val event = result.event.event
            val code = school.code(result.incident.code)
            HorizontalDivider()
            Text(code?.text() ?: result.incident.code)
            Text(listOfNotNull(result.incident.place, result.incident.note, result.state.text()).joinToString(" · "))
            val mayWithdraw = allowedToReplace(event, Payload.Withdrawn("-"), history.author, school.codes)
            Row {
                if (allowedToReplace(event, result.incident, history.author, school.codes)) {
                    TextButton({ onIncident(event.id) }) { Text("Correct") }
                }
                if (mayWithdraw) TextButton({ withdrawing = event.id.value }) { Text("Withdraw") }
            }
            if (!mayWithdraw) Text("Only the principal can withdraw a level 5 incident.")
        }
    }

    if (takingPhoto) {
        Overlay({ takingPhoto = false }) {
            Text("Photo of $name", style = MaterialTheme.typography.titleMedium)
            scanner.PhotoCamera(Modifier.fillMaxWidth().aspectRatio(0.8f)) { jpeg ->
                takingPhoto = false
                app.scope.launch {
                    app.db.school().putPhoto(PhotoRow(learner.value, null, jpeg))
                    app.sendSoon()
                }
            }
            TextButton({ takingPhoto = false }) { Text("Cancel") }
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

/** A new incident, or a correction of the one named [correcting]. */
@Composable
fun IncidentScreen(learner: LearnerId, person: String, correcting: EventId?, onBack: () -> Unit, onSaved: () -> Unit) {
    val app = LocalApp.current
    val school = rememberSchool() ?: return
    val history = rememberHistory(person, learner) ?: return
    val original = correcting?.let { id -> history.incidents(school, learner).find { it.event.event.id == id } }
    var code by rememberSaveable { mutableStateOf<String?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    var place by rememberSaveable { mutableStateOf("") }
    var started by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(original != null) {
        if (original != null && !started) {
            code = original.incident.code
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

    Screen(if (correcting == null) "Log incident" else "Correct incident", onBack) {
        LearnerRow(school, learner, {}, size = 96.dp)
        if (school.codes.none { it.active }) Text("No incident codes yet. Sync with the hub first.")
        school.codes.filter { it.active }
            .sortedWith(compareBy({ it.kind != IncidentKind.MERIT }, { it.level }, { it.code }))
            .groupBy { if (it.level == null) "Merits" else "Misconduct, level ${it.level}" }
            .forEach { (heading, codes) ->
                Text(heading, style = MaterialTheme.typography.titleMedium)
                codes.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().selectable(code == option.code) { code = option.code },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(code == option.code, null)
                        Text("${option.code} · ${option.description}", Modifier.padding(8.dp))
                    }
                }
            }
        OutlinedTextField(note, { note = it.take(500) }, Modifier.fillMaxWidth(), label = { Text("Note (if any)") })
        OutlinedTextField(place, { place = it.take(100) }, Modifier.fillMaxWidth(), label = { Text("Place (if any)") })
        if (incident != null && !allowed) {
            Text("Only the principal can change a level 5 incident to a lower one.", color = MaterialTheme.colorScheme.error)
        }
        Button({ confirming = true }, Modifier.fillMaxWidth(), enabled = allowed && !saving) { Text("Check and save") }
    }

    if (confirming && incident != null && chosen != null) {
        val waits = if (chosen.level == 5) "\n\nLevel 5: it waits for the principal to confirm it." else ""
        Confirm(
            "Save this incident?",
            "${school.name(learner)}\n${chosen.text()}$waits",
            "Save incident",
            onYes = {
                confirming = false
                saving = true
                app.scope.launch {
                    app.recorder.record(incident, correcting)
                    onSaved()
                }
            },
            onNo = { confirming = false },
        )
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

    Screen("Link a card", onBack) {
        LearnerRow(school, learner, {}, size = 96.dp)
        Text("Scan the cards to link: the QR code, and the chip if there is one. Then save.")
        OutlinedButton({ camera = !camera }) { Text(if (camera) "Stop camera" else "Scan with camera") }
        if (camera) scanner.CameraPreview(Modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(1.5f))
        ScanProblems(onSetUpReader)
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.titleMedium)
        cards.forEach { text ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(LinkedCard(CardId.parse(text), learner).kindText(), Modifier.weight(1f))
                TextButton({ cards = cards - text }) { Text("Remove") }
            }
        }
        Button(
            {
                // Checked again, as a download may have brought another owner meanwhile.
                val parsed = cards.map(CardId::parse)
                val taken = parsed.firstOrNull { school.directory.checkLink(it, learner) is LinkCheck.Taken }
                if (taken != null) {
                    message = linkMessage(school, taken, learner).second
                    cards = cards - taken.text
                } else {
                    app.scope.launch { app.recorder.record(Payload.CardLinked(learner, parsed)) }
                    onBack()
                }
            },
            Modifier.fillMaxWidth(),
            enabled = cards.isNotEmpty(),
        ) { Text("Save") }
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

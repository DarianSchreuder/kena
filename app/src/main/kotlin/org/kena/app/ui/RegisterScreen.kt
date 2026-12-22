package org.kena.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import org.kena.app.data.Marked
import org.kena.app.data.Setting
import org.kena.app.data.timed
import org.kena.core.AttendanceStatus
import org.kena.core.CardId
import org.kena.core.LearnerId
import org.kena.core.Payload
import org.kena.core.Register
import org.kena.core.ScanResult
import org.kena.core.SessionKey
import org.kena.core.buildRegister
import org.kena.core.current

/** What the last scan did. [unknownCard] offers to link a card nobody has. */
private data class Banner(
    val text: String,
    val learner: LearnerId? = null,
    val failed: Boolean = false,
    val unknownCard: String? = null,
)

fun Marked.text(): String = when (this) {
    is Marked.Saved -> status.text()
    is Marked.Already -> "Already marked ${status.text().lowercase()}"
}

/** "Present 20 · Late 1 · …", with zeros left in so that the teacher sees every kind. */
fun countsText(register: Register): String {
    val counts = register.learners.values.groupingBy { it.status }.eachCount()
    return (AttendanceStatus.entries + null)
        .filter { it != null || !register.submitted }
        .joinToString(" · ") { "${it.text()} ${counts[it] ?: 0}" }
}

@Composable
fun RegisterScreen(
    session: SessionKey,
    person: String,
    onBack: () -> Unit,
    onLinkCard: (String) -> Unit,
    onSetUpReader: () -> Unit,
) {
    val app = LocalApp.current
    val scanner = LocalScanner.current
    val school = rememberSchool()
    val rows by remember(session) { app.db.events().watchDate(person, session.date.toString()) }.collectAsState(null)
    val events = remember(rows) { rows?.map { it.timed() } }

    var late by rememberSaveable { mutableStateOf(false) }
    var camera by rememberSaveable { mutableStateOf(false) }
    var banner by remember { mutableStateOf<Banner?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var notInGroup by rememberSaveable { mutableStateOf<String?>(null) }
    var choices by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var submitting by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(session) {
        val settings = app.db.settings()
        settings.put(Setting(Opened.SETTING, Opened.add(settings.get(Opened.SETTING), session, app.today())))
    }

    if (school == null || events == null) return
    val members = school.members(session.group)
    val register = buildRegister(session, members, events)
    val own = events.current().mapNotNull { (it.event.payload as? Payload.Attendance)?.takeIf { p -> p.session == session } }
        .associateBy { it.learner }

    suspend fun scanned(learner: LearnerId) {
        val result = app.registers.scan(session, learner, late)
        banner = Banner(result.text(), learner)
    }

    /** A learner who is not on this register is asked about, never added silently. */
    suspend fun found(learner: LearnerId) {
        when {
            school.learners[learner]?.active != true ->
                banner = Banner("This card belongs to a learner who is no longer at the school.", failed = true)
            learner !in register.learners -> {
                banner = null
                notInGroup = learner.value
            }
            else -> scanned(learner)
        }
    }

    suspend fun read(card: CardId) {
        if (notInGroup != null || choices != null || submitting) {
            banner = Banner("Answer the question first, then scan again.", failed = true)
            return
        }
        selected = null
        when (val result = school.directory.find(card)) {
            is ScanResult.Found -> found(result.learner)
            is ScanResult.Ambiguous -> {
                banner = null
                choices = result.learners.map { it.value }
            }
            is ScanResult.Blocked ->
                banner = Banner("Blocked card. It was ${school.name(result.learner)}'s.", failed = true)
            ScanResult.Unknown -> banner = Banner("This card is not linked to anyone.", failed = true, unknownCard = card.text)
        }
    }
    OnScan(::read)

    val title = "${school.group(session.group)?.name ?: "Unknown group"} · ${sessionType(session.period)}"
    Screen(title, onBack, scroll = false) {
        banner?.let { shown -> ScanBanner(school, shown, onClose = { banner = null }, onLinkCard) }
        ScanProblems(onSetUpReader)
        val list: @Composable (Modifier) -> Unit = { modifier ->
            LazyColumn(modifier) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(session.date.text())
                        if (session.date != app.today()) {
                            Text("This is an earlier day, not today.", color = MaterialTheme.colorScheme.error)
                        }
                        if (register.submitted) Text("Submitted. You can still correct marks.")
                        Text(countsText(register), style = MaterialTheme.typography.titleSmall)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Switch(late, { late = it })
                            Text("Mark scans as late")
                        }
                        OutlinedButton({ camera = !camera }) { Text(if (camera) "Stop camera" else "Scan with camera") }
                    }
                }
                items(school.sorted(register.learners.keys), key = { it.value }) { learner ->
                    val attendance = register.learners.getValue(learner)
                    val status = attendance.status.text() + (attendance.reason?.let { "\n$it" } ?: "")
                    LearnerRow(school, learner, { selected = learner.value }, trailing = status)
                    HorizontalDivider()
                }
                item {
                    if (!register.submitted) {
                        Button(
                            { submitting = true },
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            enabled = register.learners.isNotEmpty(),
                        ) { Text("Submit register") }
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (!camera) {
                list(Modifier.fillMaxSize())
            } else if (maxWidth > maxHeight) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    scanner.CameraPreview(Modifier.weight(2f).fillMaxHeight())
                    list(Modifier.weight(3f))
                }
            } else {
                val preview = maxHeight * 0.35f
                Column {
                    scanner.CameraPreview(Modifier.fillMaxWidth().height(preview))
                    list(Modifier.weight(1f))
                }
            }
        }
    }

    selected?.let(::LearnerId)?.let { learner ->
        val attendance = register.learners[learner]
        var reason by rememberSaveable(learner.value) { mutableStateOf(own[learner]?.reason.orEmpty()) }
        Overlay({ selected = null }) {
            LearnerRow(school, learner, {}, size = 96.dp)
            Text("Now: ${attendance?.status.text()}")
            OutlinedTextField(reason, { reason = it.take(200) }, Modifier.fillMaxWidth(), label = { Text("Reason (if any)") })
            AttendanceStatus.entries.forEach { status ->
                Button(
                    {
                        selected = null
                        banner = null
                        app.scope.launch { app.registers.mark(session, learner, status, reason) }
                    },
                    Modifier.fillMaxWidth(),
                ) { Text("Mark ${status.text().lowercase()}") }
            }
            if (learner in own) {
                OutlinedButton(
                    {
                        selected = null
                        banner = null
                        app.scope.launch { app.registers.withdraw(session, learner) }
                    },
                    Modifier.fillMaxWidth(),
                ) { Text("Take back this mark") }
            }
            TextButton({ selected = null }) { Text("Close") }
        }
    }

    choices?.let { ids ->
        ChooseByPhoto(
            school,
            ids.map(::LearnerId),
            onChoose = {
                choices = null
                app.scope.launch { found(it) }
            },
            onCancel = { choices = null },
        )
    }

    notInGroup?.let(::LearnerId)?.let { learner ->
        Overlay({ notInGroup = null }) {
            Text("Not in this group", style = MaterialTheme.typography.titleMedium)
            LearnerRow(school, learner, {}, size = 96.dp)
            Text("Mark this learner on this register anyway?")
            Button(
                {
                    notInGroup = null
                    app.scope.launch { scanned(learner) }
                },
                Modifier.fillMaxWidth(),
            ) { Text("Mark anyway") }
            OutlinedButton({ notInGroup = null }, Modifier.fillMaxWidth()) { Text("Do not mark") }
        }
    }

    if (submitting) {
        val unmarked = school.sorted(register.learners.filterValues { it.status == null }.keys)
        Overlay({ submitting = false }) {
            Text("Submit register?", style = MaterialTheme.typography.titleMedium)
            if (unmarked.isEmpty()) {
                Text("Everyone has a mark.")
            } else {
                Text("${unmarked.size} without a mark will be recorded as absent:")
                unmarked.forEach { Text(school.name(it)) }
            }
            Button(
                {
                    submitting = false
                    banner = null
                    app.scope.launch { app.registers.submit(session, members) }
                },
                Modifier.fillMaxWidth(),
            ) { Text("Submit") }
            OutlinedButton({ submitting = false }, Modifier.fillMaxWidth()) { Text("Not yet") }
        }
    }
}

@Composable
private fun ScanBanner(school: School, banner: Banner, onClose: () -> Unit, onLinkCard: (String) -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClose),
        colors = CardDefaults.cardColors(
            containerColor = if (banner.failed) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            banner.learner?.let { Photo(it, school.name(it), 112.dp) }
            Column {
                banner.learner?.let { Text(school.name(it), style = MaterialTheme.typography.headlineSmall) }
                Text(banner.text, style = MaterialTheme.typography.titleMedium)
                banner.unknownCard?.let { card -> OutlinedButton({ onLinkCard(card) }) { Text("Link this card") } }
            }
        }
    }
}

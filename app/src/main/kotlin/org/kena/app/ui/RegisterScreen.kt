package org.kena.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.kena.app.R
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
    onIncident: (LearnerId) -> Unit,
    onProfile: (LearnerId) -> Unit,
) {
    val notices = LocalNotices.current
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
    var filter by rememberSaveable { mutableStateOf(ALL) }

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

    val shown = school.sorted(register.learners.filterValues { filter == ALL || it.status?.name.orEmpty() == filter }.keys)
    val earlier = session.date != app.today()

    Screen(
        "${school.group(session.group)?.name ?: "Unknown group"} · ${sessionType(session.period)}",
        onBack,
        subtitle = session.date.text() + if (earlier) " (an earlier day)" else "",
        scroll = false,
        actions = { if (register.submitted) Pill("Submitted", LocalColors.current.good) },
        dock = {
            if (late) {
                Text(
                    "Cards you scan now are marked late",
                    color = LocalColors.current.warning.strong,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DockToggle(camera, { camera = it }, if (camera) "Stop" else "Scan", R.drawable.ic_qr_code_scanner, null)
                DockToggle(late, { late = it }, "Late", R.drawable.ic_schedule, LocalColors.current.warning)
                if (!register.submitted) {
                    MainButton("Submit register", { submitting = true }, Modifier.weight(1f), register.learners.isNotEmpty())
                } else {
                    MainButton("Done", onBack, Modifier.weight(1f))
                }
            }
        },
    ) {
        if (camera) scanner.CameraPreview(Modifier.fillMaxWidth().height(170.dp).clip(MaterialTheme.shapes.medium))
        ScanProblems(onSetUpReader)
        banner?.let { ScanBanner(school, it, onClose = { banner = null }, onLinkCard) }
        Counts(register, filter) { filter = it }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surface),
        ) {
            if (shown.isEmpty()) item { Muted("Nobody here.", Modifier.padding(16.dp)) }
            items(shown, key = { it.value }) { learner ->
                val attendance = register.learners.getValue(learner)
                MarkRow(
                    school,
                    learner,
                    attendance.status,
                    attendance.reason,
                    // In a register class it would be the same under every name.
                    showClass = school.group(session.group)?.registerClass != true || learner !in members,
                    onOpen = { selected = learner.value },
                    onMark = { status ->
                        // A mark that is already there, or already submitted, is only changed on purpose.
                        if (register.submitted || attendance.status == status || attendance.reason != null) {
                            selected = learner.value
                        } else {
                            banner = null
                            app.scope.launch { app.registers.mark(session, learner, status, null) }
                        }
                    },
                )
                HorizontalDivider(Modifier.padding(start = 64.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }

    selected?.let(::LearnerId)?.let { learner ->
        val attendance = register.learners[learner]
        var reason by rememberSaveable(learner.value) { mutableStateOf(own[learner]?.reason.orEmpty()) }
        Overlay({ selected = null }) {
            LearnerRow(school, learner, null, size = 64.dp) { Pill(attendance?.status.text(), attendance?.status.tone()) }
            Field(reason, { reason = it.take(200) }, "Reason (if any)")
            AttendanceStatus.entries.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { status ->
                        StatusButton(status, attendance?.status == status, Modifier.weight(1f)) {
                            selected = null
                            banner = null
                            app.scope.launch { app.registers.mark(session, learner, status, reason) }
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondButton("Incident", {
                    selected = null
                    onIncident(learner)
                }, Modifier.weight(1f), icon = R.drawable.ic_flag)
                SecondButton("Profile", {
                    selected = null
                    onProfile(learner)
                }, Modifier.weight(1f), icon = R.drawable.ic_person)
            }
            if (learner in own) {
                SecondButton("Take back this mark", {
                    selected = null
                    banner = null
                    app.scope.launch { app.registers.withdraw(session, learner) }
                }, icon = R.drawable.ic_undo, danger = true)
            }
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
            Text("Not in this group", style = MaterialTheme.typography.titleLarge)
            LearnerRow(school, learner, null, size = 88.dp)
            Text("Mark this learner on this register anyway?", style = MaterialTheme.typography.bodyMedium)
            MainButton("Mark anyway", {
                notInGroup = null
                app.scope.launch { scanned(learner) }
            })
            SecondButton("Do not mark", { notInGroup = null })
        }
    }

    if (submitting) {
        val unmarked = school.sorted(register.learners.filterValues { it.status == null }.keys)
        Overlay({ submitting = false }, dock = {
            MainButton("Submit", {
                submitting = false
                banner = null
                app.scope.launch { app.registers.submit(session, members) }
                notices.show("Register submitted")
            })
            SecondButton("Not yet", { submitting = false })
        }) {
            Text("Submit register?", style = MaterialTheme.typography.titleLarge)
            MarksBar(register)
            if (unmarked.isEmpty()) {
                Note("Everyone has a mark.", LocalColors.current.good, R.drawable.ic_check)
            } else {
                Note("${unmarked.size} without a mark will be recorded as absent:", LocalColors.current.warning)
                // Two columns, so that a whole class can be checked at a glance.
                unmarked.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { Text(school.name(it), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium) }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

private const val ALL = "ALL"

/** How many of each mark, which are also the ways to filter the list. Pressing one again shows everyone. */
@Composable
private fun Counts(register: Register, filter: String, onFilter: (String) -> Unit) {
    val counts = register.learners.values.groupingBy { it.status }.eachCount()
    val kinds = (if (register.submitted) emptyList() else listOf<AttendanceStatus?>(null)) + AttendanceStatus.entries
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MarksBar(register)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            kinds.forEach { status ->
                val name = status?.name.orEmpty()
                val on = filter == name
                val tone = status.tone()
                Column(
                    Modifier.weight(1f).clip(MaterialTheme.shapes.small)
                        .background(if (on) tone.soft else MaterialTheme.colorScheme.surface)
                        .border(1.dp, if (on) tone.strong else MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
                        .selectable(on, role = Role.Tab) { onFilter(if (on) ALL else name) }.padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("${counts[status] ?: 0}", color = tone.strong, style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (status == null) "To do" else status.text(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** A learner with the three usual marks next to the name. Pressing the name opens the rest. */
@Composable
private fun MarkRow(
    school: School,
    learner: LearnerId,
    status: AttendanceStatus?,
    reason: String?,
    showClass: Boolean,
    onOpen: () -> Unit,
    onMark: (AttendanceStatus) -> Unit,
) {
    val detail = listOfNotNull(status?.text()?.takeIf { status == AttendanceStatus.EXCUSED || reason != null }, reason)
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            LearnerRow(school, learner, onOpen, size = 40.dp, detail = detail.joinToString(": ").ifEmpty { if (showClass) null else "" })
        }
        listOf(AttendanceStatus.PRESENT, AttendanceStatus.LATE, AttendanceStatus.ABSENT).forEach { option ->
            val on = option == status
            val tone = option.tone()
            Box(
                Modifier.size(44.dp, 48.dp).selectable(on, role = Role.RadioButton) { onMark(option) }
                    .semantics { contentDescription = "Mark ${school.name(learner)} ${option.text().lowercase()}" },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(36.dp).clip(CircleShape).background(if (on) tone.strong else Color.Transparent)
                        .border(1.dp, if (on) tone.strong else MaterialTheme.colorScheme.outlineVariant, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        option.text().take(1),
                        color = if (on) tone.onStrong else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusButton(status: AttendanceStatus, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val tone = status.tone()
    Box(
        modifier.height(52.dp).clip(MaterialTheme.shapes.medium).background(if (on) tone.strong else tone.soft)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(status.text(), color = if (on) tone.onStrong else tone.strong, style = MaterialTheme.typography.titleSmall) }
}

/** A switch the size of a button, for the row at the bottom. */
@Composable
private fun DockToggle(on: Boolean, onChange: (Boolean) -> Unit, text: String, icon: Int, tone: Tone?) {
    val strong = tone?.strong ?: MaterialTheme.colorScheme.primary
    val content = if (on) tone?.onStrong ?: MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary
    Column(
        Modifier.size(62.dp, 54.dp).clip(MaterialTheme.shapes.medium)
            .background(if (on) strong else MaterialTheme.colorScheme.surface)
            .border(1.dp, if (on) strong else MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
            .toggleable(on, role = Role.Switch, onValueChange = onChange),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Glyph(icon, tint = content, size = 22.dp)
        Text(text, color = content, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ScanBanner(school: School, banner: Banner, onClose: () -> Unit, onLinkCard: (String) -> Unit) {
    val tone = if (banner.failed) LocalColors.current.bad else LocalColors.current.good
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(tone.soft).clickable(onClick = onClose).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        banner.learner?.let { Photo(it, school.name(it), 72.dp) } ?: Glyph(R.drawable.ic_warning, tint = tone.strong)
        Column(Modifier.weight(1f)) {
            banner.learner?.let { Text(school.name(it), style = MaterialTheme.typography.titleLarge) }
            Text(banner.text, color = tone.strong, style = MaterialTheme.typography.titleSmall)
        }
        banner.unknownCard?.let { card -> TextButton({ onLinkCard(card) }) { Text("Link this card") } }
    }
}

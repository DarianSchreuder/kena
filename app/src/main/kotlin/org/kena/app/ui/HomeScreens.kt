package org.kena.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import java.time.LocalDate
import kotlin.math.abs
import org.kena.app.R
import org.kena.app.data.HubLinkRow
import org.kena.app.data.timed
import org.kena.core.Clock
import org.kena.app.sync.SyncSettings
import org.kena.core.AttendanceStatus
import org.kena.core.IncidentKind
import org.kena.core.Register
import org.kena.core.SessionKey
import org.kena.core.TimedEvent
import org.kena.core.buildRegister

class HomeActions(
    val openRegister: (SessionKey) -> Unit,
    val logIncident: (IncidentKind) -> Unit,
    val groups: () -> Unit,
    val sync: () -> Unit,
    val pair: () -> Unit,
)

/** The clock and battery are white on the blue header, and dark again everywhere else. */
@Composable
private fun WhiteStatusBar() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        val before = bars.isAppearanceLightStatusBars
        bars.isAppearanceLightStatusBars = false
        onDispose { bars.isAppearanceLightStatusBars = before }
    }
}

@Composable
fun HomeScreen(link: HubLinkRow, actions: HomeActions) {
    val app = LocalApp.current
    val go = LocalTabs.current
    val school = rememberSchool() ?: return
    val today = app.today()
    val settings = app.db.settings()
    val rows by remember(today) { app.db.events().watchDate(link.personId, today.toString()) }.collectAsState(emptyList())
    val opened by remember { settings.watch(Opened.SETTING) }.collectAsState(null)
    val held by remember { settings.watch(SyncSettings.HELD) }.collectAsState(null)
    val pairAgain by remember { settings.watch(SyncSettings.PAIR_AGAIN) }.collectAsState(null)
    val person by remember { app.db.school().watchPerson(link.personId) }.collectAsState(null)
    val events = rows.map { it.timed() }
    val sessions = sessionsOn(today, events, Opened.parse(opened))
    WhiteStatusBar()

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Header(person?.name ?: "Kena", today, onSync = actions.sync, onSearch = { go(Tab.LEARNERS) })
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (pairAgain != null) {
                Note(
                    "The hub no longer accepts this phone. Nothing is lost.",
                    LocalColors.current.bad,
                    action = "Pair again",
                    onAction = actions.pair,
                )
            }
            if (held != null) {
                Note(
                    "The hub was restored, and someone there has to confirm this phone. Nothing is lost. Go on working.",
                    LocalColors.current.warning,
                )
            }
            if (abs(link.clockOffsetMillis) > Clock.TOLERANCE_MILLIS) {
                Note(
                    "This phone's clock is ${abs(link.clockOffsetMillis) / 60_000} minutes off. Please set it to automatic time.",
                    LocalColors.current.warning,
                    R.drawable.ic_schedule,
                )
            }
            LocalNetworkWarning()
            TakeRegister(school, today, sessions, actions.openRegister)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val tile = Modifier.weight(1f)
                Shortcut("Merit", R.drawable.ic_star, LocalColors.current.good, tile) { actions.logIncident(IncidentKind.MERIT) }
                Shortcut("Misconduct", R.drawable.ic_flag, LocalColors.current.bad, tile) { actions.logIncident(IncidentKind.DEMERIT) }
                Shortcut("My groups", R.drawable.ic_groups, null, tile, actions.groups)
            }
            Heading("Today's registers")
            if (sessions.isEmpty()) {
                Panel { Muted("Nothing yet. Registers you start today appear here.") }
            } else {
                Panel(padding = 0.dp, gap = 0.dp) {
                    sessions.forEachIndexed { i, (session, submitted) ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SessionRow(school, session, submitted, events) { actions.openRegister(session) }
                    }
                }
            }
        }
        TabBar(Tab.HOME)
    }
}

@Composable
private fun Header(name: String, today: LocalDate, onSync: () -> Unit, onSearch: () -> Unit) {
    val colors = LocalColors.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)).background(colors.header)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(name, color = Color.White, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(today.text(), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall)
            }
            SyncChip(onSync)
        }
        Row(
            Modifier.fillMaxWidth().height(50.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surface)
                .clickable(onClick = onSearch).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Glyph(R.drawable.ic_search)
            Text("Find a learner", Modifier.weight(1f), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
            Glyph(R.drawable.ic_qr_code_scanner)
        }
    }
}

/** The class and period are chosen here and always shown, so that starting takes one tap when they are right. */
@Composable
private fun TakeRegister(school: School, today: LocalDate, sessions: List<SessionSummary>, onOpen: (SessionKey) -> Unit) {
    val groups = school.groups.filter { it.active }.inOrder()
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    var period by rememberSaveable { mutableIntStateOf(0) }
    val group = groups.find { it.id.value == chosen }
        ?: groups.find { it.id == sessions.firstOrNull { s -> !s.submitted }?.session?.group }
        ?: groups.firstOrNull()

    Panel {
        Text("Take a register", style = MaterialTheme.typography.titleLarge)
        if (group == null) {
            Muted("No classes yet. Sync with the hub first.")
            return@Panel
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Dropdown("Class or group", group, groups, { it.name }, { chosen = it.id.value }, Modifier.weight(1f))
            Dropdown("When", period, (0..12).toList(), { sessionType(it.takeIf { n -> n > 0 }) }, { period = it }, Modifier.weight(1f))
        }
        val session = SessionKey(group.id, today, period.takeIf { it > 0 })
        val started = sessions.find { it.session == session }
        MainButton(
            when (started?.submitted) {
                null -> "Start register"
                false -> "Continue register"
                true -> "Open submitted register"
            },
            { onOpen(session) },
            icon = R.drawable.ic_fact_check,
        )
    }
}

@Composable
private fun Shortcut(text: String, icon: Int, tone: Tone?, modifier: Modifier, onClick: () -> Unit) {
    Panel(modifier, onClick, padding = 12.dp, gap = 8.dp) {
        IconTile(icon, tone, 40.dp)
        Fitting(text, MaterialTheme.typography.titleSmall)
    }
}

/** A thin bar with a part for every kind of mark. What is grey still has to be done. */
@Composable
fun MarksBar(register: Register) {
    val counts = register.learners.values.groupingBy { it.status }.eachCount()
    Row(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        AttendanceStatus.entries.forEach { status ->
            val count = counts[status] ?: 0
            if (count > 0) Box(Modifier.weight(count.toFloat()).fillMaxHeight().background(status.tone().strong))
        }
        counts[null]?.let { Spacer(Modifier.weight(it.toFloat())) }
    }
}

@Composable
private fun SessionRow(school: School, session: SessionKey, submitted: Boolean, events: List<TimedEvent>, onClick: () -> Unit) {
    val register = buildRegister(session, school.members(session.group), events)
    val marked = register.learners.values.count { it.status != null }
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "${school.group(session.group)?.name ?: "Unknown group"} · ${sessionType(session.period)}",
                    style = MaterialTheme.typography.titleSmall,
                )
                Muted("$marked of ${register.learners.size} marked")
            }
            if (submitted) Pill("Submitted", LocalColors.current.good) else Pill("Not submitted", LocalColors.current.warning)
        }
        MarksBar(register)
    }
}

/** Android lets the user withdraw the permission later; without it every sync just fails. */
@Composable
private fun LocalNetworkWarning() {
    if (Build.VERSION.SDK_INT < 37) return
    val context = LocalContext.current
    fun allowed() =
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    var permitted by remember { mutableStateOf(allowed()) }
    val ask = rememberLauncherForActivityResult(RequestPermission()) { permitted = it }
    if (!permitted) {
        Note(
            "Kena may not use the school network, so it cannot reach the hub.",
            LocalColors.current.bad,
            action = "Allow",
            onAction = { ask.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) },
        )
    }
}

/** Every class at once, for the day and period chosen above them. */
@Composable
fun StartRegisterScreen(person: String, onStart: (SessionKey) -> Unit) {
    val app = LocalApp.current
    val school = rememberSchool() ?: return
    val today = app.today()
    var daysAgo by rememberSaveable { mutableIntStateOf(0) }
    var period by rememberSaveable { mutableIntStateOf(0) }
    val date: LocalDate = today.minusDays(daysAgo.toLong())
    val rows by remember(date) { app.db.events().watchDate(person, date.toString()) }.collectAsState(emptyList())
    val events = rows.map { it.timed() }

    fun dayText(ago: Int) = when (ago) {
        0 -> "Today"
        1 -> "Yesterday"
        else -> today.minusDays(ago.toLong()).text()
    }

    Screen("Take a register", tab = Tab.REGISTER) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Dropdown("Day", daysAgo, (0..30).toList(), ::dayText, { daysAgo = it }, Modifier.weight(1f), R.drawable.ic_calendar_month)
            Dropdown(
                "When",
                period,
                (0..12).toList(),
                { sessionType(it.takeIf { n -> n > 0 }) },
                { period = it },
                Modifier.weight(1f),
                R.drawable.ic_schedule,
            )
        }
        if (daysAgo > 0) {
            Note(
                "This is an earlier day: ${date.text()}.",
                LocalColors.current.warning,
                R.drawable.ic_calendar_month,
                "Today",
                { daysAgo = 0 },
            )
        }
        val groups = school.groups.filter { it.active }.inOrder()
        if (groups.isEmpty()) Muted("No classes yet. Sync with the hub first.")
        val (classes, subjects) = groups.partition { it.registerClass }
        listOf("Classes" to classes, "My groups" to subjects).filter { it.second.isNotEmpty() }.forEach { (heading, some) ->
            Heading(heading)
            some.chunked(if (heading == "Classes") 3 else 2).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    line.forEach { group ->
                        val session = SessionKey(group.id, date, period.takeIf { it > 0 })
                        GroupTile(school, group, buildRegister(session, school.members(group.id), events), Modifier.weight(1f)) {
                            onStart(session)
                        }
                    }
                    // Keeps a last line that is not full in the same columns.
                    repeat((if (heading == "Classes") 3 else 2) - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun GroupTile(school: School, group: Grouping, register: Register, modifier: Modifier, onClick: () -> Unit) {
    val marked = register.learners.values.count { it.status != null }
    Panel(modifier, onClick, padding = 10.dp, gap = 2.dp) {
        Text(group.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        when {
            register.submitted -> Text("Submitted", color = LocalColors.current.good.strong, style = MaterialTheme.typography.labelMedium)
            marked > 0 -> Text(
                "$marked of ${register.learners.size}",
                color = LocalColors.current.warning.strong,
                style = MaterialTheme.typography.labelMedium,
            )
            else -> Text(
                "${school.members(group.id).size} learners",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

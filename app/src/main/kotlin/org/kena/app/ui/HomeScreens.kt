package org.kena.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.launch
import org.kena.app.data.EventRow
import org.kena.app.data.HubLinkRow
import org.kena.app.data.event
import org.kena.app.data.timed
import org.kena.app.sync.SyncSettings
import org.kena.app.sync.hubUrl
import org.kena.core.Clock
import org.kena.core.RefusalReason
import org.kena.core.SessionKey

fun refusalText(reason: String?): String = when (RefusalReason.entries.find { it.name == reason }) {
    RefusalReason.UNREADABLE -> "the hub could not read it"
    RefusalReason.WRONG_DEVICE -> "it was made under an earlier pairing of this phone"
    RefusalReason.WRONG_PERSON -> "it was made by someone else"
    RefusalReason.SEQUENCE_REUSED, RefusalReason.ID_REUSED -> "the hub already has a different record with its number"
    RefusalReason.NOT_ALLOWED -> "you are not allowed to change that"
    RefusalReason.INVALID, null -> "something in it is not right"
}

private val contactFormat = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.UK)

private fun timeText(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(contactFormat)

class HomeActions(
    val takeRegister: () -> Unit,
    val openRegister: (SessionKey) -> Unit,
    val logIncident: () -> Unit,
    val findLearner: () -> Unit,
    val groups: () -> Unit,
    val settings: () -> Unit,
    val pair: () -> Unit,
)

@Composable
fun HomeScreen(link: HubLinkRow, actions: HomeActions) {
    val app = LocalApp.current
    val school = rememberSchool() ?: return
    val today = app.today()
    val settings = app.db.settings()
    val rows by remember(today) { app.db.events().watchDate(link.personId, today.toString()) }.collectAsState(emptyList())
    val opened by remember { settings.watch(Opened.SETTING) }.collectAsState(null)
    val held by remember { settings.watch(SyncSettings.HELD) }.collectAsState(null)
    val elsewhere by remember { app.db.events().watchWaitingElsewhere() }.collectAsState(0)
    val setAside by remember { app.db.events().watchSetAside() }.collectAsState(emptyList<EventRow>())
    val waiting by remember { app.db.events().watchWaitingCount() }.collectAsState(0)
    val refused by remember { app.db.events().watchRefused() }.collectAsState(emptyList<EventRow>())
    val contact by remember { settings.watch(SyncSettings.LAST_CONTACT) }.collectAsState(null)
    val problem by remember { settings.watch(SyncSettings.MESSAGE) }.collectAsState(null)
    val pairAgain by remember { settings.watch(SyncSettings.PAIR_AGAIN) }.collectAsState(null)
    val syncing by app.engine.running.collectAsState()
    val person by remember { app.db.school().watchPerson(link.personId) }.collectAsState(null)
    val sessions = sessionsOn(today, rows.map { it.timed() }, Opened.parse(opened))

    Screen(person?.name ?: "Kena") {
        Text(today.text())
        if (pairAgain != null) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text("The hub no longer accepts this phone. Nothing is lost. Pair it again.")
                    Button(actions.pair) { Text("Pair again") }
                }
            }
        }
        if (held != null) {
            Text(
                "The hub was restored from a backup, and someone at the hub has to confirm this phone. Nothing is lost. " +
                    "Go on working: sending starts again by itself once the phone is confirmed.",
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (abs(link.clockOffsetMillis) > Clock.TOLERANCE_MILLIS) {
            Text(
                "This phone's clock is ${abs(link.clockOffsetMillis) / 60_000} minutes off. Please set it to automatic time.",
                color = MaterialTheme.colorScheme.error,
            )
        }
        LocalNetworkWarning()
        Button(actions.takeRegister, Modifier.fillMaxWidth()) { Text("Take a register") }
        Button(actions.logIncident, Modifier.fillMaxWidth()) { Text("Log incident") }
        OutlinedButton(actions.findLearner, Modifier.fillMaxWidth()) { Text("Find learner") }
        OutlinedButton(actions.groups, Modifier.fillMaxWidth()) { Text("My groups") }
        OutlinedButton(actions.settings, Modifier.fillMaxWidth()) { Text("Settings") }

        Text("Today's registers", style = MaterialTheme.typography.titleMedium)
        if (sessions.isEmpty()) Text("None started yet.")
        sessions.forEach { (session, submitted) ->
            Row(Modifier.fillMaxWidth().clickable { actions.openRegister(session) }.padding(vertical = 10.dp)) {
                val group = school.group(session.group)?.name ?: "Unknown group"
                Text("$group · ${sessionType(session.period)}", Modifier.weight(1f))
                Text(if (submitted) "Submitted" else "Not submitted")
            }
            HorizontalDivider()
        }

        Text("Sync with the hub", style = MaterialTheme.typography.titleMedium)
        Text("Last contact: ${contact?.toLongOrNull()?.let(::timeText) ?: "not yet"}")
        Text("$waiting record(s) waiting to be sent")
        if (elsewhere > 0) {
            Text(
                if (link.carryOver) {
                    "$elsewhere record(s) from the lost hub waiting to be handed over"
                } else {
                    "$elsewhere record(s) were made for another hub and stay on this phone. If that hub is lost for good, " +
                        "ask for a pairing code with the box for a lost hub ticked."
                },
            )
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        OutlinedButton({ app.syncNow() }, enabled = !syncing) { Text(if (syncing) "Syncing…" else "Sync now") }

        if (setAside.isNotEmpty()) {
            Text("The hub has an error with these", style = MaterialTheme.typography.titleMedium)
            Text(
                "They are kept on this phone and tried again now and then. A register or correction that needs one of " +
                    "them waits too. Tell the clerk.",
            )
            setAside.forEach { row ->
                Text(school.describe(row.event().payload))
                HorizontalDivider()
            }
            OutlinedButton(
                {
                    app.scope.launch {
                        app.db.events().wakeAll()
                        app.syncNow()
                    }
                },
                enabled = !syncing,
            ) { Text("Try again") }
        }

        if (refused.isNotEmpty()) {
            Text("The hub did not accept these", style = MaterialTheme.typography.titleMedium)
            Text("They are kept on this phone. Show them to the clerk.")
            refused.forEach { row ->
                Text("${school.describe(row.event().payload)}: ${refusalText(row.refusal)}")
                HorizontalDivider()
            }
        }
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
        Text("Kena may not use the school network, so it cannot reach the hub.", color = MaterialTheme.colorScheme.error)
        OutlinedButton({ ask.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }) { Text("Allow") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StartRegisterScreen(onBack: () -> Unit, onStart: (SessionKey) -> Unit) {
    val app = LocalApp.current
    val school = rememberSchool() ?: return
    val today = app.today()
    var daysAgo by rememberSaveable { mutableIntStateOf(0) }
    var period by rememberSaveable { mutableIntStateOf(0) }
    val date: LocalDate = today.minusDays(daysAgo.toLong())

    Screen("Take a register", onBack) {
        Text(date.text(), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ daysAgo++ }) { Text("‹ Earlier day") }
            OutlinedButton({ daysAgo-- }, enabled = daysAgo > 0) { Text("Later day ›") }
        }
        if (daysAgo > 0) {
            Text("This is an earlier day, not today.", color = MaterialTheme.colorScheme.error)
            TextButton({ daysAgo = 0 }) { Text("Back to today") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (0..12).forEach { n ->
                FilterChip(period == n, { period = n }, label = { Text(if (n == 0) "Roll call" else "Period $n") })
            }
        }
        Text("Choose the group", style = MaterialTheme.typography.titleMedium)
        val groups = school.groups.filter { it.active }.sortedBy { !it.registerClass }
        if (groups.isEmpty()) Text("No groups yet. Sync with the hub first.")
        groups.forEach { group ->
            Text(
                group.name,
                Modifier.fillMaxWidth()
                    .clickable { onStart(SessionKey(group.id, date, period.takeIf { it > 0 })) }
                    .padding(vertical = 14.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
            HorizontalDivider()
        }
    }
}

@Composable
fun SettingsScreen(
    link: HubLinkRow,
    onBack: () -> Unit,
    onReaderSetup: () -> Unit,
    onChangePin: () -> Unit,
    onPair: () -> Unit,
) {
    val app = LocalApp.current
    var address by rememberSaveable { mutableStateOf(link.url) }
    var message by remember { mutableStateOf("") }
    val syncing by app.engine.running.collectAsState()
    // Discovery may have found the hub at a new address.
    LaunchedEffect(link.url) { address = link.url }

    Screen("Settings", onBack) {
        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("Hub address") }, singleLine = true)
        Text("Kena finds the hub by itself where the school network allows it.")
        OutlinedButton({
            val url = hubUrl(address)
            if (url == null) {
                message = "That is not a hub address."
            } else {
                message = "Saved."
                app.scope.launch {
                    app.db.hubLink().setUrl(url)
                    app.syncNow()
                }
            }
        }) { Text("Save address") }
        if (message.isNotEmpty()) Text(message)
        Button({ app.syncNow() }, Modifier.fillMaxWidth(), enabled = !syncing) { Text(if (syncing) "Syncing…" else "Sync now") }
        OutlinedButton(onReaderSetup, Modifier.fillMaxWidth()) { Text("Set up card reader") }
        OutlinedButton(onChangePin, Modifier.fillMaxWidth()) { Text("Change PIN") }
        OutlinedButton(onPair, Modifier.fillMaxWidth()) { Text("Pair this phone again") }
    }
}

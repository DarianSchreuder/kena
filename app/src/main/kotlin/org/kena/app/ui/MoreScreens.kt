package org.kena.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch
import org.kena.app.R
import org.kena.app.data.EventRow
import org.kena.app.data.HubLinkRow
import org.kena.app.data.event
import org.kena.app.sync.SyncSettings
import org.kena.app.sync.hubUrl
import org.kena.core.RefusalReason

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

/** How sending to the hub stands, in one place, so that every screen says the same. */
private data class SyncState(val short: String, val long: String, val icon: Int, val tone: Tone)

@Composable
private fun rememberSyncState(): SyncState {
    val app = LocalApp.current
    val settings = app.db.settings()
    val colors = LocalColors.current
    val waiting by remember { app.db.events().watchWaitingCount() }.collectAsState(0)
    val refused by remember { app.db.events().watchRefused() }.collectAsState(emptyList<EventRow>())
    val setAside by remember { app.db.events().watchSetAside() }.collectAsState(emptyList<EventRow>())
    val contact by remember { settings.watch(SyncSettings.LAST_CONTACT) }.collectAsState(null)
    val problem by remember { settings.watch(SyncSettings.MESSAGE) }.collectAsState(null)
    val held by remember { settings.watch(SyncSettings.HELD) }.collectAsState(null)
    val pairAgain by remember { settings.watch(SyncSettings.PAIR_AGAIN) }.collectAsState(null)
    val elsewhere by remember { app.db.events().watchWaitingElsewhere() }.collectAsState(0)
    val syncing by app.engine.running.collectAsState()
    val records = if (waiting == 1) "1 record" else "$waiting records"
    return when {
        syncing -> SyncState("Syncing…", "Talking to the hub…", R.drawable.ic_sync, colors.neutral)
        pairAgain != null || held != null || refused.isNotEmpty() || setAside.isNotEmpty() ->
            SyncState("Needs attention", "Something needs attention", R.drawable.ic_warning, colors.bad)
        waiting > 0 && problem != null ->
            SyncState("$waiting waiting", "$records safe on this phone, waiting for the hub", R.drawable.ic_cloud_off, colors.warning)
        waiting > 0 ->
            SyncState("$waiting waiting", "$records safe on this phone, waiting to be sent", R.drawable.ic_cloud_upload, colors.warning)
        // Never "all sent" while the phone still holds something that no hub has.
        elsewhere > 0 -> SyncState(
            "$elsewhere not sent",
            if (elsewhere == 1) "1 record is for another hub" else "$elsewhere records are for another hub",
            R.drawable.ic_warning,
            colors.warning,
        )
        problem != null -> SyncState("Hub not reached", "The hub could not be reached", R.drawable.ic_cloud_off, colors.warning)
        contact == null -> SyncState("Not synced yet", "Not synced yet", R.drawable.ic_cloud_off, colors.neutral)
        else -> SyncState("All sent", "Everything has been sent", R.drawable.ic_cloud_done, colors.good)
    }
}

/** The one sign of how sending stands. Pressing it shows the details. */
@Composable
fun SyncChip(onClick: () -> Unit) {
    val state = rememberSyncState()
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(state.tone.soft).clickable(onClick = onClick)
            .heightIn(min = 40.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Glyph(state.icon, tint = state.tone.strong, size = 20.dp)
        Text(state.short, color = state.tone.strong, style = MaterialTheme.typography.labelMedium)
    }
}

class MoreActions(
    val groups: () -> Unit,
    val sync: () -> Unit,
    val reader: () -> Unit,
    val pin: () -> Unit,
    val pair: () -> Unit,
)

@Composable
fun MoreScreen(link: HubLinkRow, actions: MoreActions) {
    val app = LocalApp.current
    val notices = LocalNotices.current
    val person by remember { app.db.school().watchPerson(link.personId) }.collectAsState(null)
    val sync = rememberSyncState()
    var editing by rememberSaveable { mutableStateOf(false) }
    val line: @Composable () -> Unit = { HorizontalDivider(Modifier.padding(start = 66.dp), color = MaterialTheme.colorScheme.outlineVariant) }

    Screen("More", subtitle = person?.name, tab = Tab.MORE) {
        Panel(padding = 0.dp, gap = 0.dp) {
            MenuRow(R.drawable.ic_groups, "My groups", "Subject groups for your lessons", actions.groups)
            line()
            MenuRow(sync.icon, "Sync with the hub", sync.long, actions.sync, sync.tone)
        }
        Heading("This phone")
        Panel(padding = 0.dp, gap = 0.dp) {
            MenuRow(R.drawable.ic_usb, "Card reader", "Set up a reader that plugs in", actions.reader)
            line()
            MenuRow(R.drawable.ic_pin, "Change PIN", "The PIN that opens Kena", actions.pin)
            line()
            MenuRow(R.drawable.ic_location_on, "Hub address", link.url.removePrefix("https://"), { editing = true })
            line()
            MenuRow(R.drawable.ic_phone_android, "Pair this phone again", "With a new code from the hub", actions.pair)
        }
        Panel(padding = 0.dp) {
            MenuRow(R.drawable.ic_lock, "Lock Kena now", "It also locks by itself", { app.lock.lock() }, trailing = {})
        }
    }

    if (editing) {
        var address by rememberSaveable { mutableStateOf(link.url) }
        var wrong by remember { mutableStateOf(false) }
        // Discovery may have found the hub at a new address.
        LaunchedEffect(link.url) { address = link.url }
        Overlay({ editing = false }) {
            Text("Hub address", style = MaterialTheme.typography.titleLarge)
            Muted("Kena finds the hub by itself where the school network allows it.")
            Field(address, { address = it }, "Hub address")
            if (wrong) Note("That is not a hub address.", LocalColors.current.bad)
            MainButton("Save address", {
                val url = hubUrl(address)
                wrong = url == null
                if (url != null) {
                    editing = false
                    notices.show("Address saved")
                    app.scope.launch {
                        app.db.hubLink().setUrl(url)
                        app.syncNow()
                    }
                }
            })
        }
    }
}

@Composable
fun SyncScreen(link: HubLinkRow, onBack: () -> Unit) {
    val app = LocalApp.current
    val school = rememberSchool() ?: return
    val settings = app.db.settings()
    val state = rememberSyncState()
    val elsewhere by remember { app.db.events().watchWaitingElsewhere() }.collectAsState(0)
    val setAside by remember { app.db.events().watchSetAside() }.collectAsState(emptyList<EventRow>())
    val refused by remember { app.db.events().watchRefused() }.collectAsState(emptyList<EventRow>())
    val waiting by remember { app.db.events().watchWaitingCount() }.collectAsState(0)
    val contact by remember { settings.watch(SyncSettings.LAST_CONTACT) }.collectAsState(null)
    val problem by remember { settings.watch(SyncSettings.MESSAGE) }.collectAsState(null)
    val held by remember { settings.watch(SyncSettings.HELD) }.collectAsState(null)
    val syncing by app.engine.running.collectAsState()

    Screen(
        "Sync with the hub",
        onBack,
        dock = { MainButton(if (syncing) "Syncing…" else "Sync now", { app.syncNow() }, enabled = !syncing, icon = R.drawable.ic_sync) },
    ) {
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconTile(state.icon, state.tone, 52.dp)
                Text(state.long, style = MaterialTheme.typography.titleMedium)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Fact("Waiting to be sent", waiting.toString())
            Fact("Last contact", contact?.toLongOrNull()?.let(::timeText) ?: "Not yet")
        }
        if (held != null) {
            Note(
                "The hub was restored from a backup, and someone at the hub has to confirm this phone. Nothing is lost. " +
                    "Go on working: sending starts again by itself once the phone is confirmed.",
                LocalColors.current.warning,
            )
        }
        problem?.let { Note(it, LocalColors.current.warning, R.drawable.ic_cloud_off) }
        if (elsewhere > 0) {
            Note(
                if (link.carryOver) {
                    "$elsewhere record(s) from the lost hub waiting to be handed over"
                } else {
                    "$elsewhere record(s) were made for another hub and stay on this phone. If that hub is lost for good, " +
                        "ask for a pairing code with the box for a lost hub ticked."
                },
                LocalColors.current.warning,
            )
        }
        if (setAside.isNotEmpty()) {
            Panel {
                Text("The hub has an error with these", style = MaterialTheme.typography.titleMedium)
                Muted(
                    "They are kept on this phone and tried again now and then. A register or correction that needs one of " +
                        "them waits too. Tell the clerk.",
                )
                setAside.forEach { Text(school.describe(it.event().payload), style = MaterialTheme.typography.bodyMedium) }
                SecondButton("Try again", {
                    app.scope.launch {
                        app.db.events().wakeAll()
                        app.syncNow()
                    }
                }, enabled = !syncing)
            }
        }
        if (refused.isNotEmpty()) {
            Panel {
                Text("The hub did not accept these", style = MaterialTheme.typography.titleMedium)
                Muted("They are kept on this phone. Show them to the clerk.")
                refused.forEach { row ->
                    Text("${school.describe(row.event().payload)}: ${refusalText(row.refusal)}", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun Fact(name: String, value: String) = Row {
    Text(name, Modifier.weight(1f), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    Text(value, style = MaterialTheme.typography.titleSmall)
}

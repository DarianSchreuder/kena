package org.kena.app.ui

import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.time.LocalDate
import kotlinx.coroutines.flow.combine
import org.kena.app.data.HubLinkRow
import org.kena.app.data.PinStore
import org.kena.app.scan.CardScanner
import org.kena.core.EventId
import org.kena.core.GroupId
import org.kena.core.LearnerId
import org.kena.core.SessionKey

private data class Account(val link: HubLinkRow?, val hasPin: Boolean)

/** Pairing first, then a PIN, then the lock, and only then anything about the school. */
@Composable
fun Root(app: AppContainer, scanner: CardScanner) {
    CompositionLocalProvider(LocalApp provides app, LocalScanner provides scanner) {
        KenaTheme {
            Surface(Modifier.fillMaxSize()) {
                val flow = remember(app) {
                    combine(app.db.hubLink().watch(), app.db.settings().watch(PinStore.HASH)) { link, pin ->
                        Account(link, pin != null)
                    }
                }
                val account = flow.collectAsState(null).value ?: return@Surface
                val link = account.link
                val locked by app.lock.locked.collectAsState()
                var forgot by rememberSaveable { mutableStateOf(false) }
                val saved = rememberSaveableStateHolder()

                if (link == null) {
                    PairScreen(sameHubOnly = false, onBack = null, onPaired = {})
                } else if (!account.hasPin) {
                    forgot = false
                    SetPinScreen(onSet = { app.lock.unlock() })
                } else {
                    // A new pairing starts again at home.
                    key(link.token.hashCode()) {
                        // Outside the lock, so that the screens and what was typed into them survive it.
                        val navigation = rememberNavController()
                        if (!locked) {
                            saved.SaveableStateProvider("app") { Screens(navigation, link) }
                        } else if (forgot) {
                            PairScreen(sameHubOnly = true, onBack = { forgot = false }, onPaired = {})
                        } else {
                            AskPin("Kena is locked", onBack = null, onForgot = { forgot = true }) { app.lock.unlock() }
                        }
                    }
                }
            }
        }
    }
}

private fun NavBackStackEntry.text(name: String): String? = arguments?.getString(name)

private fun NavHostController.register(session: SessionKey) =
    navigate("register/${Uri.encode(session.group.value)}/${session.date}/${session.period ?: 0}")

@Composable
private fun Screens(navigation: NavHostController, link: HubLinkRow) {
    val person = link.personId
    // Ignores a second tap on a button of a screen that is already on its way out.
    val back: () -> Unit = { if (navigation.previousBackStackEntry != null) navigation.popBackStack() }
    val reader: () -> Unit = { navigation.navigate("reader") }
    val profile = { learner: LearnerId -> navigation.navigate("learner/${Uri.encode(learner.value)}") }
    val incident = { learner: LearnerId, correcting: EventId? ->
        navigation.navigate("incident/${Uri.encode(learner.value)}?event=${Uri.encode(correcting?.value.orEmpty())}")
    }
    val linkCard = { learner: LearnerId, card: String? ->
        navigation.navigate("link/${Uri.encode(learner.value)}?card=${Uri.encode(card.orEmpty())}")
    }

    NavHost(navigation, startDestination = "home") {
        composable("home") {
            HomeScreen(
                link,
                HomeActions(
                    takeRegister = { navigation.navigate("start") },
                    openRegister = { navigation.register(it) },
                    logIncident = { navigation.navigate("find/incident?card=") },
                    findLearner = { navigation.navigate("find/profile?card=") },
                    groups = { navigation.navigate("groups") },
                    settings = { navigation.navigate("settings") },
                    pair = { navigation.navigate("pair") },
                ),
            )
        }
        composable("start") { StartRegisterScreen(back) { navigation.register(it) } }
        composable("register/{group}/{date}/{period}") { entry ->
            val session = SessionKey(
                GroupId(entry.text("group")!!),
                LocalDate.parse(entry.text("date")),
                entry.text("period")!!.toInt().takeIf { it > 0 },
            )
            RegisterScreen(session, person, back, { navigation.navigate("find/link?card=${Uri.encode(it)}") }, reader)
        }
        composable("find/{purpose}?card={card}") { entry ->
            val purpose = entry.text("purpose")
            val card = entry.text("card")?.takeIf { it.isNotEmpty() }
            val title = when (purpose) {
                "incident" -> "Incident: who?"
                "link" -> "Whose card is it?"
                else -> "Find learner"
            }
            FindLearnerScreen(title, back, reader) { learner ->
                // The search is not somewhere to come back to once the learner is chosen.
                if (purpose != "profile") navigation.popBackStack()
                when (purpose) {
                    "incident" -> incident(learner, null)
                    "link" -> linkCard(learner, card)
                    else -> profile(learner)
                }
            }
        }
        composable("learner/{learner}") { entry ->
            val learner = LearnerId(entry.text("learner")!!)
            ProfileScreen(learner, person, back, { incident(learner, it) }, { linkCard(learner, null) })
        }
        composable("incident/{learner}?event={event}") { entry ->
            val correcting = entry.text("event")?.takeIf { it.isNotEmpty() }?.let(::EventId)
            IncidentScreen(LearnerId(entry.text("learner")!!), person, correcting, back, back)
        }
        composable("link/{learner}?card={card}") { entry ->
            val card = entry.text("card")?.takeIf { it.isNotEmpty() }
            LinkCardScreen(LearnerId(entry.text("learner")!!), card, back, reader)
        }
        composable("groups") {
            GroupsScreen(back) { navigation.navigate("group?id=${Uri.encode(it?.value.orEmpty())}") }
        }
        composable("group?id={id}") { entry ->
            GroupEditScreen(entry.text("id")?.takeIf { it.isNotEmpty() }?.let(::GroupId), back, reader)
        }
        composable("settings") {
            SettingsScreen(link, back, reader, { navigation.navigate("pin") }, { navigation.navigate("pair") })
        }
        composable("reader") {
            Screen("Set up card reader", back, scroll = false) { LocalScanner.current.ReaderSetup(Modifier.fillMaxSize(), back) }
        }
        composable("pin") { ChangePinScreen(back) }
        composable("pair") { PairScreen(sameHubOnly = false, onBack = back, onPaired = back) }
    }
}

@Composable
private fun ChangePinScreen(onBack: () -> Unit) {
    var known by remember { mutableStateOf(false) }
    if (known) SetPinScreen(onBack, onSet = onBack) else AskPin("Your PIN now", onBack, onForgot = null) { known = true }
}

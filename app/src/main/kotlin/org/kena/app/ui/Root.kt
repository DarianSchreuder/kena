package org.kena.app.ui

import android.net.Uri
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
import org.kena.core.IncidentKind
import org.kena.core.LearnerId
import org.kena.core.SessionKey

private data class Account(val link: HubLinkRow?, val hasPin: Boolean)

/** Pairing first, then a PIN, then the lock, and only then anything about the school. */
@Composable
fun Root(app: AppContainer, scanner: CardScanner) {
    CompositionLocalProvider(LocalApp provides app, LocalScanner provides scanner) {
        KenaTheme {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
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

private val tabRoutes = mapOf(
    Tab.HOME to "home",
    Tab.REGISTER to "start",
    Tab.INCIDENT to "incidents?kind=",
    Tab.LEARNERS to "learners",
    Tab.MORE to "more",
)

private fun NavBackStackEntry.isTab() =
    tabRoutes.values.any { it.substringBefore('?') == destination.route?.substringBefore('?') }

@Composable
private fun Screens(navigation: NavHostController, link: HubLinkRow) {
    val person = link.personId
    val notices = remember { Notices() }
    // Ignores a second tap on a button of a screen that is already on its way out.
    val back: () -> Unit = { if (navigation.previousBackStackEntry != null) navigation.popBackStack() }
    val reader: () -> Unit = { navigation.navigate("reader") }
    val open = { tab: Tab ->
        if (tab == Tab.HOME) {
            navigation.popBackStack("home", inclusive = false)
        } else {
            navigation.navigate(tabRoutes.getValue(tab)) {
                popUpTo("home")
                launchSingleTop = true
            }
        }
        Unit
    }
    val profile = { learner: LearnerId -> navigation.navigate("learner/${Uri.encode(learner.value)}") }
    val incident = { learner: LearnerId, correcting: EventId?, kind: String ->
        navigation.navigate("incident/${Uri.encode(learner.value)}?event=${Uri.encode(correcting?.value.orEmpty())}&kind=$kind")
    }
    val linkCard = { learner: LearnerId, card: String? ->
        navigation.navigate("link/${Uri.encode(learner.value)}?card=${Uri.encode(card.orEmpty())}")
    }

    CompositionLocalProvider(LocalTabs provides open, LocalNotices provides notices) {
        Box(Modifier.fillMaxSize()) {
            NavHost(
                navigation,
                startDestination = "home",
                // Tabs change at once; going deeper slides in, so that it is clear what Back does.
                enterTransition = { if (targetState.isTab()) EnterTransition.None else slideInHorizontally { it / 4 } + fadeIn() },
                exitTransition = { if (targetState.isTab()) ExitTransition.None else fadeOut() },
                popEnterTransition = { EnterTransition.None },
                popExitTransition = { if (initialState.isTab()) ExitTransition.None else slideOutHorizontally { it / 4 } + fadeOut() },
            ) {
                composable("home") {
                    HomeScreen(
                        link,
                        HomeActions(
                            openRegister = { navigation.register(it) },
                            logIncident = { kind ->
                                navigation.navigate("incidents?kind=${kind.name}") {
                                    popUpTo("home")
                                    launchSingleTop = true
                                }
                            },
                            groups = { navigation.navigate("groups") },
                            sync = { navigation.navigate("sync") },
                            pair = { navigation.navigate("pair") },
                        ),
                    )
                }
                composable("start") { StartRegisterScreen(person) { navigation.register(it) } }
                composable("incidents?kind={kind}") { entry ->
                    val kind = entry.text("kind").orEmpty()
                    FindLearnerScreen("Log incident", "Who is it about?", Tab.INCIDENT, null, reader) { incident(it, null, kind) }
                }
                composable("learners") { FindLearnerScreen("Learners", null, Tab.LEARNERS, null, reader) { profile(it) } }
                composable("more") {
                    MoreScreen(
                        link,
                        MoreActions(
                            groups = { navigation.navigate("groups") },
                            sync = { navigation.navigate("sync") },
                            reader = reader,
                            pin = { navigation.navigate("pin") },
                            pair = { navigation.navigate("pair") },
                        ),
                    )
                }
                composable("sync") { SyncScreen(link, back) }
                composable("register/{group}/{date}/{period}") { entry ->
                    val session = SessionKey(
                        GroupId(entry.text("group")!!),
                        LocalDate.parse(entry.text("date")),
                        entry.text("period")!!.toInt().takeIf { it > 0 },
                    )
                    RegisterScreen(
                        session,
                        person,
                        back,
                        { navigation.navigate("owner?card=${Uri.encode(it)}") },
                        reader,
                        onIncident = { incident(it, null, "") },
                        onProfile = { profile(it) },
                    )
                }
                composable("owner?card={card}") { entry ->
                    val card = entry.text("card")?.takeIf { it.isNotEmpty() }
                    FindLearnerScreen("Whose card is it?", null, null, back, reader) { learner ->
                        // The search is not somewhere to come back to once the learner is chosen.
                        navigation.popBackStack()
                        linkCard(learner, card)
                    }
                }
                composable("learner/{learner}") { entry ->
                    val learner = LearnerId(entry.text("learner")!!)
                    ProfileScreen(learner, person, back, { incident(learner, it, "") }, { linkCard(learner, null) })
                }
                composable("incident/{learner}?event={event}&kind={kind}") { entry ->
                    val correcting = entry.text("event")?.takeIf { it.isNotEmpty() }?.let(::EventId)
                    val kind = IncidentKind.entries.find { it.name == entry.text("kind") }
                    IncidentScreen(LearnerId(entry.text("learner")!!), person, correcting, kind, back, back)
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
                composable("reader") {
                    Screen("Set up card reader", back, scroll = false) {
                        LocalScanner.current.ReaderSetup(Modifier.fillMaxSize(), back)
                    }
                }
                composable("pin") { ChangePinScreen(back) }
                composable("pair") { PairScreen(sameHubOnly = false, onBack = back, onPaired = back) }
            }
            notices.Show(Modifier.align(Alignment.BottomCenter).padding(bottom = 128.dp))
        }
    }
}

@Composable
private fun ChangePinScreen(onBack: () -> Unit) {
    val notices = LocalNotices.current
    var known by remember { mutableStateOf(false) }
    if (!known) {
        AskPin("Your PIN now", onBack, onForgot = null) { known = true }
    } else {
        SetPinScreen(onBack) {
            notices.show("PIN changed")
            onBack()
        }
    }
}

package org.kena.app.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import org.kena.app.scan.CardScanner
import org.kena.app.scan.ScanProblem
import org.kena.core.CardId
import org.kena.core.LearnerId

val LocalApp = staticCompositionLocalOf<AppContainer> { error("No app") }
val LocalScanner = staticCompositionLocalOf<CardScanner> { error("No scanner") }

@Composable
fun KenaTheme(content: @Composable () -> Unit) =
    MaterialTheme(if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme(), content = content)

/** Null until it has been read, so that a scan is never judged against an empty school. */
@Composable
fun rememberSchool(): School? {
    val app = LocalApp.current
    val flow = remember(app) { app.db.watchSchool() }
    return flow.collectAsState(null).value
}

/** Reads cards only while this is on screen, so nothing is read while the app is locked. */
@Composable
fun OnScan(onCard: suspend (CardId) -> Unit) {
    val scanner = LocalScanner.current
    val app = LocalApp.current
    val latest by rememberUpdatedState(onCard)
    LaunchedEffect(scanner) {
        scanner.cards.collect {
            app.lock.used()
            latest(it)
        }
    }
}

/** A short message about a scan that did not work. It goes away by itself, unless the teacher has to act. */
@Composable
fun ScanProblems(onSetUpReader: () -> Unit) {
    val scanner = LocalScanner.current
    val problem by produceState<ScanProblem?>(null, scanner) {
        scanner.problems.collectLatest {
            value = it
            if (it == ScanProblem.Unreadable) {
                delay(5000)
                value = null
            }
        }
    }
    when (val found = problem) {
        null -> Unit
        ScanProblem.Unreadable -> Text("That card could not be read.", color = MaterialTheme.colorScheme.error)
        is ScanProblem.CameraUnavailable -> Text(found.message, color = MaterialTheme.colorScheme.error)
        is ScanProblem.ReaderNotSetUp -> Column {
            Text("This card reader has not been set up yet.", color = MaterialTheme.colorScheme.error)
            OutlinedButton(onSetUpReader) { Text("Set up card reader") }
        }
    }
}

/** A screen with a title, and a way back if [onBack] is given. The content scrolls unless it has its own list. */
@Composable
fun Screen(title: String, onBack: (() -> Unit)? = null, scroll: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) TextButton(onBack) { Text("‹ Back") }
            Text(
                title,
                Modifier.padding(vertical = 8.dp),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val scrolling = if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier
        Column(scrolling.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/**
 * A question or choice on top of the screen. It is drawn inside the activity and not as a window of its own,
 * so the lock covers it and card readers still reach the app while it is open.
 */
@Composable
fun Overlay(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onDismiss)
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
            // Catches touches, so that nothing behind can be pressed.
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .safeDrawingPadding().padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Card(Modifier.widthIn(max = 480.dp).fillMaxWidth()) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

@Composable
fun Confirm(title: String, text: String, yes: String, onYes: () -> Unit, onNo: () -> Unit) {
    Overlay(onNo) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text)
        Button(onYes, Modifier.fillMaxWidth()) { Text(yes) }
        OutlinedButton(onNo, Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

/** The learner's photo, or their initials while there is none. */
@Composable
fun Photo(learner: LearnerId, name: String, size: Dp, modifier: Modifier = Modifier) {
    val app = LocalApp.current
    val row = remember(learner) { app.db.school().watchPhoto(learner.value) }.collectAsState(null).value
    val bitmap by produceState<android.graphics.Bitmap?>(null, row) {
        value = row?.takeIf { it.learnerId == learner.value }?.jpeg?.let {
            withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(it, 0, it.size) }
        }
    }
    Box(
        modifier.size(size).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image == null) {
            Text(name.split(' ').mapNotNull { it.firstOrNull() }.take(2).joinToString(""))
        } else {
            Image(image.asImageBitmap(), "Photo of $name", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

/** Photo, name and class, for lists and choices. */
@Composable
fun LearnerRow(school: School, learner: LearnerId, onClick: () -> Unit, trailing: String = "", size: Dp = 48.dp) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Photo(learner, school.name(learner), size)
        Column(Modifier.weight(1f)) {
            Text(school.name(learner), style = MaterialTheme.typography.bodyLarge)
            school.classOf(learner)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        if (trailing.isNotEmpty()) Text(trailing, style = MaterialTheme.typography.labelLarge)
    }
}

/** A list of learners to choose from by their photos, for a card that could belong to several. */
@Composable
fun ChooseByPhoto(school: School, learners: Collection<LearnerId>, onChoose: (LearnerId) -> Unit, onCancel: () -> Unit) {
    Overlay(onCancel) {
        Text("Which learner is this?", style = MaterialTheme.typography.titleMedium)
        Text("This card could belong to more than one learner. Look at the photos.")
        school.sorted(learners).forEach { LearnerRow(school, it, { onChoose(it) }, size = 96.dp) }
        OutlinedButton(onCancel, Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

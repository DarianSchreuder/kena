package org.kena.app.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import org.kena.app.R
import org.kena.app.scan.CardScanner
import org.kena.app.scan.ScanProblem
import org.kena.core.CardId
import org.kena.core.LearnerId

val LocalApp = staticCompositionLocalOf<AppContainer> { error("No app") }
val LocalScanner = staticCompositionLocalOf<CardScanner> { error("No scanner") }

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
        ScanProblem.Unreadable -> Note("That card could not be read. Try again.", LocalColors.current.bad)
        is ScanProblem.CameraUnavailable -> Note(found.message, LocalColors.current.bad)
        is ScanProblem.ReaderNotSetUp ->
            Note("This card reader has not been set up yet.", LocalColors.current.warning, action = "Set up", onAction = onSetUpReader)
    }
}

/** The five places a teacher can always go. */
enum class Tab(val label: String, val icon: Int, val chosenIcon: Int) {
    HOME("Home", R.drawable.ic_home, R.drawable.ic_home_fill),
    REGISTER("Register", R.drawable.ic_fact_check, R.drawable.ic_fact_check_fill),
    INCIDENT("Incident", R.drawable.ic_flag, R.drawable.ic_flag_fill),
    LEARNERS("Learners", R.drawable.ic_groups, R.drawable.ic_groups_fill),
    MORE("More", R.drawable.ic_more_horiz, R.drawable.ic_more_horiz),
}

val LocalTabs = staticCompositionLocalOf<(Tab) -> Unit> { {} }

/** A short message that says something worked, and goes away by itself. */
class Notices {
    var text by mutableStateOf<String?>(null)
        private set
    private var last by mutableStateOf("")
    private var count by mutableIntStateOf(0)

    fun show(message: String) {
        text = message
        last = message
        count++
    }

    @Composable
    fun Show(modifier: Modifier) {
        LaunchedEffect(count) {
            delay(3000)
            text = null
        }
        AnimatedVisibility(text != null, modifier, enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.onSurface)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Glyph(R.drawable.ic_check, tint = MaterialTheme.colorScheme.surface, size = 20.dp)
                Text(last, color = MaterialTheme.colorScheme.surface, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

val LocalNotices = staticCompositionLocalOf { Notices() }

@Composable
fun Glyph(icon: Int, says: String? = null, tint: Color = MaterialTheme.colorScheme.primary, size: Dp = 24.dp) =
    Icon(painterResource(icon), says, Modifier.size(size), tint)

/**
 * A screen with a title, and a way back if [onBack] is given. The content scrolls unless it has its own list.
 * [dock] stays at the bottom, above the keyboard, so that the main button is never scrolled away.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Screen(
    title: String,
    onBack: (() -> Unit)? = null,
    subtitle: String? = null,
    tab: Tab? = null,
    scroll: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
    dock: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .heightIn(min = 60.dp).padding(start = if (onBack == null) 16.dp else 4.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) IconButton(onBack) { Glyph(R.drawable.ic_arrow_back, "Back", MaterialTheme.colorScheme.onSurface) }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                subtitle?.let { Muted(it) }
            }
            actions()
        }
        val scrolling = if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier
        val keyboard = if (dock == null) Modifier.imePadding() else Modifier
        Column(
            keyboard.weight(1f).fillMaxWidth().windowInsetsPadding(sides).then(scrolling)
                .padding(start = 16.dp, end = 16.dp, bottom = if (scroll) 16.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
        if (dock != null) {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val below = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                Column(
                    (if (tab == null) Modifier.windowInsetsPadding(below) else Modifier)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = dock,
                )
            }
        }
        if (tab != null && !WindowInsets.isImeVisible) TabBar(tab)
    }
}

@Composable
fun TabBar(chosen: Tab) {
    val go = LocalTabs.current
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
            Tab.entries.forEach { tab ->
                val on = tab == chosen
                NavigationBarItem(
                    selected = on,
                    onClick = { if (!on) go(tab) },
                    icon = { Icon(painterResource(if (on) tab.chosenIcon else tab.icon), null) },
                    label = { Text(tab.label, style = MaterialTheme.typography.labelSmall, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                )
            }
        }
    }
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)

@Composable
fun Heading(text: String) = Text(text, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium)

/** A white card with a thin border. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    padding: Dp = 16.dp,
    gap: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val press = if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)
    Column(
        modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium).then(press).padding(padding),
        verticalArrangement = Arrangement.spacedBy(gap),
        content = content,
    )
}

@Composable
fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: Int? = null) {
    Button(onClick, modifier.fillMaxWidth().height(54.dp), enabled, shape = MaterialTheme.shapes.medium) {
        icon?.let {
            Icon(painterResource(it), null, Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
        }
        Fitting(text, MaterialTheme.typography.titleMedium)
    }
}

@Composable
fun SecondButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: Int? = null,
    danger: Boolean = false,
) {
    val tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    OutlinedButton(
        onClick,
        modifier.fillMaxWidth().height(50.dp),
        enabled,
        shape = MaterialTheme.shapes.medium,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = tint),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        contentPadding = PaddingValues(horizontal = 10.dp),
    ) {
        icon?.let {
            Icon(painterResource(it), null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Fitting(text, MaterialTheme.typography.labelLarge)
    }
}

/** One line that gets a little smaller where there is no room, on small phones with large text. */
@Composable
fun Fitting(text: String, style: TextStyle) =
    Text(text, style = style, maxLines = 1, autoSize = TextAutoSize.StepBased(10.sp, style.fontSize, 0.5.sp))

/** An icon on a soft square, at the start of rows and tiles. */
@Composable
fun IconTile(icon: Int, tone: Tone? = null, size: Dp = 44.dp) {
    Box(
        Modifier.size(size).clip(MaterialTheme.shapes.small).background(tone?.soft ?: MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) { Glyph(icon, tint = tone?.strong ?: MaterialTheme.colorScheme.primary) }
}

@Composable
fun Pill(text: String, tone: Tone) = Text(
    text,
    Modifier.clip(RoundedCornerShape(50)).background(tone.soft).padding(horizontal = 10.dp, vertical = 4.dp),
    tone.strong,
    style = MaterialTheme.typography.labelMedium,
    maxLines = 1,
)

/** Something the teacher should know, with what to do about it next to it. */
@Composable
fun Note(text: String, tone: Tone, icon: Int = R.drawable.ic_warning, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(tone.soft)
            .padding(start = 12.dp, end = if (action == null) 12.dp else 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Glyph(icon, tint = tone.strong, size = 22.dp)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        action?.let { TextButton(onAction) { Text(it, style = MaterialTheme.typography.labelLarge) } }
    }
}

/** A row in a menu: an icon, what it is, and what stands behind it. */
@Composable
fun MenuRow(icon: Int, title: String, subtitle: String, onClick: () -> Unit, tone: Tone? = null, trailing: @Composable () -> Unit = {
    Glyph(R.drawable.ic_chevron_right, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconTile(icon, tone, 42.dp)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Muted(subtitle)
        }
        trailing()
    }
}

@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    icon: Int? = null,
    trailing: (@Composable () -> Unit)? = null,
) = OutlinedTextField(
    value,
    onChange,
    modifier.fillMaxWidth(),
    label = { Text(label) },
    leadingIcon = icon?.let { { Glyph(it, tint = MaterialTheme.colorScheme.onSurfaceVariant) } },
    trailingIcon = trailing,
    singleLine = singleLine,
    maxLines = if (singleLine) 1 else 3,
    shape = MaterialTheme.shapes.small,
    colors = fieldColors(),
)

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** Search with the class next to it and a button for reading a card, all in two short lines. */
@Composable
fun SearchBox(value: String, onChange: (String) -> Unit, hint: String, camera: Boolean, onCamera: (() -> Unit)?) = OutlinedTextField(
    value,
    onChange,
    Modifier.fillMaxWidth(),
    placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    leadingIcon = { Glyph(R.drawable.ic_search, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
    trailingIcon = {
        Row {
            if (value.isNotEmpty()) {
                IconButton({ onChange("") }) { Glyph(R.drawable.ic_close, "Clear", MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (onCamera != null) {
                IconButton(onCamera) {
                    Glyph(if (camera) R.drawable.ic_expand_less else R.drawable.ic_qr_code_scanner, if (camera) "Stop camera" else "Scan with camera")
                }
            }
        }
    },
    singleLine = true,
    shape = MaterialTheme.shapes.medium,
    colors = fieldColors(),
)

/** The closed state of anything that opens a list of choices. */
@Composable
fun ChoiceField(label: String, value: String?, onClick: () -> Unit, modifier: Modifier = Modifier, hint: String = "Choose", icon: Int? = null) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 58.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
            .clickable(role = Role.DropdownList, onClick = onClick).padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        icon?.let { Glyph(it, size = 22.dp) }
        Column(Modifier.weight(1f)) {
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            Text(
                value ?: hint,
                color = if (value == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Glyph(R.drawable.ic_expand_more, tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun <T> Dropdown(
    label: String,
    chosen: T,
    options: List<T>,
    text: (T) -> String,
    onChoose: (T) -> Unit,
    modifier: Modifier = Modifier,
    icon: Int? = null,
    small: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        if (small) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primaryContainer)
                    .clickable(onClickLabel = label, role = Role.DropdownList) { open = true }
                    .heightIn(min = 44.dp).widthIn(max = 190.dp).padding(start = 16.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text(chosen),
                    Modifier.weight(1f, fill = false),
                    MaterialTheme.colorScheme.onPrimaryContainer,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Glyph(R.drawable.ic_expand_more)
            }
        } else {
            ChoiceField(label, text(chosen), { open = true }, icon = icon)
        }
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 380.dp).widthIn(min = 170.dp)) {
            options.forEach { option ->
                val on = option == chosen
                DropdownMenuItem(
                    {
                        Text(
                            text(option),
                            color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            style = if (on) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                        )
                    },
                    {
                        open = false
                        onChoose(option)
                    },
                    trailingIcon = if (on) ({ Glyph(R.drawable.ic_check, size = 20.dp) }) else null,
                )
            }
        }
    }
}

/** Two or three choices side by side. */
@Composable
fun <T> Segments(options: List<T>, chosen: T?, text: (T) -> String, onChoose: (T) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant).padding(4.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { option ->
            val on = option == chosen
            Box(
                Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(9.dp))
                    .background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .selectable(on, role = Role.Tab) { onChoose(option) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text(option),
                    color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * A question or choice that slides up from the bottom, within reach of a thumb. It is drawn inside the activity and
 * not as a window of its own, so the lock covers it and card readers still reach the app while it is open.
 * [dock] stays in sight when the rest is too long for the screen.
 */
@Composable
fun Overlay(
    onDismiss: () -> Unit,
    dock: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val shown = remember { MutableTransitionState(false) }.apply { targetState = true }
    // Touches are caught without "clickable", which would make a screen reader read the whole question as one button.
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
            .pointerInput(onDismiss) { detectTapGestures { onDismiss() } }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(shown, enter = slideInVertically { it }) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    // Catches touches, so that pressing beside a button does not close the question.
                    .pointerInput(Unit) { detectTapGestures {} }
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier.padding(top = 10.dp).size(36.dp, 4.dp).clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.outlineVariant).align(Alignment.CenterHorizontally),
                )
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content,
                )
                dock?.invoke(this)
            }
        }
    }
}

@Composable
fun Confirm(title: String, text: String, yes: String, onYes: () -> Unit, onNo: () -> Unit) {
    Overlay(onNo, dock = {
        MainButton(yes, onYes)
        SecondButton("Cancel", onNo)
    }) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(text, style = MaterialTheme.typography.bodyMedium)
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
        modifier.size(size).clip(RoundedCornerShape(size / 3.4f)).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image == null) {
            Text(
                name.split(' ').mapNotNull { it.firstOrNull() }.take(2).joinToString(""),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontSize = (size.value * 0.36f).sp,
                fontWeight = FontWeight.SemiBold,
            )
        } else {
            Image(image.asImageBitmap(), "Photo of $name", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

/** Photo, name and class, for lists and choices. */
@Composable
fun LearnerRow(
    school: School,
    learner: LearnerId,
    onClick: (() -> Unit)?,
    size: Dp = 42.dp,
    detail: String? = null,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Photo(learner, school.name(learner), size)
        Column(Modifier.weight(1f)) {
            Text(
                school.name(learner),
                style = if (size > 60.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            (detail ?: school.classOf(learner))?.takeIf { it.isNotEmpty() }?.let { Muted(it) }
        }
        trailing()
    }
}

/** A list of learners to choose from by their photos, for a card that could belong to several. */
@Composable
fun ChooseByPhoto(school: School, learners: Collection<LearnerId>, onChoose: (LearnerId) -> Unit, onCancel: () -> Unit) {
    Overlay(onCancel) {
        Text("Which learner is this?", style = MaterialTheme.typography.titleLarge)
        Muted("This card could belong to more than one learner. Look at the photos.")
        school.sorted(learners).forEach { LearnerRow(school, it, { onChoose(it) }, size = 88.dp) }
        SecondButton("Cancel", onCancel)
    }
}

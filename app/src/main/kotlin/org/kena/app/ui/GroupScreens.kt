package org.kena.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlinx.coroutines.launch
import org.kena.app.R
import org.kena.core.GroupId
import org.kena.core.LearnerId
import org.kena.core.Payload
import org.kena.core.ScanResult

/** Subject groups. Register classes come from the school's records and cannot be changed here. */
@Composable
fun GroupsScreen(onBack: () -> Unit, onOpen: (GroupId?) -> Unit) {
    val school = rememberSchool() ?: return
    Screen("My groups", onBack, dock = { MainButton("New group", { onOpen(null) }, icon = R.drawable.ic_add) }) {
        val groups = school.groups.filter { !it.registerClass && it.active }.inOrder()
        if (groups.isEmpty()) {
            Panel { Muted("No subject groups yet. Make one by scanning your first lesson.") }
        } else {
            Panel(padding = 0.dp, gap = 0.dp) {
                groups.forEachIndexed { i, group ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    MenuRow(R.drawable.ic_groups, group.name, "${school.members(group.id).size} learners", { onOpen(group.id) })
                }
            }
        }
    }
}

@Composable
fun GroupEditScreen(group: GroupId?, onBack: () -> Unit, onSetUpReader: () -> Unit) {
    val app = LocalApp.current
    val scanner = LocalScanner.current
    val notices = LocalNotices.current
    val school = rememberSchool() ?: return
    val existing = group?.let(school::group)
    val id = rememberSaveable { group?.value ?: UUID.randomUUID().toString() }
    var name by rememberSaveable { mutableStateOf(existing?.name.orEmpty()) }
    var members by rememberSaveable { mutableStateOf(existing?.members?.map { it.value }.orEmpty()) }
    var search by rememberSaveable { mutableStateOf("") }
    var camera by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var choices by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var changed by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }

    fun add(learner: LearnerId) {
        if (learner.value in members) {
            message = "${school.name(learner)} is already in the group."
        } else {
            members = members + learner.value
            changed = true
            message = "${school.name(learner)} added."
        }
    }
    OnScan { card ->
        when (val result = school.directory.find(card)) {
            is ScanResult.Found -> add(result.learner)
            is ScanResult.Ambiguous -> choices = result.learners.map { it.value }
            is ScanResult.Blocked -> message = "Blocked card. It was ${school.name(result.learner)}'s."
            ScanResult.Unknown -> message = "This card is not linked to anyone."
        }
    }

    Screen(
        if (group == null) "New group" else "Edit group",
        { if (changed) leaving = true else onBack() },
        scroll = false,
        dock = {
            MainButton(
                if (members.isEmpty()) "Save group" else "Save group (${members.size})",
                {
                    val saved = Payload.GroupSaved(GroupId(id), name.trim(), members.map(::LearnerId))
                    app.scope.launch { app.recorder.record(saved) }
                    notices.show("Group saved")
                    onBack()
                },
                enabled = name.isNotBlank() && members.isNotEmpty(),
                icon = R.drawable.ic_check,
            )
        },
    ) {
        val matches = if (search.isBlank()) emptyList() else school.search(search).filter { it.id.value !in members }
        Field(name, {
            name = it.take(60)
            changed = true
        }, "Group name, for example Grade 10 Maths")
        SearchBox(search, { search = it }, "Add by name or class", camera) { camera = !camera }
        if (camera) scanner.CameraPreview(Modifier.fillMaxWidth().height(170.dp).clip(MaterialTheme.shapes.medium))
        ScanProblems(onSetUpReader)
        if (message.isNotEmpty()) Note(message, LocalColors.current.neutral, R.drawable.ic_groups)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surface),
            contentPadding = PaddingValues(horizontal = 12.dp),
        ) {
            items(matches.take(30), key = { "add:" + it.id.value }) { pupil ->
                LearnerRow(school, pupil.id, { add(pupil.id) }) { Glyph(R.drawable.ic_add, "Add") }
            }
            item { Text("In this group: ${members.size}", Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.titleMedium) }
            items(school.sorted(members.map(::LearnerId)), key = { it.value }) { learner ->
                LearnerRow(school, learner, null) {
                    IconButton({
                        members = members - learner.value
                        changed = true
                    }) { Glyph(R.drawable.ic_close, "Remove ${school.name(learner)}", MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }

    choices?.let { ids ->
        ChooseByPhoto(
            school,
            ids.map(::LearnerId),
            onChoose = {
                choices = null
                add(it)
            },
            onCancel = { choices = null },
        )
    }
    // The system back gesture must not throw away a group someone has just scanned in.
    androidx.activity.compose.BackHandler(changed && !leaving && choices == null) { leaving = true }
    if (leaving) {
        Confirm("Leave without saving?", "Your changes to this group will be lost.", "Leave", onBack, { leaving = false })
    }
}

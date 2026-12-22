package org.kena.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlinx.coroutines.launch
import org.kena.core.GroupId
import org.kena.core.LearnerId
import org.kena.core.Payload
import org.kena.core.ScanResult

/** Subject groups. Register classes come from the school's records and cannot be changed here. */
@Composable
fun GroupsScreen(onBack: () -> Unit, onOpen: (GroupId?) -> Unit) {
    val school = rememberSchool() ?: return
    Screen("My groups", onBack, scroll = false) {
        Button({ onOpen(null) }, Modifier.fillMaxWidth()) { Text("New group") }
        val groups = school.groups.filter { !it.registerClass && it.active }
        if (groups.isEmpty()) Text("No subject groups yet. Make one by scanning your first lesson.")
        LazyColumn(Modifier.weight(1f)) {
            items(groups, key = { it.id.value }) { group ->
                Text(
                    "${group.name} (${school.members(group.id).size})",
                    Modifier.fillMaxWidth().clickable { onOpen(group.id) }.padding(vertical = 14.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
                HorizontalDivider()
            }
        }
    }
}

@Composable
fun GroupEditScreen(group: GroupId?, onBack: () -> Unit, onSetUpReader: () -> Unit) {
    val app = LocalApp.current
    val scanner = LocalScanner.current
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

    Screen(if (group == null) "New group" else "Edit group", { if (changed) leaving = true else onBack() }, scroll = false) {
        val matches = if (search.isBlank()) emptyList() else school.search(search).filter { it.id.value !in members }
        LazyColumn(Modifier.weight(1f)) {
            item {
                OutlinedTextField(
                    name,
                    {
                        name = it.take(60)
                        changed = true
                    },
                    Modifier.fillMaxWidth(),
                    label = { Text("Group name, for example Grade 10 Maths") },
                    singleLine = true,
                )
                OutlinedButton({ camera = !camera }) { Text(if (camera) "Stop camera" else "Scan with camera") }
                if (camera) scanner.CameraPreview(Modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(1.5f))
                ScanProblems(onSetUpReader)
                if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    search,
                    { search = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("Add by name or class") },
                    singleLine = true,
                )
            }
            items(matches.take(30), key = { "add:" + it.id.value }) { pupil ->
                LearnerRow(school, pupil.id, { add(pupil.id) }, trailing = "Add")
            }
            item { Text("In this group: ${members.size}", style = MaterialTheme.typography.titleMedium) }
            items(school.sorted(members.map(::LearnerId)), key = { it.value }) { learner ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f)) { LearnerRow(school, learner, {}) }
                    TextButton({
                        members = members - learner.value
                        changed = true
                    }) { Text("Remove") }
                }
            }
        }
        Button(
            {
                val saved = Payload.GroupSaved(GroupId(id), name.trim(), members.map(::LearnerId))
                app.scope.launch { app.recorder.record(saved) }
                onBack()
            },
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            enabled = name.isNotBlank() && members.isNotEmpty(),
        ) { Text("Save group") }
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

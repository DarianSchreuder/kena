package org.kena.app.scan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.kena.core.LfFormat

@Composable
internal fun ReaderSetupScreen(
    state: ReaderSetupState,
    modifier: Modifier,
    onChoose: (LfFormat) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Set up a card reader", style = MaterialTheme.typography.headlineSmall)
        if (state.isQrScanner) {
            Text("This reader scans QR codes. It is ready to use and needs no setting up.")
            Button(onClick = onCancel) { Text("Done") }
            return@Column
        }
        state.note?.let { Text(text(it), color = MaterialTheme.colorScheme.error) }
        val last = state.reads.lastOrNull()
        val only = state.options.singleOrNull()
        when {
            last == null -> Text("Plug in or connect the reader. Then hold a card to it.")
            only != null -> Text(
                "Kena now understands this reader. The last card's number is ${printedNumbers(only, last)}. " +
                    "If that matches the number printed on the card, or nothing is printed on it, tap Save.",
            )
            !state.mustChoose -> Text(
                "Card read. Now hold a different card to the reader " +
                    "(${state.reads.size} of ${ReaderSetupState.CARDS_BEFORE_CHOOSING}).",
            )
            else -> {
                Text(
                    "Look at the number printed on the card you used last. Choose the line that matches it, " +
                        "then tap Save. You can also try another card. If no line matches, tap Cancel.",
                )
                state.options.sorted().forEach { format ->
                    Row(
                        Modifier.fillMaxWidth()
                            .selectable(state.chosen == format, role = Role.RadioButton) { onChoose(format) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(state.chosen == format, onClick = null)
                        Text("The card shows ${printedNumbers(format, last)}", Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onSave, enabled = state.toSave != null) { Text("Save") }
            OutlinedButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

private fun text(note: ReaderSetupState.Note) = when (note) {
    ReaderSetupState.Note.NOT_A_CARD -> "That was not a card number. Try the card again."
    ReaderSetupState.Note.OTHER_READER -> "That came from another reader. Use one reader at a time."
    ReaderSetupState.Note.SAME_CARD -> "That card was already used. Take a different one."
    ReaderSetupState.Note.CARDS_DISAGREE -> "Those cards did not read the same way. Start again with any card."
    ReaderSetupState.Note.NO_ENTER ->
        "The reader did not press Enter after the number. Turn on Enter in the reader's settings, then try again."
}

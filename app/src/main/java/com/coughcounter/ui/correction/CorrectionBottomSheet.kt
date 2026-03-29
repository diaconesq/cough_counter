package com.coughcounter.ui.correction

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.domain.EventType
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private const val NOTE_MAX_LENGTH = 500

/**
 * Modal bottom sheet that allows the user to correct an event's timestamp and/or note,
 * or to delete the event entirely.
 *
 * @param event         The event being corrected.
 * @param onDismiss     Called when the sheet is dismissed without saving.
 * @param onSave        Called with (newTimestampMs, newNote) when the user taps Save.
 *                      [newTimestampMs] is null when the time was not changed.
 * @param onDelete      Called when the user confirms deletion.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CorrectionBottomSheet(
    event: CoughEvent,
    onDismiss: () -> Unit,
    onSave: (newTimestampMs: Long?, newNote: String?) -> Unit,
    onDelete: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    // ── local state ────────────────────────────────────────────────────────────

    val originalZdt: ZonedDateTime = Instant.ofEpochMilli(event.detectedAtEpochMs)
        .atZone(ZoneId.systemDefault())

    val timePickerState = rememberTimePickerState(
        initialHour = originalZdt.hour,
        initialMinute = originalZdt.minute,
        is24Hour = true,
    )

    var noteText by remember { mutableStateOf(event.note ?: "") }
    var showTimePicker by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    val displayedTime = remember(timePickerState.hour, timePickerState.minute) {
        String.format("%02d:%02d", timePickerState.hour, timePickerState.minute)
    }

    fun dismiss() {
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }

    // ── time picker dialog ────────────────────────────────────────────────────
    if (showTimePicker) {
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            confirmButton = {
                TextButton(onClick = { showTimePicker = false }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) { Text("Cancel") }
            },
            text = { TimePicker(state = timePickerState) },
        )
    }

    // ── delete confirmation dialog ────────────────────────────────────────────
    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete event?") },
            text = { Text("This event will be removed from your daily count.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        dismiss()
                        onDelete()
                    },
                    modifier = Modifier.testTag("delete_confirm_button"),
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") }
            },
        )
    }

    // ── bottom sheet ──────────────────────────────────────────────────────────
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("correction_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Edit Event",
                style = MaterialTheme.typography.titleLarge,
            )

            // Event type badge
            val typeLabel = if (event.eventType == EventType.COUGH) "COUGH" else "THROAT CLEAR"
            Text(
                text = typeLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )

            // Timestamp editor
            OutlinedTextField(
                value = displayedTime,
                onValueChange = {},
                readOnly = true,
                label = { Text("Time") },
                trailingIcon = {
                    TextButton(onClick = { showTimePicker = true }) { Text("Edit") }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("time_field"),
            )

            // Note editor with char counter
            OutlinedTextField(
                value = noteText,
                onValueChange = { if (it.length <= NOTE_MAX_LENGTH) noteText = it },
                label = { Text("Note (optional)") },
                supportingText = { Text("${noteText.length} / $NOTE_MAX_LENGTH") },
                singleLine = false,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Default,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("note_field"),
            )

            Spacer(Modifier.height(8.dp))

            // Save / Cancel
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = ::dismiss,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("cancel_button"),
                ) { Text("Cancel") }

                Button(
                    onClick = {
                        // Compute new timestamp only if time actually changed
                        val newHour = timePickerState.hour
                        val newMinute = timePickerState.minute
                        val timeChanged = newHour != originalZdt.hour || newMinute != originalZdt.minute
                        val newTimestampMs: Long? = if (timeChanged) {
                            originalZdt
                                .withHour(newHour)
                                .withMinute(newMinute)
                                .withSecond(0)
                                .withNano(0)
                                .toInstant()
                                .toEpochMilli()
                        } else null

                        val newNote = noteText.ifBlank { null }
                        onSave(newTimestampMs, newNote)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("save_button"),
                ) { Text("Save") }
            }

            // Delete button
            Button(
                onClick = { showDeleteConfirm = true },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("delete_button"),
            ) {
                Text("Delete Event")
            }
        }
    }
}

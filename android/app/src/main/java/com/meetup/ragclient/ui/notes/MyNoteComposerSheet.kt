package com.meetup.ragclient.ui.notes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.meetup.ragclient.domain.logic.MAX_USER_NOTE_CHARS
import com.meetup.ragclient.domain.logic.NoteValidationResult
import com.meetup.ragclient.domain.logic.validateUserNote
import com.meetup.ragclient.domain.model.UserNote

/**
 * Bottom sheet for creating or replacing the user's 24h note (AC11, V9).
 * Enforces 1..100 trimmed code points via [validateUserNote].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MyNoteComposerSheet(
    existingNote: UserNote? = null,
    isSubmitting: Boolean = false,
    errorMessage: String? = null,
    onPost: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by rememberSaveable(existingNote?.id) { mutableStateOf("") }
    val validation = remember(text) { validateUserNote(text) }
    val trimmedCount = remember(text) {
        val trimmed = text.trim()
        trimmed.codePointCount(0, trimmed.length)
    }

    val isTooLong = validation is NoteValidationResult.TooLong
    val isWhitespaceOnly = text.isNotEmpty() && validation is NoteValidationResult.Empty

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (existingNote != null) "Replace your note" else "Share a note",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )

            if (existingNote != null) {
                Text(
                    text = "Posting replaces your current note: \"${existingNote.body}\"",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("What's on your mind?") },
                placeholder = { Text("Up to 100 characters...") },
                enabled = !isSubmitting,
                isError = isTooLong || isWhitespaceOnly,
                minLines = 2,
                maxLines = 4,
                shape = RoundedCornerShape(14.dp),
                supportingText = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val hintText = when {
                            validation is NoteValidationResult.TooLong ->
                                "Exceeds $MAX_USER_NOTE_CHARS characters (${validation.actualChars}/$MAX_USER_NOTE_CHARS)"
                            isWhitespaceOnly -> "Note cannot be blank spaces"
                            else -> "Lasts 24h; characters you've chatted with may reply"
                        }
                        Text(
                            text = hintText,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "$trimmedCount/$MAX_USER_NOTE_CHARS",
                            color = if (isTooLong) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            fontWeight = if (isTooLong) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            if (errorMessage != null) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !isSubmitting,
                ) {
                    Text("Cancel")
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (validation is NoteValidationResult.Valid) {
                            onPost(validation.normalizedBody)
                        }
                    },
                    enabled = validation is NoteValidationResult.Valid && !isSubmitting,
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text("Post")
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

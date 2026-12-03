package com.meetup.ragclient.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meetup.ragclient.domain.model.ChatMessage
import com.meetup.ragclient.ui.theme.ChatTheme

private val REPORT_PRESET_REASONS = listOf(
    "Inappropriate or offensive content",
    "Harassment or unsafe behavior",
    "Broken character or gibberish",
    "Privacy or personal data concern",
    "Other",
)

/**
 * Bottom sheet for reporting a confirmed assistant message (AC12b / spec R3).
 * Supports preset reasons and custom details (1..500 trimmed characters).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportReplySheet(
    targetMessage: ChatMessage,
    isSubmitting: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    val palette = ChatTheme.palette
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedPreset by remember(targetMessage.key) {
        mutableStateOf(REPORT_PRESET_REASONS.first())
    }
    var customDetails by remember(targetMessage.key) { mutableStateOf("") }

    val resolvedReason = buildReportReason(
        preset = selectedPreset,
        details = customDetails,
    )
    val isOtherSelected = selectedPreset == "Other"
    val canSubmit = !isSubmitting &&
        resolvedReason.length in 1..ChatViewModel.MAX_REPORT_REASON_CHARS &&
        (!isOtherSelected || customDetails.trim().isNotEmpty())

    val previewText = targetMessage.rawText
        .ifBlank { targetMessage.segments.joinToString(" ") { it.text } }
        .trim()

    ModalBottomSheet(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        sheetState = sheetState,
        containerColor = palette.surfaceElevated,
        contentColor = palette.textPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Flag,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Report this reply",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                )
            }

            if (previewText.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = palette.surface,
                    border = BorderStroke(1.dp, palette.divider),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = previewText,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                REPORT_PRESET_REASONS.forEach { reason ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !isSubmitting) {
                                selectedPreset = reason
                            }
                            .padding(vertical = 4.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selectedPreset == reason,
                            onClick = { if (!isSubmitting) selectedPreset = reason },
                            enabled = !isSubmitting,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = reason,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary,
                        )
                    }
                }
            }

            OutlinedTextField(
                value = customDetails,
                onValueChange = { updated ->
                    customDetails = updated.take(ChatViewModel.MAX_REPORT_REASON_CHARS)
                },
                enabled = !isSubmitting,
                label = {
                    Text(
                        text = if (isOtherSelected) {
                            "Describe the issue (required)"
                        } else {
                            "Additional details (optional)"
                        },
                    )
                },
                supportingText = {
                    Text(
                        text = "${resolvedReason.length}/${ChatViewModel.MAX_REPORT_REASON_CHARS}",
                        color = palette.textMuted,
                    )
                },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isSubmitting,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Cancel")
                }

                Button(
                    onClick = { onSubmit(resolvedReason) },
                    enabled = canSubmit,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onAccent,
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = palette.onAccent,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text("Submit report")
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

internal fun buildReportReason(preset: String, details: String): String {
    val trimmedDetails = details.trim()
    val raw = when {
        preset == "Other" -> trimmedDetails
        trimmedDetails.isNotEmpty() -> "$preset — $trimmedDetails"
        else -> preset
    }
    return raw.take(ChatViewModel.MAX_REPORT_REASON_CHARS).trim()
}

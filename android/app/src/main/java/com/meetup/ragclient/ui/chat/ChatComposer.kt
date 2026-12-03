package com.meetup.ragclient.ui.chat

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.meetup.ragclient.domain.model.UploadedImage
import com.meetup.ragclient.ui.theme.ChatTheme

/**
 * Bottom message composer with system Photo Picker integration (AC8), pending image
 * preview + removal, `maxInputChars` enforcement, and `imePadding` support (V13).
 */
@Composable
fun ChatComposer(
    characterName: String?,
    inputText: String,
    maxInputChars: Int,
    pendingImage: UploadedImage?,
    pendingImageUri: Uri?,
    isUploadingImage: Boolean,
    isStreaming: Boolean,
    isSessionReady: Boolean,
    onInputTextChanged: (String) -> Unit,
    onImagePicked: (Uri) -> Unit,
    onClearPendingImage: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = ChatTheme.palette
    val pickPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            onImagePicked(uri)
        }
    }

    val hasPendingMedia = pendingImageUri != null || pendingImage != null || isUploadingImage
    val canSend = isSessionReady &&
        !isUploadingImage &&
        !isStreaming &&
        (inputText.isNotBlank() || pendingImage != null)
    val showCounter = maxInputChars > 0 && inputText.length >= (maxInputChars * 0.85).toInt()

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding(),
        color = palette.surface,
        tonalElevation = 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 1.dp, color = palette.divider)

            AnimatedVisibility(visible = hasPendingMedia) {
                PendingImageStrip(
                    imageUri = pendingImageUri,
                    isUploading = isUploadingImage,
                    onRemove = onClearPendingImage,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    onClick = {
                        pickPhotoLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    enabled = isSessionReady && !isUploadingImage && !isStreaming,
                    modifier = Modifier.size(42.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AddPhotoAlternate,
                        contentDescription = "Attach photo",
                        tint = if (isSessionReady && !isUploadingImage && !isStreaming) {
                            palette.textSecondary
                        } else {
                            palette.textMuted.copy(alpha = 0.45f)
                        },
                    )
                }

                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(22.dp),
                    color = palette.composerBackground,
                    border = BorderStroke(1.dp, palette.composerBorder),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            if (inputText.isEmpty()) {
                                val placeholder = if (!characterName.isNullOrBlank()) {
                                    "Message $characterName…"
                                } else {
                                    "Message…"
                                }
                                Text(
                                    text = placeholder,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = palette.composerPlaceholder,
                                )
                            }
                            BasicTextField(
                                value = inputText,
                                onValueChange = { updated ->
                                    onInputTextChanged(updated.take(maxInputChars.coerceAtLeast(1)))
                                },
                                modifier = Modifier.fillMaxWidth(),
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = palette.textPrimary,
                                ),
                                cursorBrush = SolidColor(palette.accent),
                                maxLines = 5,
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Sentences,
                                    imeAction = ImeAction.Default,
                                ),
                            )
                        }

                        if (showCounter) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "${inputText.length}/$maxInputChars",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (inputText.length >= maxInputChars) {
                                    palette.errorText
                                } else {
                                    palette.textMuted
                                },
                            )
                        }
                    }
                }

                Surface(
                    onClick = onSend,
                    enabled = canSend,
                    shape = CircleShape,
                    color = if (canSend) {
                        palette.sendButtonBackground
                    } else {
                        palette.surfaceVariant
                    },
                    modifier = Modifier.size(42.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Send message",
                            tint = if (canSend) {
                                palette.sendButtonForeground
                            } else {
                                palette.textMuted.copy(alpha = 0.6f)
                            },
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingImageStrip(
    imageUri: Uri?,
    isUploading: Boolean,
    onRemove: () -> Unit,
) {
    val palette = ChatTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (imageUri != null) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(imageUri)
                        .crossfade(true)
                        .build(),
                    contentDescription = "Selected photo preview",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Image,
                    contentDescription = null,
                    tint = palette.textSecondary,
                )
            }
            if (isUploading) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(palette.background.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = palette.accent,
                    )
                }
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (isUploading) "Checking & uploading photo…" else "Photo attached",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textPrimary,
            )
            Text(
                text = if (isUploading) "Please wait before sending" else "Ready to send with your message",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted,
            )
        }

        IconButton(
            onClick = onRemove,
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Remove attached photo",
                tint = palette.textSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

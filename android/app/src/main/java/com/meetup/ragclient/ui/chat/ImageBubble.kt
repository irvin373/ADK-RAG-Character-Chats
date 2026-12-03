package com.meetup.ragclient.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.meetup.ragclient.domain.model.MessageRole
import com.meetup.ragclient.ui.theme.ChatTheme

/** Image attachment bubble backed by a signed Supabase Storage URL (V10, AC8). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ImageBubble(
    role: MessageRole,
    signedUrl: String?,
    width: Int?,
    height: Int?,
    isPending: Boolean,
    hasFailed: Boolean,
    canReport: Boolean,
    onRetryUrl: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = ChatTheme.palette
    val haptic = LocalHapticFeedback.current
    val isUser = role == MessageRole.USER
    val shape = RoundedCornerShape(18.dp)

    val aspectRatio = if (width != null && height != null && width > 0 && height > 0) {
        (width.toFloat() / height.toFloat()).coerceIn(0.65f, 1.75f)
    } else {
        4f / 3f
    }

    val bubbleAlpha by animateFloatAsState(
        targetValue = if (isPending) 0.85f else 1f,
        animationSpec = tween(durationMillis = 220),
        label = "imageBubbleAlpha",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Surface(
            shape = shape,
            color = palette.surfaceVariant,
            border = BorderStroke(1.dp, palette.assistantBubbleBorder),
            modifier = Modifier
                .widthIn(max = 248.dp)
                .aspectRatio(aspectRatio)
                .alpha(bubbleAlpha)
                .clip(shape)
                .then(
                    if (canReport) {
                        Modifier.combinedClickable(
                            onClick = { if (hasFailed) onRetryUrl() },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onLongPress()
                            },
                            onLongClickLabel = "Report this reply",
                        )
                    } else if (hasFailed) {
                        Modifier.clickable(onClick = onRetryUrl)
                    } else {
                        Modifier
                    },
                ),
        ) {
            when {
                signedUrl != null -> {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(signedUrl)
                            .crossfade(true)
                            .build(),
                        contentDescription = "Chat image attachment",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                hasFailed -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BrokenImage,
                            contentDescription = "Failed to load image",
                            tint = palette.textMuted,
                            modifier = Modifier.size(26.dp),
                        )
                        Text(
                            text = "Tap to reload photo",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }

                else -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                            color = palette.accent,
                        )
                    }
                }
            }
        }
    }
}

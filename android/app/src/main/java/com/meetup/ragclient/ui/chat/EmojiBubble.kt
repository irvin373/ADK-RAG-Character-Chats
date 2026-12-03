package com.meetup.ragclient.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meetup.ragclient.domain.model.MessageRole

/** Large frameless bubble for messages consisting of 1..3 standalone emojis. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EmojiBubble(
    text: String,
    role: MessageRole,
    isPending: Boolean,
    canReport: Boolean,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val isUser = role == MessageRole.USER
    val emojiAlpha by animateFloatAsState(
        targetValue = if (isPending) 0.78f else 1f,
        animationSpec = tween(durationMillis = 220),
        label = "emojiBubbleAlpha",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Text(
            text = text,
            fontSize = 38.sp,
            lineHeight = 44.sp,
            modifier = Modifier
                .alpha(emojiAlpha)
                .clip(RoundedCornerShape(14.dp))
                .then(
                    if (canReport) {
                        Modifier.combinedClickable(
                            onClick = {},
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onLongPress()
                            },
                            onLongClickLabel = "Report this reply",
                        )
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

package com.meetup.ragclient.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.meetup.ragclient.domain.model.MessageRole
import com.meetup.ragclient.ui.theme.ChatTheme

/** Speech bubble for spoken dialogue segments (user right-aligned, character left-aligned). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(
    text: String,
    role: MessageRole,
    isPending: Boolean,
    isFirstInGroup: Boolean,
    isLastInGroup: Boolean,
    canReport: Boolean,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = ChatTheme.palette
    val haptic = LocalHapticFeedback.current
    val isUser = role == MessageRole.USER

    val bubbleAlpha by animateFloatAsState(
        targetValue = if (isPending) 0.82f else 1f,
        animationSpec = tween(durationMillis = 220),
        label = "pendingBubbleAlpha",
    )

    val largeCorner = 20.dp
    val tightCorner = 6.dp
    val shape = if (isUser) {
        RoundedCornerShape(
            topStart = largeCorner,
            topEnd = if (isFirstInGroup) largeCorner else tightCorner,
            bottomStart = largeCorner,
            bottomEnd = if (isLastInGroup) tightCorner else tightCorner,
        )
    } else {
        RoundedCornerShape(
            topStart = if (isFirstInGroup) largeCorner else tightCorner,
            topEnd = largeCorner,
            bottomStart = if (isLastInGroup) tightCorner else tightCorner,
            bottomEnd = largeCorner,
        )
    }

    val topPadding = if (isFirstInGroup) 6.dp else 2.dp
    val bottomPadding = if (isLastInGroup) 2.dp else 1.dp

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = topPadding, bottom = bottomPadding),
        contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Surface(
            shape = shape,
            color = if (isUser) palette.userBubble else palette.assistantBubble,
            border = if (isUser) null else BorderStroke(1.dp, palette.assistantBubbleBorder),
            modifier = Modifier
                .widthIn(max = 304.dp)
                .alpha(bubbleAlpha)
                .clip(shape)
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
                ),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (isUser) palette.userBubbleText else palette.assistantBubbleText,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

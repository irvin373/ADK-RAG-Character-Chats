package com.meetup.ragclient.ui.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.meetup.ragclient.ui.theme.ChatTheme

/** Animated 3-dot indicator shown while a character turn is streaming before the first delta arrives. */
@Composable
fun TypingIndicator(
    modifier: Modifier = Modifier,
) {
    val palette = ChatTheme.palette
    val transition = rememberInfiniteTransition(label = "typingDots")

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = 6.dp,
                bottomEnd = 20.dp,
            ),
            color = palette.assistantBubble,
            border = BorderStroke(1.dp, palette.assistantBubbleBorder),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(3) { index ->
                    val phase by transition.animateFloat(
                        initialValue = 0f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(
                                durationMillis = 520,
                                delayMillis = index * 140,
                            ),
                            repeatMode = RepeatMode.Reverse,
                        ),
                        label = "typingDot$index",
                    )
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .offset(y = (-3.5f * phase).dp)
                            .alpha(0.38f + 0.62f * phase)
                            .clip(CircleShape)
                            .background(palette.typingDot),
                    )
                }
            }
        }
    }
}

package com.meetup.ragclient.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color

private const val THEME_CROSSFADE_MS = 320

@Composable
private fun animatedColor(target: Color, label: String): Color {
    val value by animateColorAsState(
        targetValue = target,
        animationSpec = tween(durationMillis = THEME_CROSSFADE_MS),
        label = label,
    )
    return value
}

@Composable
private fun animateChatPalette(target: ChatPalette): ChatPalette = ChatPalette(
    isDark = target.isDark,
    background = animatedColor(target.background, "background"),
    surface = animatedColor(target.surface, "surface"),
    surfaceElevated = animatedColor(target.surfaceElevated, "surfaceElevated"),
    surfaceVariant = animatedColor(target.surfaceVariant, "surfaceVariant"),
    textPrimary = animatedColor(target.textPrimary, "textPrimary"),
    textSecondary = animatedColor(target.textSecondary, "textSecondary"),
    textMuted = animatedColor(target.textMuted, "textMuted"),
    accent = animatedColor(target.accent, "accent"),
    onAccent = animatedColor(target.onAccent, "onAccent"),
    userBubble = animatedColor(target.userBubble, "userBubble"),
    userBubbleText = animatedColor(target.userBubbleText, "userBubbleText"),
    assistantBubble = animatedColor(target.assistantBubble, "assistantBubble"),
    assistantBubbleBorder = animatedColor(target.assistantBubbleBorder, "assistantBubbleBorder"),
    assistantBubbleText = animatedColor(target.assistantBubbleText, "assistantBubbleText"),
    narrationText = animatedColor(target.narrationText, "narrationText"),
    narrationAccent = animatedColor(target.narrationAccent, "narrationAccent"),
    noteQuoteBackground = animatedColor(target.noteQuoteBackground, "noteQuoteBackground"),
    noteQuoteAccent = animatedColor(target.noteQuoteAccent, "noteQuoteAccent"),
    noteQuoteText = animatedColor(target.noteQuoteText, "noteQuoteText"),
    composerBackground = animatedColor(target.composerBackground, "composerBackground"),
    composerBorder = animatedColor(target.composerBorder, "composerBorder"),
    composerPlaceholder = animatedColor(target.composerPlaceholder, "composerPlaceholder"),
    sendButtonBackground = animatedColor(target.sendButtonBackground, "sendButtonBackground"),
    sendButtonForeground = animatedColor(target.sendButtonForeground, "sendButtonForeground"),
    moodBadgeBackground = animatedColor(target.moodBadgeBackground, "moodBadgeBackground"),
    moodBadgeBorder = animatedColor(target.moodBadgeBorder, "moodBadgeBorder"),
    moodDotFallback = animatedColor(target.moodDotFallback, "moodDotFallback"),
    typingDot = animatedColor(target.typingDot, "typingDot"),
    seenMark = animatedColor(target.seenMark, "seenMark"),
    dayStamp = animatedColor(target.dayStamp, "dayStamp"),
    errorBackground = animatedColor(target.errorBackground, "errorBackground"),
    errorBorder = animatedColor(target.errorBorder, "errorBorder"),
    errorText = animatedColor(target.errorText, "errorText"),
    divider = animatedColor(target.divider, "divider"),
)

/** Convenience accessor for the active [ChatPalette] provided by [ChatTheme]. */
object ChatTheme {
    val palette: ChatPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalChatPalette.current
}

/**
 * Editorial Material 3 + chat palette theme supporting smooth animated crossfade
 * between warm obsidian dark mode and crisp warm ivory light mode (spec D6).
 */
@Composable
fun ChatTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val targetPalette = if (darkTheme) DarkChatPalette else LightChatPalette
    val palette = animateChatPalette(targetPalette)

    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = palette.surfaceElevated,
            onPrimaryContainer = palette.textPrimary,
            secondary = palette.narrationAccent,
            onSecondary = palette.onAccent,
            secondaryContainer = palette.surfaceVariant,
            onSecondaryContainer = palette.textPrimary,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceVariant,
            onSurfaceVariant = palette.textSecondary,
            surfaceContainerLowest = palette.background,
            surfaceContainerLow = palette.surface,
            surfaceContainer = palette.surfaceElevated,
            surfaceContainerHigh = palette.surfaceVariant,
            outline = palette.composerBorder,
            outlineVariant = palette.divider,
            error = palette.errorBorder,
            onError = palette.errorText,
            errorContainer = palette.errorBackground,
            onErrorContainer = palette.errorText,
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = palette.surfaceVariant,
            onPrimaryContainer = palette.textPrimary,
            secondary = palette.narrationAccent,
            onSecondary = palette.onAccent,
            secondaryContainer = palette.surface,
            onSecondaryContainer = palette.textPrimary,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceVariant,
            onSurfaceVariant = palette.textSecondary,
            surfaceContainerLowest = palette.surfaceElevated,
            surfaceContainerLow = palette.background,
            surfaceContainer = palette.surface,
            surfaceContainerHigh = palette.surfaceVariant,
            outline = palette.composerBorder,
            outlineVariant = palette.divider,
            error = palette.errorText,
            onError = Color.White,
            errorContainer = palette.errorBackground,
            onErrorContainer = palette.errorText,
        )
    }

    CompositionLocalProvider(LocalChatPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ChatTypography,
            content = content,
        )
    }
}

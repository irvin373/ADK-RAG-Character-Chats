package com.meetup.ragclient.ui.haptics

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat

/** Low-level platform haptic abstraction safe for JVM tests when no Android host exists. */
interface ChatHapticPerformer {
    fun performTick()
    fun performConfirm()
    fun performError()
}

object NoOpChatHapticPerformer : ChatHapticPerformer {
    override fun performTick() = Unit
    override fun performConfirm() = Unit
    override fun performError() = Unit
}

/**
 * Platform haptic performer combining [Vibrator] (when `VIBRATE` permission is granted),
 * [View.performHapticFeedback], and Compose [HapticFeedback]. All calls degrade safely
 * to no-ops in headless/test environments.
 */
class AndroidChatHapticPerformer(
    private val context: Context?,
    private val view: View?,
    private val hapticFeedback: HapticFeedback?,
) : ChatHapticPerformer {

    private val vibrator: Vibrator? by lazy { resolveVibrator(context) }

    override fun performTick() {
        if (tryVibrateTick()) return
        if (tryViewTick(HapticFeedbackConstants.CLOCK_TICK)) return
        runCatching { hapticFeedback?.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    }

    override fun performConfirm() {
        if (tryVibrateOneShot(durationMs = 14L, amplitude = 72)) return
        if (tryViewTick(HapticFeedbackConstants.CONTEXT_CLICK)) return
        runCatching { hapticFeedback?.performHapticFeedback(HapticFeedbackType.LongPress) }
    }

    override fun performError() {
        if (tryVibrateOneShot(durationMs = 24L, amplitude = 96)) return
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        if (tryViewTick(constant)) return
        runCatching { hapticFeedback?.performHapticFeedback(HapticFeedbackType.LongPress) }
    }

    private fun tryViewTick(feedbackConstant: Int): Boolean {
        val target = view ?: return false
        return runCatching {
            target.performHapticFeedback(feedbackConstant)
        }.getOrDefault(false)
    }

    private fun tryVibrateTick(): Boolean {
        val v = vibrator ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            } else {
                v.vibrate(VibrationEffect.createOneShot(8L, 48))
            }
            true
        }.getOrDefault(false)
    }

    private fun tryVibrateOneShot(durationMs: Long, amplitude: Int): Boolean {
        val v = vibrator ?: return false
        return runCatching {
            v.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
            true
        }.getOrDefault(false)
    }

    private fun resolveVibrator(ctx: Context?): Vibrator? {
        if (ctx == null) return null
        val granted = runCatching {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.VIBRATE) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) return null

        val instance = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = ctx.getSystemService(VibratorManager::class.java)
                manager?.defaultVibrator
            } else {
                ctx.getSystemService(Vibrator::class.java)
            }
        }.getOrNull()

        return instance?.takeIf { runCatching { it.hasVibrator() }.getOrDefault(false) }
    }
}

/**
 * Tick-per-word haptic controller for streamed character replies (spec section 6).
 * Throttles dense SSE chunk bursts so fast streams feel tactile without buzzing.
 */
class ChatHaptics(
    private val performer: ChatHapticPerformer = NoOpChatHapticPerformer,
    private val minTickIntervalMs: Long = DEFAULT_MIN_TICK_INTERVAL_MS,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var lastWordCount: Int = 0
    private var lastTickAtMs: Long = Long.MIN_VALUE

    /** Inspects accumulated cleaned streaming text and fires one tick when new words appear. */
    fun onStreamingText(cleanedText: String) {
        val currentWords = countSpokenWords(cleanedText)
        if (currentWords <= lastWordCount) return
        lastWordCount = currentWords

        val now = nowMs()
        if (lastTickAtMs == Long.MIN_VALUE || now - lastTickAtMs >= minTickIntervalMs) {
            lastTickAtMs = now
            performer.performTick()
        }
    }

    fun tickConfirm() {
        performer.performConfirm()
    }

    fun tickError() {
        performer.performError()
    }

    fun reset() {
        lastWordCount = 0
    }

    companion object {
        const val DEFAULT_MIN_TICK_INTERVAL_MS = 40L
        private val WORD_SPLIT_REGEX = Regex("\\s+")
        private val MARKER_ONLY_REGEX = Regex("^[*_~`]+$")

        internal fun countSpokenWords(text: String): Int {
            if (text.isBlank()) return 0
            return text.trim()
                .split(WORD_SPLIT_REGEX)
                .count { token -> token.isNotEmpty() && !MARKER_ONLY_REGEX.matches(token) }
        }
    }
}

@Composable
fun rememberChatHaptics(): ChatHaptics {
    val context = LocalContext.current
    val view = LocalView.current
    val hapticFeedback = LocalHapticFeedback.current
    return remember(context, view, hapticFeedback) {
        ChatHaptics(
            performer = AndroidChatHapticPerformer(
                context = context,
                view = view,
                hapticFeedback = hapticFeedback,
            ),
        )
    }
}

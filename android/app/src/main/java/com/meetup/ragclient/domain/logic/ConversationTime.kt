package com.meetup.ragclient.domain.logic

import java.util.Locale
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime

private fun Month.shortEn(): String = when (this) {
    Month.JANUARY -> "Jan"
    Month.FEBRUARY -> "Feb"
    Month.MARCH -> "Mar"
    Month.APRIL -> "Apr"
    Month.MAY -> "May"
    Month.JUNE -> "Jun"
    Month.JULY -> "Jul"
    Month.AUGUST -> "Aug"
    Month.SEPTEMBER -> "Sep"
    Month.OCTOBER -> "Oct"
    Month.NOVEMBER -> "Nov"
    Month.DECEMBER -> "Dec"
}

private fun DayOfWeek.shortEn(): String = when (this) {
    DayOfWeek.MONDAY -> "Mon"
    DayOfWeek.TUESDAY -> "Tue"
    DayOfWeek.WEDNESDAY -> "Wed"
    DayOfWeek.THURSDAY -> "Thu"
    DayOfWeek.FRIDAY -> "Fri"
    DayOfWeek.SATURDAY -> "Sat"
    DayOfWeek.SUNDAY -> "Sun"
}

private fun DayOfWeek.fullEn(): String = when (this) {
    DayOfWeek.MONDAY -> "Monday"
    DayOfWeek.TUESDAY -> "Tuesday"
    DayOfWeek.WEDNESDAY -> "Wednesday"
    DayOfWeek.THURSDAY -> "Thursday"
    DayOfWeek.FRIDAY -> "Friday"
    DayOfWeek.SATURDAY -> "Saturday"
    DayOfWeek.SUNDAY -> "Sunday"
}

/**
 * Formats a compact relative timestamp for the Chats conversation list
 * (`"now"`, `"5m"`, `"3h"`, `"Yesterday"`, `"Mon"`, `"Nov 18"`, `"Nov 18, 2025"`).
 */
fun formatRelativeConversationTime(
    timestamp: Instant,
    now: Instant = Clock.System.now(),
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
): String {
    val diff = now - timestamp
    if (diff < 60.seconds) return "now"
    if (diff < 60.minutes) return "${diff.inWholeMinutes}m"

    val tsDate: LocalDate = timestamp.toLocalDateTime(timeZone).date
    val nowDate: LocalDate = now.toLocalDateTime(timeZone).date
    if (tsDate == nowDate) {
        return "${diff.inWholeHours.coerceAtLeast(1)}h"
    }
    if (tsDate == nowDate.minus(1, DateTimeUnit.DAY)) {
        return "Yesterday"
    }
    val sixDaysAgo = nowDate.minus(6, DateTimeUnit.DAY)
    if (tsDate >= sixDaysAgo && diff < 7.days) {
        return tsDate.dayOfWeek.shortEn()
    }
    val monthDay = "${tsDate.month.shortEn()} ${tsDate.dayOfMonth}"
    return if (tsDate.year == nowDate.year) monthDay else "$monthDay, ${tsDate.year}"
}

/**
 * Formats a thread day-stamp separator label (`"Today"`, `"Yesterday"`,
 * weekday name within the last 6 days, `"Mon, Nov 18"` within the same year,
 * or `"Nov 18, 2025"` for prior years).
 */
fun formatThreadDayStamp(
    timestamp: Instant,
    now: Instant = Clock.System.now(),
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
): String {
    val tsDate = timestamp.toLocalDateTime(timeZone).date
    val nowDate = now.toLocalDateTime(timeZone).date
    return when {
        tsDate == nowDate -> "Today"
        tsDate == nowDate.minus(1, DateTimeUnit.DAY) -> "Yesterday"
        tsDate >= nowDate.minus(6, DateTimeUnit.DAY) && tsDate < nowDate -> tsDate.dayOfWeek.fullEn()
        tsDate.year == nowDate.year ->
            String.format(Locale.US, "%s, %s %d", tsDate.dayOfWeek.shortEn(), tsDate.month.shortEn(), tsDate.dayOfMonth)
        else ->
            String.format(Locale.US, "%s %d, %d", tsDate.month.shortEn(), tsDate.dayOfMonth, tsDate.year)
    }
}

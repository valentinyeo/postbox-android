package dev.postbox.android.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

enum class HibernatePreset(val label: String, val hint: String) {
    LaterToday("Later today", "In 2 hours"),
    TomorrowMorning("Tomorrow morning", "09:00"),
    NextMonday("Next Monday", "09:00"),
}

object HibernatePresets {
    private const val LATER_TODAY_SECONDS = 2 * 60 * 60L
    private val MORNING: LocalTime = LocalTime.of(9, 0)

    fun wakeAt(preset: HibernatePreset, nowUnix: Long, zone: ZoneId): Long {
        val today = Instant.ofEpochSecond(nowUnix).atZone(zone).toLocalDate()
        return when (preset) {
            HibernatePreset.LaterToday -> nowUnix + LATER_TODAY_SECONDS
            HibernatePreset.TomorrowMorning -> morningOf(today.plusDays(1), zone)
            HibernatePreset.NextMonday -> morningOf(today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)), zone)
        }
    }

    fun wakeLabel(wakeAtUnix: Long, nowUnix: Long, zone: ZoneId, locale: Locale = Locale.getDefault()): String {
        val wake = Instant.ofEpochSecond(wakeAtUnix).atZone(zone)
        val today = Instant.ofEpochSecond(nowUnix).atZone(zone).toLocalDate()
        val time = "%02d:%02d".format(Locale.ROOT, wake.hour, wake.minute)
        val day = when (wake.toLocalDate()) {
            today -> "today"
            today.plusDays(1) -> "tomorrow"
            else -> wake.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
        }
        val withinWeek = wake.toLocalDate().isBefore(today.plusDays(7))
        val date = if (withinWeek) day else "${wake.dayOfMonth} ${wake.month.getDisplayName(TextStyle.SHORT, locale)}"
        return "Wakes $date $time"
    }

    private fun morningOf(date: LocalDate, zone: ZoneId): Long = date.atTime(MORNING).atZone(zone).toEpochSecond()
}

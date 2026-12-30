package ai.skydive.agent.brain

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Real-time device clock, day-phase, and calendar occasion awareness (zero hardcoded dates).
 * Supplies live ISO dates so time-bound reminders ("kal homework yaad dilana") compute exact dates.
 */
object LiveTemporalContext {

    fun buildLiveTimeSnapshot(nowOverride: ZonedDateTime? = null): String {
        val now = nowOverride ?: ZonedDateTime.now(ZoneId.systemDefault())
        val date = now.toLocalDate()
        val time = now.toLocalTime()

        val fullDateStr = now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH))
        val timeStr = now.format(DateTimeFormatter.ofPattern("hh:mm a", Locale.ENGLISH))
        val isoToday = date.toString()
        val isoTomorrow = date.plusDays(1).toString()

        val phaseOfDay = when (time.hour) {
            in 5..11 -> "Morning"
            in 12..16 -> "Afternoon"
            in 17..20 -> "Evening"
            else -> "Night"
        }

        val occasion = detectCalendarOccasion(date)

        return """
            - Current Local Date & Day: $fullDateStr (ISO Today: $isoToday, Tomorrow: $isoTomorrow)
            - Current Local Time: $timeStr ($phaseOfDay)
            - Calendar Context: $occasion
        """.trimIndent()
    }

    fun todayIso(): String = LocalDate.now(ZoneId.systemDefault()).toString()

    internal fun detectCalendarOccasion(date: LocalDate): String {
        return when (date.monthValue to date.dayOfMonth) {
            12 to 25 -> "Christmas Day (festive holiday vibe)"
            12 to 31 -> "New Year's Eve (year-end reflection and celebration)"
            1 to 1 -> "New Year's Day (fresh start and goal setting)"
            2 to 14 -> "Valentine's Day"
            10 to 31 -> "Halloween"
            else -> {
                val dow = date.dayOfWeek.name
                if (dow == "SATURDAY" || dow == "SUNDAY") {
                    "Weekend ($dow — relaxed pace, personal projects, catching up)"
                } else {
                    "Weekday ($dow — active focus and routines)"
                }
            }
        }
    }
}

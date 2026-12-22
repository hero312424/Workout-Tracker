package com.cyril.workouttracker.data

import com.cyril.workouttracker.i18n.AppLanguage
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

object WeekScheduleCalculator {

  fun mondayOf(date: LocalDate): LocalDate =
    date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

  /**
   * Computes whether [date] falls in Week A or Week B relative to [anchorMondayIso].
   * [anchorMondayIso] itself is always Week A; every Monday alternates A -> B -> A.
   */
  fun parityForDate(date: LocalDate, anchorMondayIso: String): WeekParity {
    val anchor = runCatching { mondayOf(LocalDate.parse(anchorMondayIso)) }
      .getOrElse { mondayOf(date) }
    val targetMonday = mondayOf(date)
    val weeksDiff = ChronoUnit.WEEKS.between(anchor, targetMonday)
    return if (Math.floorMod(weeksDiff, 2L) == 0L) WeekParity.A else WeekParity.B
  }

  /**
   * Shifts [anchorMondayIso] by 1 week if needed so that [referenceDate] resolves to [desiredParity],
   * flipping all subsequent Mondays accordingly.
   */
  fun anchorForDesiredParity(
    referenceDate: LocalDate,
    currentAnchorMondayIso: String,
    desiredParity: WeekParity
  ): String {
    val currentParity = parityForDate(referenceDate, currentAnchorMondayIso)
    if (currentParity == desiredParity) return currentAnchorMondayIso
    val currentAnchor = runCatching { mondayOf(LocalDate.parse(currentAnchorMondayIso)) }
      .getOrElse { mondayOf(referenceDate) }
    return currentAnchor.minusWeeks(1).toString()
  }

  /**
   * Resolves the calendar [LocalDate] for the currently viewed [selectedWeek] and [selectedDayOfWeek]
   * relative to [today]. When [selectedWeek] matches today's scheduled parity, returns that weekday in
   * the current calendar week; when viewing the opposite parity week, returns that weekday in next week.
   */
  fun dateForSelectedTab(
    today: LocalDate,
    anchorMondayIso: String,
    selectedWeek: WeekParity,
    selectedDayOfWeek: Int
  ): LocalDate {
    val currentMonday = mondayOf(today)
    val todayParity = parityForDate(today, anchorMondayIso)
    val targetMonday = if (selectedWeek == todayParity) currentMonday else currentMonday.plusWeeks(1)
    return targetMonday.plusDays((selectedDayOfWeek.coerceIn(1, 7) - 1).toLong())
  }

  fun defaultSlotForDate(date: LocalDate, anchorMondayIso: String): String =
    DayTemplate.slotIdFor(parityForDate(date, anchorMondayIso), date.dayOfWeek.value)

  /**
   * Returns the overridden slot ID (e.g. "A_1", "B_5", or [DayTemplate.REST_OPEN_SLOT_ID]) if an
   * active per-date override exists for [date], otherwise falls back to [defaultSlotForDate].
   */
  fun effectiveSlotForDate(
    date: LocalDate,
    anchorMondayIso: String,
    overrides: Map<String, DateSlotOverride>
  ): String {
    val active = overrides[date.toString()]?.targetSlotId?.takeIf { it.isNotBlank() }
    return active ?: defaultSlotForDate(date, anchorMondayIso)
  }

  fun hasActiveOverride(
    date: LocalDate,
    anchorMondayIso: String,
    overrides: Map<String, DateSlotOverride>
  ): Boolean {
    val active = overrides[date.toString()]?.targetSlotId?.takeIf { it.isNotBlank() } ?: return false
    return active != defaultSlotForDate(date, anchorMondayIso)
  }

  fun weekdayShortLabel(dayOfWeek: Int, lang: AppLanguage = AppLanguage.EN): String = when (dayOfWeek) {
    1 -> lang.pick("Mon", "Mo")
    2 -> lang.pick("Tue", "Di")
    3 -> lang.pick("Wed", "Mi")
    4 -> lang.pick("Thu", "Do")
    5 -> lang.pick("Fri", "Fr")
    6 -> lang.pick("Sat", "Sa")
    7 -> lang.pick("Sun", "So")
    else -> lang.pick("Day", "Tag")
  }

  fun weekdayFullLabel(dayOfWeek: Int, lang: AppLanguage = AppLanguage.EN): String = when (dayOfWeek) {
    1 -> lang.pick("Monday", "Montag")
    2 -> lang.pick("Tuesday", "Dienstag")
    3 -> lang.pick("Wednesday", "Mittwoch")
    4 -> lang.pick("Thursday", "Donnerstag")
    5 -> lang.pick("Friday", "Freitag")
    6 -> lang.pick("Saturday", "Samstag")
    7 -> lang.pick("Sunday", "Sonntag")
    else -> "${lang.pick("Day", "Tag")} $dayOfWeek"
  }
}

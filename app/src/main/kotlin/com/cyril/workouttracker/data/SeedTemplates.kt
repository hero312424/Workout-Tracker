package com.cyril.workouttracker.data

/**
 * Clean starter seed for Week A & Week B (`Mon–Sun`) day slots and starter SmartWOD timer presets.
 */
object SeedTemplates {

  const val CURRENT_SEED_VERSION = 1

  data class SeedBundle(
    val templates: Map<String, DayTemplate>,
    val baselines: Map<String, LoggedEntry>,
    val timerPresets: List<TimerPreset>
  )

  /**
   * Clean seed:
   * - 14 empty Week A & Week B (`Mon–Sun`) day slots ready to customize or populate via `.wtenc`
   * - Zero personal weight/exercise baselines
   * - Keeps the 4 starter Timer presets (5D EMOM, Short/Long Intervals, Combined WOD)
   */
  fun buildCleanSeed(): SeedBundle {
    val cleanDays = buildList {
      for (week in listOf(WeekParity.A, WeekParity.B)) {
        for (day in 1..7) {
          add(
            DayTemplate(
              slotId = DayTemplate.slotIdFor(week, day),
              week = week,
              dayOfWeek = day,
              title = "${WeekScheduleCalculator.weekdayFullLabel(day)} ${week.name}",
              items = emptyList()
            )
          )
        }
      }
    }
    return SeedBundle(
      templates = cleanDays.associateBy { it.slotId },
      baselines = emptyMap(),
      timerPresets = defaultStarterTimerPresets()
    )
  }

  fun defaultStarterTimerPresets(): List<TimerPreset> = listOf(
    TimerPreset(
      id = "preset_5d_emom",
      name = "5D Dense Sets (5m EMOM)",
      prepCountdownSec = 10,
      stages = listOf(
        TimerStageConfig(
          id = "s1",
          label = "Dense EMOM",
          type = TimerStageType.EMOM,
          rounds = 5,
          intervalSec = 60
        )
      )
    ),
    TimerPreset(
      id = "preset_short_intervals",
      name = "Short Intervals (8 × 0:30 / 1:30)",
      prepCountdownSec = 10,
      stages = listOf(
        TimerStageConfig(
          id = "s1",
          label = "Short Intervals",
          type = TimerStageType.INTERVAL,
          rounds = 8,
          workSec = 30,
          restSec = 90
        )
      )
    ),
    TimerPreset(
      id = "preset_long_intervals",
      name = "Long Intervals (4 × 4:00 / 3:00)",
      prepCountdownSec = 10,
      stages = listOf(
        TimerStageConfig(
          id = "s1",
          label = "VO2 Intervals",
          type = TimerStageType.INTERVAL,
          rounds = 4,
          workSec = 240,
          restSec = 180
        )
      )
    ),
    TimerPreset(
      id = "preset_combined_wod",
      name = "Combined: EMOM → Intervals → For Time",
      prepCountdownSec = 10,
      stages = listOf(
        TimerStageConfig(
          id = "s1",
          label = "Part 1: 5m EMOM",
          type = TimerStageType.EMOM,
          rounds = 5,
          intervalSec = 60
        ),
        TimerStageConfig(
          id = "s2",
          label = "Transition Rest",
          type = TimerStageType.TRANSITION_REST,
          durationSec = 60
        ),
        TimerStageConfig(
          id = "s3",
          label = "Part 2: 6 × 0:40 / 0:20",
          type = TimerStageType.INTERVAL,
          rounds = 6,
          workSec = 40,
          restSec = 20
        ),
        TimerStageConfig(
          id = "s4",
          label = "Transition Rest",
          type = TimerStageType.TRANSITION_REST,
          durationSec = 60
        ),
        TimerStageConfig(
          id = "s5",
          label = "Part 3: Finisher For Time",
          type = TimerStageType.FOR_TIME,
          durationSec = 600
        )
      )
    )
  )
}

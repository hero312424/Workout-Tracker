package com.cyril.workouttracker

import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.ui.settings.stageCsvExportFile
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsExportTest {

  private fun withTempCacheDir(block: (File) -> Unit) {
    val dir = Files.createTempDirectory("wt-csv-export-test").toFile()
    try {
      block(dir)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `stageCsvExportFile creates exports workout_logs csv with byte-exact UTF-8 contents and no tmp files`() {
    withTempCacheDir { cacheDir ->
      val csv = "date,workout,notes\r\n2026-12-21,\"Week A, Day 1\",\"Felt strong — 3×Max\r\"\"PR\"\"\"\r\n"

      val staged = stageCsvExportFile(cacheDir, csv)

      val exportsDir = File(cacheDir, "exports")
      assertEquals(File(exportsDir, "workout_logs.csv"), staged)
      assertTrue(staged.isFile)
      assertArrayEquals(csv.toByteArray(Charsets.UTF_8), staged.readBytes())
      assertEquals(listOf("workout_logs.csv"), exportsDir.list()?.toList())
    }
  }

  @Test
  fun `stageCsvExportFile overwrites cleanly with shorter and empty CSV without trailing bytes`() {
    withTempCacheDir { cacheDir ->
      val largeCsv = buildString {
        appendLine("date,exercise,sets")
        repeat(100) { i -> appendLine("2026-12-21,Bench Press $i,3x8 @ 80kg") }
      }
      val shorterCsv = "date,exercise,sets\n2026-12-21,Pull-Up,1x5\n"

      stageCsvExportFile(cacheDir, largeCsv)
      val overwritten = stageCsvExportFile(cacheDir, shorterCsv)

      assertEquals(shorterCsv, overwritten.readText(Charsets.UTF_8))
      assertEquals(listOf("workout_logs.csv"), File(cacheDir, "exports").list()?.toList())

      val empty = stageCsvExportFile(cacheDir, "")
      assertEquals("", empty.readText(Charsets.UTF_8))
      assertEquals(listOf("workout_logs.csv"), File(cacheDir, "exports").list()?.toList())
    }
  }

  @Test
  fun `stageCsvExportFile throws IOException when exports path is a regular file`() {
    withTempCacheDir { cacheDir ->
      val blockingFile = File(cacheDir, "exports").apply { writeText("not a directory") }
      assertTrue(blockingFile.isFile)

      assertThrows(IOException::class.java) {
        stageCsvExportFile(cacheDir, "date,workout\n")
      }
    }
  }

  @Test
  fun `sessionRpe commits, clamps, edits, preserves on null, and exports to CSV`() {
    val base = PersistedAppState()
    val draft = DraftEntryInput(
      itemId = "rpe_test_1",
      exerciseName = "Kettlebell Swing",
      kind = BlockKind.STRENGTH,
      setMode = SetMode.NORMAL,
      isCompleted = true,
      setsText = "3",
      repsText = "15",
      weightText = "24"
    )

    val (s1, saved8) = SessionStateReducer.commitSession(
      base, "s_rpe_8", "2026-12-20", 10_000L, null, "RPE 8", listOf(draft), sessionRpe = 8
    )!!
    assertEquals(8, saved8.sessionRpe)

    val (s2, clampedLow) = SessionStateReducer.commitSession(
      s1, "s_rpe_low", "2026-12-21", 20_000L, null, "RPE Low", listOf(draft), sessionRpe = 0
    )!!
    assertEquals(1, clampedLow.sessionRpe)

    val (s3, clampedHigh) = SessionStateReducer.commitSession(
      s2, "s_rpe_high", "2026-12-22", 30_000L, null, "RPE High", listOf(draft), sessionRpe = 15
    )!!
    assertEquals(10, clampedHigh.sessionRpe)

    val (s4, edited) = SessionStateReducer.editSession(
      s3, "s_rpe_8", "RPE 6", saved8.entries, updatedAtEpochMs = 40_000L, sessionRpe = 6
    )!!
    assertEquals(6, edited.sessionRpe)
    assertEquals(10_000L, edited.completedAtEpochMs)
    assertEquals(40_000L, edited.updatedAtEpochMs)

    val (_, preserved) = SessionStateReducer.editSession(
      s4, "s_rpe_8", "RPE Still 6", edited.entries, updatedAtEpochMs = 50_000L, sessionRpe = null
    )!!
    assertEquals(6, preserved.sessionRpe)

    val (csvState1, _) = SessionStateReducer.commitSession(
      base, "s_csv_9", "2026-12-23", 60_000L, null, "Hard Day", listOf(draft), sessionRpe = 9
    )!!
    val (csvState2, _) = SessionStateReducer.commitSession(
      csvState1, "s_csv_legacy", "2026-12-22", 50_000L, null, "Legacy Day", listOf(draft), sessionRpe = null
    )!!
    val lines = SessionStateReducer.exportCsv(csvState2).trimEnd().lines()
    assertTrue(lines[0].endsWith(",session_rpe"))
    assertTrue(lines[1].endsWith(",9"))
    assertTrue(lines[2].endsWith(","))
  }
}

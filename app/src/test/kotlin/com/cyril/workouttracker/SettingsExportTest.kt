package com.cyril.workouttracker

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
}

package com.cyril.workouttracker.ui.history

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.ExerciseHistoryEntry
import com.cyril.workouttracker.data.ExerciseProgressionPoint
import com.cyril.workouttracker.data.ExerciseProgressionSummary
import com.cyril.workouttracker.data.MovementPrAnalyzer
import com.cyril.workouttracker.data.MovementPrSummary
import com.cyril.workouttracker.data.ProgressionMetricKind
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.SetLogHelper
import com.cyril.workouttracker.data.WodBenchmarkPoint
import com.cyril.workouttracker.i18n.LocalAppLanguage
import com.cyril.workouttracker.i18n.localizeTemplateDisplayTitle
import com.cyril.workouttracker.i18n.progressionLabel
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.ui.train.PrAmberPill
import com.cyril.workouttracker.ui.train.TonalSignalBadge

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExerciseProgressionSheet(
  summary: ExerciseProgressionSummary,
  onDismiss: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val kindLabel = summary.kind.progressionLabel(LocalAppLanguage.current)

  ModalBottomSheet(onDismissRequest = onDismiss, containerColor = cs.surfaceContainerLow) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = summary.exerciseName,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
          Text(
            text = "$kindLabel  •  ${summary.count} ${tr("logged session(s)", "gespeicherte Einheit(en)")}",
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant
          )
        }
        TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)) {
          Text(tr("Close", "Schließen"), fontWeight = FontWeight.SemiBold)
        }
      }

      if (summary.count == 0) {
        EmptyProgressionCard()
      } else {
        ExerciseProgressionSheetBody(summary = summary)
      }
      Spacer(modifier = Modifier.height(14.dp))
    }
  }
}

@Composable
private fun ExerciseProgressionSheetBody(summary: ExerciseProgressionSummary) {
  val cs = MaterialTheme.colorScheme
  val strengthPr = remember(summary) {
    if (summary.kind == BlockKind.STRENGTH) MovementPrAnalyzer.analyzeStrengthPrs(summary.entriesNewestFirst) else null
  }
  val wodBenchmarks = remember(summary) {
    if (summary.kind == BlockKind.WOD) MovementPrAnalyzer.analyzeWodBenchmarks(summary.entriesNewestFirst) else emptyList()
  }
  val wodPbIndices = remember(wodBenchmarks) {
    wodBenchmarks.filter { it.isPersonalBest && it.entryIndex >= 0 }.mapTo(HashSet()) { it.entryIndex }
  }
  LazyColumn(
    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 540.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    item(key = "sparkline") { ExerciseProgressionSparklineCard(summary = summary, showHeaderTitle = false) }
    if (strengthPr != null && (strengthPr.bestE1rmKg != null || strengthPr.repMaxPrs.isNotEmpty() || strengthPr.bestBodyweightReps != null)) {
      item(key = "strength_pr_table") { MovementPrTableCard(pr = strengthPr) }
    }
    if (wodBenchmarks.isNotEmpty()) {
      item(key = "wod_benchmark_banner") { WodBenchmarkBannerCard(benchmarks = wodBenchmarks) }
    }
    item(key = "entries_header") {
      Text(
        text = tr("Past Logged Entries", "Bisherige Einträge"),
        style = MaterialTheme.typography.labelLarge,
        color = cs.primary,
        modifier = Modifier.padding(top = 2.dp)
      )
    }
    itemsIndexed(
      items = summary.entriesNewestFirst,
      key = { idx, item -> "${idx}_${item.sessionId}_${item.entry.itemId}" }
    ) { idx, item ->
      ProgressionHistoryEntryRow(item = item, isPersonalBest = idx in wodPbIndices)
    }
  }
}

@Composable
private fun EmptyProgressionCard() {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(tr("No logged history yet", "Noch kein Verlauf vorhanden"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
      Text(
        text = tr(
          "Complete and save this movement in Train to plot progression and review past sets here.",
          "Schließe diese Übung unter Training ab und speichere sie, um hier die Progression zu sehen."
        ),
        style = MaterialTheme.typography.bodySmall,
        color = cs.onSurfaceVariant
      )
    }
  }
}

@Composable
fun ExerciseProgressionSparklineCard(
  summary: ExerciseProgressionSummary,
  modifier: Modifier = Modifier,
  showHeaderTitle: Boolean = true,
  onClick: (() -> Unit)? = null
) {
  val cs = MaterialTheme.colorScheme
  val cardContent: @Composable () -> Unit = {
    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      SparklineHeaderRow(summary = summary, showHeaderTitle = showHeaderTitle)
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SparklineStatPill(tr("Latest", "Letzter"), summary.latestMetricLabel, Modifier.weight(1f))
        SparklineStatPill(tr("Best", "Bester"), summary.bestMetricLabel, Modifier.weight(1f))
        SparklineStatPill(tr("Span", "Zeitraum"), summary.dateSpanLabel.ifBlank { "—" }, Modifier.weight(1.2f))
      }
      if (summary.points.isNotEmpty() && summary.metricKind != ProgressionMetricKind.SESSION_COUNT) {
        ProgressionSparklineCanvas(points = summary.points)
      } else {
        Surface(color = cs.surfaceContainerLow, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
          Text(
            text = if (summary.points.isEmpty()) {
              tr("No numeric trend values recorded yet.", "Noch keine numerischen Trendwerte erfasst.")
            } else {
              tr("Logged ${summary.count} session(s) across ${summary.dateSpanLabel}.", "${summary.count} Einheit(en) im Zeitraum ${summary.dateSpanLabel} gespeichert.")
            },
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
          )
        }
      }
    }
  }

  if (onClick != null) {
    Surface(onClick = onClick, color = cs.surfaceContainerHigh, shape = RoundedCornerShape(20.dp), modifier = modifier.fillMaxWidth()) {
      cardContent()
    }
  } else {
    Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(20.dp), modifier = modifier.fillMaxWidth()) {
      cardContent()
    }
  }
}

@Composable
private fun SparklineHeaderRow(summary: ExerciseProgressionSummary, showHeaderTitle: Boolean) {
  val cs = MaterialTheme.colorScheme
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically
  ) {
    Column(modifier = Modifier.weight(1f)) {
      if (showHeaderTitle) {
        Text(
          text = summary.exerciseName,
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }
      val subParts = buildList {
        add(summary.metricUnitLabel)
        add("${summary.count} ${tr("log(s)", "Einträge")}")
        summary.secondarySummaryLabel?.let { add(it) }
      }
      Text(
        text = subParts.joinToString("  •  "),
        style = MaterialTheme.typography.bodySmall,
        color = cs.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
    }
    summary.deltaLabel?.let { delta ->
      val (badgeBg, badgeFg) = when (summary.deltaPositive) {
        true -> cs.primaryContainer to cs.onPrimaryContainer
        false -> cs.tertiaryContainer to cs.onTertiaryContainer
        null -> cs.secondaryContainer to cs.onSecondaryContainer
      }
      Surface(shape = CircleShape, color = badgeBg) {
        Text(
          text = delta,
          fontSize = 12.sp,
          fontWeight = FontWeight.Bold,
          color = badgeFg,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
      }
    }
  }
}

@Composable
private fun SparklineStatPill(label: String, value: String, modifier: Modifier = Modifier) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerLow, shape = RoundedCornerShape(12.dp), modifier = modifier) {
    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
      Text(label, fontSize = 10.sp, color = cs.onSurfaceVariant)
      Text(value, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

@Composable
private fun ProgressionSparklineCanvas(points: List<ExerciseProgressionPoint>) {
  val cs = MaterialTheme.colorScheme
  val primaryColor = cs.primary
  val guideColor = cs.outlineVariant.copy(alpha = 0.45f)
  val dotSurface = cs.surfaceContainerHigh

  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Canvas(modifier = Modifier.fillMaxWidth().height(78.dp)) {
      drawProgressionSparkline(points, primaryColor, guideColor, dotSurface)
    }
    SparklineDateFooter(points = points)
  }
}

private fun DrawScope.drawProgressionSparkline(
  points: List<ExerciseProgressionPoint>,
  primaryColor: Color,
  guideColor: Color,
  dotSurface: Color
) {
  if (points.isEmpty()) return
  val padX = 10.dp.toPx()
  val padY = 10.dp.toPx()
  val chartW = (size.width - padX * 2f).coerceAtLeast(1f)
  val chartH = (size.height - padY * 2f).coerceAtLeast(1f)
  val guideStroke = 1.dp.toPx()

  drawLine(guideColor, Offset(padX, padY), Offset(padX + chartW, padY), guideStroke)
  drawLine(guideColor.copy(alpha = 0.28f), Offset(padX, padY + chartH / 2f), Offset(padX + chartW, padY + chartH / 2f), guideStroke)
  drawLine(guideColor, Offset(padX, padY + chartH), Offset(padX + chartW, padY + chartH), guideStroke)

  if (points.size == 1) {
    val center = Offset(padX + chartW / 2f, padY + chartH / 2f)
    drawCircle(primaryColor.copy(alpha = 0.22f), 10.dp.toPx(), center)
    drawCircle(primaryColor, 5.dp.toPx(), center)
    return
  }

  val minVal = points.minOf { it.value }
  val range = points.maxOf { it.value } - minVal
  val coords = points.mapIndexed { idx, pt ->
    val x = padX + (idx.toFloat() / (points.size - 1).toFloat()) * chartW
    val y = if (range < 1e-6) padY + chartH / 2f else padY + chartH - ((pt.value - minVal) / range).toFloat() * chartH
    Offset(x, y)
  }

  val linePath = Path().apply {
    moveTo(coords.first().x, coords.first().y)
    for (i in 1 until coords.size) lineTo(coords[i].x, coords[i].y)
  }
  val fillPath = Path().apply {
    moveTo(coords.first().x, padY + chartH)
    coords.forEach { lineTo(it.x, it.y) }
    lineTo(coords.last().x, padY + chartH)
    close()
  }
  drawPath(
    path = fillPath,
    brush = Brush.verticalGradient(listOf(primaryColor.copy(alpha = 0.26f), Color.Transparent), padY, padY + chartH)
  )
  drawPath(linePath, primaryColor, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))

  coords.forEachIndexed { idx, pt ->
    val isLatest = idx == coords.lastIndex
    if (isLatest) drawCircle(primaryColor.copy(alpha = 0.24f), 7.5.dp.toPx(), pt)
    drawCircle(dotSurface, if (isLatest) 4.5.dp.toPx() else 3.5.dp.toPx(), pt)
    drawCircle(primaryColor, if (isLatest) 3.5.dp.toPx() else 2.5.dp.toPx(), pt)
  }
}

@Composable
private fun SparklineDateFooter(points: List<ExerciseProgressionPoint>) {
  val cs = MaterialTheme.colorScheme
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    if (points.size == 1) {
      Text("${points.first().shortDateLabel}  •  ${points.first().valueLabel}", fontSize = 11.sp, color = cs.onSurfaceVariant)
    } else {
      Text("${points.first().shortDateLabel} (${points.first().valueLabel})", fontSize = 11.sp, color = cs.onSurfaceVariant)
      Text("${points.last().shortDateLabel} (${points.last().valueLabel})", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = cs.primary)
    }
  }
}

@Composable
private fun ProgressionHistoryEntryRow(item: ExerciseHistoryEntry, isPersonalBest: Boolean = false) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = "${item.dateIso}  •  ${localizeTemplateDisplayTitle(item.sessionTitle, LocalAppLanguage.current)}",
          style = MaterialTheme.typography.labelMedium,
          color = cs.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
          if (isPersonalBest) PrAmberPill("PB")
          if (item.signal != ProgressionSignal.NONE) TonalSignalBadge(signal = item.signal)
        }
      }
      Text(item.summaryText, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
      if (item.note.isNotBlank()) {
        Text("\"${item.note}\"", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
      }
    }
  }
}

@Composable
private fun MovementPrTableCard(pr: MovementPrSummary) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      if (pr.bestE1rmKg != null || pr.repMaxPrs.isNotEmpty()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
          Column(modifier = Modifier.weight(1f)) {
            Text(tr("Personal Records", "Bestleistungen"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            if (pr.bestE1rmKg != null && pr.bestE1rmWeightKg != null && pr.bestE1rmReps != null) {
              Text(
                text = "${tr("Best e1RM from", "Bestes e1RM aus")} ${SetLogHelper.formatKg(pr.bestE1rmWeightKg)} kg × ${pr.bestE1rmReps}",
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant
              )
            }
          }
          pr.bestE1rmKg?.let { e1rm ->
            PrAmberPill("e1RM ${SetLogHelper.formatKg(MovementPrAnalyzer.roundToHalfKg(e1rm))} kg")
          }
        }
        val byBucket = pr.repMaxPrs.associateBy { it.targetReps }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          MovementPrAnalyzer.REP_MAX_BUCKETS.forEach { bucket ->
            val hit = byBucket[bucket]
            Surface(color = cs.surfaceContainerLow, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
              Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("${bucket}+ RM", fontSize = 10.sp, color = cs.onSurfaceVariant)
                Text(
                  text = hit?.let { "${SetLogHelper.formatKg(it.weightKg)} kg" } ?: "—",
                  fontSize = 12.sp,
                  fontWeight = FontWeight.Bold,
                  color = cs.onSurface,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                if (hit != null) Text(hit.dateIso.takeLast(5), fontSize = 9.sp, color = cs.onSurfaceVariant)
              }
            }
          }
        }
        if (pr.percentageLoads.isNotEmpty()) {
          Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            pr.percentageLoads.forEach { pct ->
              Surface(color = cs.surfaceContainerLow, shape = RoundedCornerShape(10.dp)) {
                Column(modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                  Text("${pct.percent}%", fontSize = 10.sp, color = cs.onSurfaceVariant)
                  Text("${SetLogHelper.formatKg(pct.loadKg)} kg", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                }
              }
            }
          }
        }
      } else if (pr.bestBodyweightReps != null) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
          Column(modifier = Modifier.weight(1f)) {
            Text(tr("Personal Record", "Bestleistung"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            pr.bestBodyweightDateIso?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
          }
          PrAmberPill("${tr("Best Set", "Bester Satz")}: ${pr.bestBodyweightReps} ${tr("reps", "Wdh.")}")
        }
      }
    }
  }
}

@Composable
private fun WodBenchmarkBannerCard(benchmarks: List<WodBenchmarkPoint>) {
  val cs = MaterialTheme.colorScheme
  val lang = LocalAppLanguage.current
  val pb = benchmarks.lastOrNull { it.isPersonalBest }
  Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "${tr("Benchmark WOD", "Benchmark-WOD")} • ${benchmarks.first().format.chipLabel(lang)}",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
          )
          if (pb != null) {
            Text("${tr("Best on", "Bestwert am")} ${pb.dateIso}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
          }
        }
        if (pb != null) PrAmberPill("PB ${pb.scoreLabel}")
      }
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        benchmarks.forEach { pt ->
          Surface(
            color = if (pt.isPersonalBest) Color(0xFFF59E0B).copy(alpha = 0.22f) else cs.surfaceContainerLow,
            shape = RoundedCornerShape(10.dp)
          ) {
            Column(modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
              Text(pt.dateIso.takeLast(5), fontSize = 10.sp, color = if (pt.isPersonalBest) Color(0xFFFCD34D) else cs.onSurfaceVariant)
              Text(pt.scoreLabel, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (pt.isPersonalBest) Color(0xFFFCD34D) else cs.onSurface)
            }
          }
        }
      }
    }
  }
}

package com.cyril.workouttracker.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object AppIcons {

  val Train: ImageVector by lazy {
    strokeIcon("Train") {
      // Dumbbell bar + plates
      moveTo(6f, 12f); lineTo(18f, 12f)
      moveTo(4f, 8f); lineTo(4f, 16f)
      moveTo(7f, 6.5f); lineTo(7f, 17.5f)
      moveTo(17f, 6.5f); lineTo(17f, 17.5f)
      moveTo(20f, 8f); lineTo(20f, 16f)
    }
  }

  val Timer: ImageVector by lazy {
    strokeIcon("Timer") {
      // Top button
      moveTo(9.5f, 3f); lineTo(14.5f, 3f)
      // Circle body
      moveTo(12f, 6f)
      arcToRelative(7.5f, 7.5f, 0f, true, true, -0.01f, 0f)
      // Hand
      moveTo(12f, 13.5f); lineTo(15f, 10.5f)
    }
  }

  val History: ImageVector by lazy {
    strokeIcon("History") {
      // List + clock feel
      moveTo(5f, 7f); lineTo(19f, 7f)
      moveTo(5f, 12f); lineTo(19f, 12f)
      moveTo(5f, 17f); lineTo(14f, 17f)
    }
  }

  val ChevronDown: ImageVector by lazy {
    strokeIcon("ChevronDown") {
      moveTo(6.5f, 9.5f); lineTo(12f, 15f); lineTo(17.5f, 9.5f)
    }
  }

  val ChevronUp: ImageVector by lazy {
    strokeIcon("ChevronUp") {
      moveTo(6.5f, 14.5f); lineTo(12f, 9f); lineTo(17.5f, 14.5f)
    }
  }

  val Lock: ImageVector by lazy {
    strokeIcon("Lock") {
      moveTo(7f, 11f); lineTo(17f, 11f); lineTo(17f, 20f); lineTo(7f, 20f); close()
      moveTo(9f, 11f); lineTo(9f, 8f)
      arcToRelative(3f, 3f, 0f, false, true, 6f, 0f)
      lineTo(15f, 11f)
    }
  }

  val Download: ImageVector by lazy {
    strokeIcon("Download") {
      moveTo(12f, 4f); lineTo(12f, 15f)
      moveTo(8f, 11f); lineTo(12f, 15f); lineTo(16f, 11f)
      moveTo(5f, 19f); lineTo(19f, 19f)
    }
  }

  val Settings: ImageVector by lazy {
    strokeIcon("Settings") {
      // Sliders / tuning bars
      moveTo(4f, 7f); lineTo(20f, 7f)
      moveTo(9f, 4.5f); lineTo(9f, 9.5f)
      moveTo(4f, 12f); lineTo(20f, 12f)
      moveTo(15f, 9.5f); lineTo(15f, 14.5f)
      moveTo(4f, 17f); lineTo(20f, 17f)
      moveTo(10f, 14.5f); lineTo(10f, 19.5f)
    }
  }

  val Heart: ImageVector by lazy {
    strokeIcon("Heart") {
      moveTo(12f, 20.5f)
      curveTo(12f, 20.5f, 4f, 15.2f, 4f, 9.5f)
      curveTo(4f, 6.6f, 6.2f, 4.5f, 8.8f, 4.5f)
      curveTo(10.4f, 4.5f, 11.4f, 5.3f, 12f, 6.4f)
      curveTo(12.6f, 5.3f, 13.6f, 4.5f, 15.2f, 4.5f)
      curveTo(17.8f, 4.5f, 20f, 6.6f, 20f, 9.5f)
      curveTo(20f, 15.2f, 12f, 20.5f, 12f, 20.5f)
      close()
    }
  }

  val Plus: ImageVector by lazy {
    strokeIcon("Plus") {
      moveTo(12f, 5f); lineTo(12f, 19f)
      moveTo(5f, 12f); lineTo(19f, 12f)
    }
  }

  val Wrench: ImageVector by lazy {
    strokeIcon("Wrench") {
      moveTo(14.7f, 6.3f)
      arcToRelative(1f, 1f, 0f, false, false, 0f, 1.4f)
      lineTo(16.3f, 9.3f)
      arcToRelative(1f, 1f, 0f, false, false, 1.4f, 0f)
      lineTo(20.5f, 6.5f)
      arcToRelative(5f, 5f, 0f, false, true, -6.5f, 6.5f)
      lineTo(7f, 20f)
      arcToRelative(2.1f, 2.1f, 0f, false, true, -3f, -3f)
      lineTo(11f, 10f)
      arcToRelative(5f, 5f, 0f, false, true, 6.5f, -6.5f)
      close()
    }
  }

  private fun strokeIcon(
    name: String,
    block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit
  ): ImageVector = ImageVector.Builder(
    name = name,
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f
  ).apply {
    path(
      stroke = SolidColor(Color.White),
      strokeLineWidth = 2.1f,
      strokeLineCap = StrokeCap.Round,
      strokeLineJoin = StrokeJoin.Round,
      pathBuilder = block
    )
  }.build()
}

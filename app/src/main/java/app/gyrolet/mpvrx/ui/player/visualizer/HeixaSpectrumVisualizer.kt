// SPDX-License-Identifier: AGPL-3.0-or-later
package app.gyrolet.mpvrx.ui.player.visualizer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/*
 * HEiXA Spectrum: a 2D visualizer that layers two views, each tied to what it is best at hearing.
 *
 *  - Bass: a field of dotted teal arcs that swell on sub-bass and kick energy. It has no stereo or
 *    left/right logic; it only reads the live bass level, and its colour never changes.
 *  - Melody: a log-frequency spectrum with a hue-shifting fill, a bright outline, and red marker lines
 *    on the strongest peaks, in the spirit of an equalizer analyser.
 */

private const val COLUMNS = 160
private const val ARCS = 16
private const val DOTS_PER_ARC = 170
private const val BIN_HZ = 22050f / 512f
private const val MIN_HZ = 20f
private const val HZ_SPAN = 1000f // 20 Hz .. 20 kHz
private const val MAX_PEAK_LINES = 7

// Analyzer scaling, in the spirit of an equalizer analyser: a dB display range plus a tilt that
// compensates for music's natural downward slope, so the curve reads flat for pink noise.
private const val DB_RANGE = 60f
private const val SLOPE_DB_PER_OCTAVE = 3f
private const val ATTACK_SECONDS = 0.035f
private const val RELEASE_SECONDS = 0.26f
private const val PEAK_FALL_PER_SECOND = 0.22f

private val BassTeal = Color(0xFF2FC4D2)
private val PeakRed = Color(0xFFFF2D55)
private val BackgroundTop = Color(0xFF0A1118)
private val BackgroundBottom = Color(0xFF111A28)

private val BAND_LABELS = listOf("SUB", "BASS", "LOW MID", "MID", "HIGH MID", "HIGH")

/** Band edges on the 20 Hz .. 20 kHz log axis, as fractions of the width. */
private val BAND_EDGES = floatArrayOf(0f, 0.159f, 0.366f, 0.466f, 0.667f, 0.826f, 1f)

/** Fixed per-arc shape so the arcs nest like a goniometer trace instead of repeating one curve. */
private class ArcShape(
  val width: Float,
  val height: Float,
  val gamma: Float,
  val phase: Float,
  val attack: Float,
  val release: Float,
)

private val ArcShapes: List<ArcShape> =
  List(ARCS) { k ->
    val t = (k + 1f) / ARCS
    ArcShape(
      width = 0.28f + 0.72f * t,
      height = 0.34f + 0.66f * ((k * 7 % ARCS) + 1f) / ARCS,
      gamma = 0.55f + 0.95f * ((k * 5 % ARCS) / ARCS.toFloat()),
      phase = k * 0.61f,
      attack = 0.35f + 0.5f * ((k * 3 % ARCS) / ARCS.toFloat()),
      release = 0.035f + 0.085f * ((k * 11 % ARCS) / ARCS.toFloat()),
    )
  }

private fun interpolate(
  values: FloatArray,
  position: Float,
): Float {
  if (values.isEmpty()) return 0f
  val p = position.coerceIn(0f, (values.size - 1).toFloat())
  val i = p.toInt()
  val f = p - i
  val a = values[i]
  val b = values[min(i + 1, values.size - 1)]
  return a + (b - a) * f
}

private fun smoothStep(
  edge0: Float,
  edge1: Float,
  x: Float,
): Float {
  val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
  return t * t * (3f - 2f * t)
}

private fun columnFrequency(position: Float): Float = MIN_HZ * HZ_SPAN.pow(position)

private val Log2 = kotlin.math.ln(2f)

/** Linear magnitude (0..1, already gain-normalised by the analyzer) to a 0..1 dB display level. */
private fun displayLevel(
  magnitude: Float,
  frequency: Float,
): Float {
  val db = 20f * kotlin.math.log10(magnitude.coerceAtLeast(0.001f))
  val tilt = SLOPE_DB_PER_OCTAVE * (kotlin.math.ln(frequency / 1000f) / Log2)
  return ((db + tilt + DB_RANGE) / DB_RANGE).coerceIn(0f, 1f)
}

@Composable
internal fun HeixaSpectrumOverlay(
  palette: VisualizerPalette,
  isSheetOpen: Boolean,
  features: AudioFeatures,
  modifier: Modifier = Modifier,
) {
  // The colours here are fixed by design (teal bass, hue-shifting melody), not taken from the palette.
  @Suppress("UNUSED_VARIABLE")
  val unusedPalette = palette

  val density = LocalDensity.current
  val topInsetPx = WindowInsets.statusBars.getTop(density).toFloat()
  val textMeasurer = rememberTextMeasurer()
  val labelStyle = remember { TextStyle(fontSize = 8.sp, color = Color(0x99B8C7D9)) }
  val labelLayouts = remember(textMeasurer) { BAND_LABELS.map { textMeasurer.measure(text = it, style = labelStyle) } }

  // Display state lives in plain arrays; `tick` only invalidates the drawing each frame.
  val shown = remember { FloatArray(COLUMNS) }
  val peakHold = remember { FloatArray(COLUMNS) }
  val lineAlpha = remember { FloatArray(COLUMNS) }
  val arcLevel = remember { FloatArray(ARCS) }
  val clock = remember { FloatArray(2) } // [0] seconds, [1] smoothed bass
  var tick by remember { mutableLongStateOf(0L) }

  LaunchedEffect(isSheetOpen) {
    if (isSheetOpen) return@LaunchedEffect
    var last = 0L
    while (true) {
      withFrameNanos { now ->
        val dt = if (last == 0L) 0.016f else ((now - last) / 1_000_000_000f).coerceIn(0.001f, 0.1f)
        last = now
        clock[0] += dt

        // --- Bass level: only the live low-end energy, no stereo information. ---
        val bass =
          ((features.scaledSubBass() * 0.55f + features.scaledBass() * 0.45f) * 1.7f)
            .coerceIn(0f, 1f)
            .pow(0.7f)
        val kick = features.scaledBeat().coerceIn(0f, 1f)
        val bassTarget = max(bass, kick * 1.1f).coerceIn(0f, 1.15f)
        clock[1] += (bassTarget - clock[1]) * (if (bassTarget > clock[1]) 0.8f else 0.1f)
        for (k in 0 until ARCS) {
          val shape = ArcShapes[k]
          val rate = if (clock[1] > arcLevel[k]) shape.attack else shape.release
          arcLevel[k] += (clock[1] - arcLevel[k]) * rate
        }

        // --- Melody spectrum on a log frequency axis, in dB with a tilt. ---
        val log = features.logSpectrum
        val fine = features.spectrum
        val audible = features.volumeScale > 0f
        val attack = 1f - exp(-dt / ATTACK_SECONDS)
        val release = 1f - exp(-dt / RELEASE_SECONDS)
        for (i in 0 until COLUMNS) {
          val x = i / (COLUMNS - 1f)
          val frequency = columnFrequency(x)
          val smooth = interpolate(log, x * (log.size - 1))
          val lo = (columnFrequency(((i - 0.5f) / (COLUMNS - 1f)).coerceAtLeast(0f)) / BIN_HZ).toInt()
          val hi = (columnFrequency(((i + 0.5f) / (COLUMNS - 1f)).coerceAtMost(1f)) / BIN_HZ).toInt() + 1
          var detail = 0f
          for (b in lo.coerceIn(0, fine.size - 1)..hi.coerceIn(0, fine.size - 1)) {
            if (fine[b] > detail) detail = fine[b]
          }
          val magnitude = max(smooth, detail * smoothStep(0.30f, 0.65f, x))
          val value = if (audible && magnitude > 0.002f) displayLevel(magnitude, frequency) else 0f
          shown[i] += (value - shown[i]) * (if (value > shown[i]) attack else release)
          peakHold[i] = max(shown[i], peakHold[i] - PEAK_FALL_PER_SECOND * dt)
        }

        // --- Red marker lines follow the strongest peaks and fade out slowly. ---
        val decay = exp(-dt * 4f)
        for (i in 0 until COLUMNS) lineAlpha[i] *= decay
        val peaks = ArrayList<Int>()
        for (i in 4 until COLUMNS - 4) {
          val v = shown[i]
          if (v < 0.5f) continue
          var isPeak = true
          for (d in 1..4) {
            if (shown[i - d] > v || shown[i + d] > v) {
              isPeak = false
              break
            }
          }
          if (isPeak) peaks.add(i)
        }
        peaks.sortByDescending { shown[it] }
        for (n in 0 until min(MAX_PEAK_LINES, peaks.size)) {
          val i = peaks[n]
          lineAlpha[i] = max(lineAlpha[i], shown[i])
        }

        tick = now
      }
    }
  }

  Canvas(modifier = modifier) {
    @Suppress("UNUSED_VARIABLE")
    val frame = tick // read to redraw every frame

    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return@Canvas

    // The visualizer sits edge-to-edge behind the status bar and the "Now playing" bar, so the
    // drawing area starts below them. Frequency labels run along the bottom as an x axis.
    val axisH = 16.dp.toPx()
    val specTop = (topInsetPx + 52.dp.toPx()).coerceAtMost(h * 0.45f)
    val bottom = h - axisH
    val specH = bottom - specTop
    val seconds = clock[0]
    val level = clock[1].coerceIn(0f, 1.15f)

    // Background
    drawRect(brush = Brush.verticalGradient(listOf(BackgroundTop, BackgroundBottom)), size = Size(w, h))

    // Band separators
    for (e in 1 until BAND_EDGES.size - 1) {
      val x = BAND_EDGES[e] * w
      drawLine(Color(0x14FFFFFF), Offset(x, specTop), Offset(x, bottom), strokeWidth = 1f)
    }

    // Goniometer frame (static, behind everything): semicircle outline and 45 degree guides.
    val cx = w / 2f
    val baseY = bottom
    val radius = min(w * 0.5f, (baseY - specTop) * 1.0f)
    val frameAlpha = 0.16f + 0.22f * level.coerceAtMost(1f)
    drawArc(
      color = BassTeal.copy(alpha = frameAlpha),
      startAngle = 180f,
      sweepAngle = 180f,
      useCenter = false,
      topLeft = Offset(cx - radius, baseY - radius),
      size = Size(radius * 2f, radius * 2f),
      style = Stroke(width = 1.dp.toPx()),
    )
    val diagonal = radius * 0.7071f
    drawLine(BassTeal.copy(alpha = frameAlpha), Offset(cx, baseY), Offset(cx - diagonal, baseY - diagonal), strokeWidth = 1.dp.toPx())
    drawLine(BassTeal.copy(alpha = frameAlpha), Offset(cx, baseY), Offset(cx + diagonal, baseY - diagonal), strokeWidth = 1.dp.toPx())

    // --- Red peak markers ---
    val stepX = w / (COLUMNS - 1f)
    for (i in 0 until COLUMNS) {
      val a = lineAlpha[i]
      if (a < 0.05f) continue
      val x = i * stepX
      drawLine(PeakRed.copy(alpha = (a * 0.2f).coerceIn(0f, 1f)), Offset(x, specTop), Offset(x, bottom), strokeWidth = 5.dp.toPx())
      drawLine(PeakRed.copy(alpha = (a * 0.85f).coerceIn(0f, 1f)), Offset(x, specTop), Offset(x, bottom), strokeWidth = 1.3.dp.toPx())
    }

    // --- Melody spectrum: smooth curve, hue-shifting fill, bright outline. ---
    val line = Path()
    var prevX = 0f
    var prevY = bottom - shown[0] * specH * 0.95f
    line.moveTo(prevX, prevY)
    for (i in 1 until COLUMNS) {
      val x = i * stepX
      val y = bottom - shown[i] * specH * 0.95f
      line.quadraticTo(prevX, prevY, (prevX + x) / 2f, (prevY + y) / 2f)
      prevX = x
      prevY = y
    }
    line.lineTo(prevX, prevY)

    val fill = Path()
    fill.addPath(line)
    fill.lineTo(w, bottom)
    fill.lineTo(0f, bottom)
    fill.close()

    val hueBase = (seconds * 18f + features.centroid * 120f) % 360f
    val hues = List(6) { n -> Color.hsv((hueBase + n * 14f) % 360f, 0.62f, 1f, 0.62f) }
    drawPath(fill, Brush.horizontalGradient(hues, startX = 0f, endX = w))
    drawRect(
      brush = Brush.verticalGradient(listOf(Color.Transparent, BackgroundBottom.copy(alpha = 0.7f)), startY = specTop, endY = bottom),
      topLeft = Offset(0f, specTop),
      size = Size(w, specH),
    )
    drawPath(
      line,
      Color.White.copy(alpha = 0.9f),
      style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )

    // Faint peak-hold envelope above the live curve
    val hold = Path()
    for (i in 0 until COLUMNS) {
      val x = i * stepX
      val y = bottom - peakHold[i] * specH * 0.95f
      if (i == 0) hold.moveTo(x, y) else hold.lineTo(x, y)
    }
    drawPath(hold, Color.White.copy(alpha = 0.22f), style = Stroke(width = 1.dp.toPx(), join = StrokeJoin.Round))

    // Threshold line with equalizer-style nodes
    val nodeY = specTop + specH * 0.38f
    drawLine(Color(0x55FFFFFF), Offset(0f, nodeY), Offset(w, nodeY), strokeWidth = 1.dp.toPx())
    for (hz in floatArrayOf(40f, 100f, 250f, 630f, 1600f, 4000f, 10000f)) {
      val x = (kotlin.math.ln(hz / MIN_HZ) / kotlin.math.ln(HZ_SPAN)) * w
      drawCircle(Color(0x88C8D6E6), 3.dp.toPx(), Offset(x, nodeY), style = Stroke(width = 1.dp.toPx()))
    }

    // --- Bass field, in front: dotted teal arcs that surge with the live bass level. ---
    val glowRadius = 2.6.dp.toPx()
    val dotRadius = 1.25.dp.toPx()
    for (k in 0 until ARCS) {
      val shape = ArcShapes[k]
      val arc = arcLevel[k].coerceIn(0f, 1.15f)
      val grown = 0.2f + 0.9f * arc
      val morph = 1f + 0.12f * sin(seconds * 0.5f + shape.phase)
      val rx = radius * shape.width * grown * morph
      val ry = radius * shape.height * grown * (2f - morph)
      val gamma = shape.gamma + 0.18f * sin(seconds * 0.7f + shape.phase)
      val sway = 0.07f * sin(seconds * 0.4f + shape.phase * 1.7f)
      val strength = (0.3f + 0.7f * arc.coerceAtMost(1f)) * (0.6f + 0.4f * shape.width)
      val color = BassTeal.copy(alpha = strength.coerceIn(0f, 1f))
      val glow = BassTeal.copy(alpha = (strength * 0.16f).coerceIn(0f, 1f))
      for (d in 0 until DOTS_PER_ARC) {
        val u = (d / (DOTS_PER_ARC - 1f) - 0.5f) * PI.toFloat()
        val lift = cos(u).coerceAtLeast(0f).pow(gamma)
        val at = Offset(cx + rx * sin(u + sway), baseY - ry * lift)
        if (arc > 0.35f) drawCircle(glow, glowRadius, at)
        drawCircle(color, dotRadius, at)
      }
    }
    // Baseline marker
    drawRect(BassTeal, Offset(cx - 3.dp.toPx(), baseY - 2.dp.toPx()), Size(6.dp.toPx(), 4.dp.toPx()))

    // Frequency axis labels along the bottom
    drawRect(Color(0x99080D14), Offset(0f, bottom), Size(w, axisH))
    for (n in BAND_LABELS.indices) {
      val layout = labelLayouts[n]
      val centre = (BAND_EDGES[n] + BAND_EDGES[n + 1]) / 2f * w
      drawText(layout, topLeft = Offset(centre - layout.size.width / 2f, bottom + (axisH - layout.size.height) / 2f))
    }
  }
}

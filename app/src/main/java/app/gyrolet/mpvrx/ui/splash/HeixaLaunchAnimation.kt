// SPDX-License-Identifier: AGPL-3.0-or-later
package app.gyrolet.mpvrx.ui.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.gyrolet.mpvrx.R
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/** Process-wide flag so the animation plays once per cold start, not on every activity recreation. */
internal object HeixaLaunchState {
  @Volatile
  var played: Boolean = false
}

private const val TOTAL_MS = 2300f
private const val DOTS_MS = 1100f
private const val SHINE_START_MS = 650f
private const val SHINE_END_MS = 1650f
private const val EXIT_START_MS = 1850f
private const val WORDMARK_ASPECT = 840f / 260f

private fun smooth(x: Float): Float {
  val t = x.coerceIn(0f, 1f)
  return t * t * (3f - 2f * t)
}

/**
 * HEiXA PLAY launch animation: a Nothing-style dot matrix ripples out from the centre line while the
 * metallic wordmark (which sits exactly where the system splash drew it) catches a sweeping shine.
 * Tapping skips it.
 */
@Composable
fun HeixaLaunchAnimation(onFinished: () -> Unit) {
  val clock = remember { Animatable(0f) }
  LaunchedEffect(Unit) {
    clock.animateTo(TOTAL_MS, tween(TOTAL_MS.toInt(), easing = LinearEasing))
    onFinished()
  }

  Box(
    modifier =
      Modifier
        .fillMaxSize()
        .graphicsLayer {
          val exit = smooth((clock.value - EXIT_START_MS) / (TOTAL_MS - EXIT_START_MS))
          alpha = 1f - exit
        }.background(Color.Black)
        .pointerInput(Unit) { detectTapGestures(onTap = { onFinished() }) },
    contentAlignment = Alignment.Center,
  ) {
    DotMatrix(clock = clock)

    Box(
      modifier =
        Modifier
          .width(144.dp)
          .aspectRatio(WORDMARK_ASPECT)
          .graphicsLayer {
            val grow = smooth((clock.value - 250f) / 1700f)
            val s = 1f + 0.12f * grow
            scaleX = s
            scaleY = s
          }.drawBehind {
            // Soft red glow under the red "i", pulsing once while the text settles.
            val pulse = sin(((clock.value - 300f) / 900f).coerceIn(0f, 1f) * Math.PI.toFloat())
            val glow = 0.12f + 0.38f * pulse
            drawCircle(
              brush =
                Brush.radialGradient(
                  colors = listOf(Color(0xFFFF1E2D).copy(alpha = glow), Color.Transparent),
                  center = Offset(size.width * 0.488f, size.height * 0.28f),
                  radius = size.width * 0.20f,
                ),
              radius = size.width * 0.20f,
              center = Offset(size.width * 0.488f, size.height * 0.28f),
            )
          }.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
          .drawWithContent {
            drawContent()
            val p = ((clock.value - SHINE_START_MS) / (SHINE_END_MS - SHINE_START_MS)).coerceIn(0f, 1f)
            if (p > 0f && p < 1f) {
              val band = size.width * 0.30f
              val x = -band + smooth(p) * (size.width + 2f * band)
              drawRect(
                brush =
                  Brush.linearGradient(
                    0f to Color.Transparent,
                    0.5f to Color.White.copy(alpha = 0.95f),
                    1f to Color.Transparent,
                    start = Offset(x - band, -band * 0.6f),
                    end = Offset(x + band, band * 0.6f + size.height),
                  ),
                blendMode = BlendMode.SrcAtop,
              )
            }
          },
    ) {
      Image(
        painter = painterResource(R.drawable.heixa_wordmark),
        contentDescription = null,
        modifier = Modifier.fillMaxSize(),
        contentScale = ContentScale.Fit,
      )
    }
  }
}

@Composable
private fun DotMatrix(clock: Animatable<Float, *>) {
  Canvas(Modifier.fillMaxSize()) {
    val t = clock.value
    val spacing = 13.dp.toPx()
    val cx = size.width / 2f
    val cy = size.height / 2f
    val reveal = smooth(t / DOTS_MS)
    if (reveal <= 0f) return@Canvas
    val reach = hypot(cx, cy)
    val ringR = reveal * reach * 1.2f
    val seconds = t / 1000f
    val iMax = (cx / spacing).toInt() + 1
    val jMax = (cy / spacing).toInt() + 1
    for (i in -iMax..iMax) {
      val column = if (i == 0) 1f else exp(-(i * i) * 0.35f)
      val x = cx + i * spacing
      for (j in -jMax..jMax) {
        val y = cy + j * spacing
        val d = hypot(x - cx, y - cy)
        if (d > ringR) continue
        val appear = ((ringR - d) / (spacing * 6f)).coerceIn(0f, 1f)
        val ring = exp(-(((d - ringR + spacing * 2f) / (spacing * 2.5f)).pow(2)))
        val rowFade = 1f - (abs(y - cy) / cy).coerceIn(0f, 1f).pow(1.6f) * 0.7f
        val twinkle = 0.85f + 0.15f * sin(seconds * 3f + i * 0.9f + j * 0.6f)
        val a = (((0.10f + 0.65f * column) * rowFade * twinkle + 0.7f * ring) * maxOf(appear, ring)).coerceIn(0f, 1f)
        if (a < 0.02f) continue
        val r = spacing * (0.07f + 0.06f * column + 0.05f * ring)
        val onCentreLine = i == 0 && abs(y - cy) < spacing * 5f
        drawCircle(
          color = if (onCentreLine) Color(0xFFFF2A3A).copy(alpha = a) else Color.White.copy(alpha = a),
          radius = r,
          center = Offset(x, y),
        )
      }
    }
  }
}

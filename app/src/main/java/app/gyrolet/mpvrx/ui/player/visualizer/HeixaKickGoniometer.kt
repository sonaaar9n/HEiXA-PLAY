// SPDX-License-Identifier: AGPL-3.0-or-later
package app.gyrolet.mpvrx.ui.player.visualizer

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Kick-driven goniometer for the HEiXA Spectrum visualizer (no left/right logic).
 *
 * Every arc is a very fine dotted petal that leaves the apex (bottom centre), sweeps across the wedge
 * and returns to the same point. 300 arcs are spread with a low-discrepancy sequence, so each kick
 * lays out a fresh, evenly covered fan; additive blending makes the overlap glow like the FL Studio
 * original. A kick makes the arcs shoot up very fast and fall back smoothly; between kicks nothing
 * is drawn.
 */
internal class HeixaKickGoniometer {
  // ----- tunables -----
  private val arcCount = 300
  private val maxDots = 220
  private val dotSizeDp = 0.3f
  private val releaseSec = 0.13f
  private val restLevel = 0.04f
  private val wiggle = 0.73f
  private val wedgeDeg = 85f
  private val lengthMin = 0.12f
  private val lengthMax = 1.00f
  private val apexFade = 0.35f
  private val kickCooldownMs = 150L

  private class Arc {
    var sustained = false // 808 arc: follows the held sub-bass instead of kicks
    var lo = -0.6f
    var hi = 0.6f
    var tLo = -0.6f
    var tHi = 0.6f
    var len = 0.6f
    var tLen = 0.6f
    var peak = 0.5f
    var sp = FloatArray(0)
    var amp = 0f
    var attack = 0.04f
    var release = 0.1f
    var gain = 1f
    var bright = 0.5f
    var k1 = 2f
    var k2 = 4f
    var k3 = 3f
    var a1 = 0.15f
    var a2 = 0.07f
    var a3 = 0.12f
    var tA1 = 0.15f
    var tA2 = 0.07f
    var p1 = 0f
    var p2 = 0f
    var p3 = 0f
    var s1 = 1f
    var s2 = -1.5f
    var s3 = 0.8f
  }

  private var arcs = emptyArray<Arc>()
  private var sinT = FloatArray(0)
  private var pts = FloatArray(0)
  private var curDots = maxDots

  private var env = 0f

  // 808 (sustained sub-bass) state
  private var sub808 = 0f
  private var lean = 0f
  private var leanTarget = 0f
  private var side = 1f
  private var lastOnsetMs = 0L
  private var wasHigh = false
  private var slowFrames = 0
  private var frameCount = 0

  // low-end detector state
  private var lastSeq = -1
  private var gateRun = 0
  private var prevShare = 0f
  private var heldTarget = 0f
  private var lastKickMs = 0L

  private val a1 = 0.8191725134f
  private val a2 = 0.6710436067f
  private val a3 = 0.5497004779f

  private val dotPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = ACCENT
      strokeCap = Paint.Cap.ROUND
      xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) // glow by overlap, always on
    }

  init {
    rebuild()
  }

  private fun frac(x: Float) = x - floor(x)

  private fun rebuild() {
    val n = curDots
    sinT = FloatArray(n) { abs(sin(PI.toFloat() * it / (n - 1))) }
    pts = FloatArray(n * 2)
    arcs =
      Array(arcCount) {
        Arc().apply {
          peak = 0.22f + 0.35f * Random.nextFloat()
          sp = FloatArray(n) { i -> sinT[i].pow(peak) }
          k1 = (1 + Random.nextInt(3)).toFloat()
          k2 = (3 + Random.nextInt(3)).toFloat()
          k3 = (2 + Random.nextInt(3)).toFloat()
          p1 = Random.nextFloat() * 6.28f
          p2 = Random.nextFloat() * 6.28f
          p3 = Random.nextFloat() * 6.28f
          s1 = (Random.nextFloat() - 0.5f) * 3f
          s2 = (Random.nextFloat() - 0.5f) * 5f
          s3 = (Random.nextFloat() - 0.5f) * 3f
          bright = 0.30f + Random.nextFloat() * 0.35f
          gain = 0.82f + Random.nextFloat() * 0.18f
          attack = 0.015f + Random.nextFloat() * 0.05f
          release = releaseSec * (0.55f + Random.nextFloat() * 0.9f)
        }
      }
    for ((i, a) in arcs.withIndex()) {
      if (i % 10 < 3) { // 30% of the arcs are the 808 group
        a.sustained = true
        a.attack = 0.05f + Random.nextFloat() * 0.05f
        a.release = 0.30f + Random.nextFloat() * 0.25f
      }
    }
    layoutTargets(snap = true)
  }

  /** Evenly spread width / height / lean of every arc (new random offset per kick). */
  private fun layoutTargets(snap: Boolean) {
    val r1 = Random.nextFloat()
    val r2 = Random.nextFloat()
    val r3 = Random.nextFloat()
    val wedge = Math.toRadians(wedgeDeg.toDouble()).toFloat()
    for ((i, a) in arcs.withIndex()) {
      val u1 = frac(r1 + (i + 1) * a1)
      val u2 = frac(r2 + (i + 1) * a2)
      val u3 = frac(r3 + (i + 1) * a3)
      a.tLo = -wedge * (0.15f + 0.85f * u1)
      a.tHi = wedge * (0.15f + 0.85f * u2)
      a.tLen = lengthMin + (lengthMax - lengthMin) * u3
      a.tA1 = Random.nextFloat() * 0.30f
      a.tA2 = Random.nextFloat() * 0.14f
      if (snap) {
        a.lo = a.tLo
        a.hi = a.tHi
        a.len = a.tLen
        a.a1 = a.tA1
        a.a2 = a.tA2
      }
    }
  }

  private fun triggerKick(strength: Float) {
    env = max(env, 0.8f + 0.2f * strength.coerceIn(0f, 1f))
    for (a in arcs) {
      a.s1 = (Random.nextFloat() - 0.5f) * 3f
      a.s2 = (Random.nextFloat() - 0.5f) * 5f
    }
    layoutTargets(snap = false)
  }

  /**
   * Tells a kick, an 808 and a bassline apart from the low-end share of each capture.
   *
   * Captures are peak-normalised, so loudness says nothing; the share of power in 30..260 Hz does:
   * vocals, guitars, pads and hats keep it low, and a quiet intro or outro never reaches it. A real
   * kick/808/bassline pushes it high. The gate is stricter while a voice is present.
   *  - kick: the share jumps up (a rising edge) -> one punch;
   *  - 808 / bassline: the share stays high for 3+ captures (150 ms+) -> the sustained arcs hold on.
   */
  private fun detect(features: AudioFeatures, nowMs: Long) {
    val live = features.hasRecentCapture(300_000_000L)
    if (!live) {
      gateRun = 0
      heldTarget = 0f
      prevShare = 0f
      return
    }
    val seq = features.lowSeq
    if (seq == lastSeq) return
    lastSeq = seq

    val share = features.lowShare
    val sub = features.subShare
    val voiced = features.voice > 0.5f
    val gateAt = if (voiced) GATE_VOICED else GATE_CLEAN
    // A bassline sitting mostly at 100..260 Hz overlaps a voice, so under a voice it must be a sub-heavy hit.
    val gate = share > gateAt && !(voiced && sub < 0.35f)

    gateRun = if (gate) gateRun + 1 else 0
    val rising = gate && (prevShare < gateAt - 0.12f || share - prevShare > 0.22f)
    prevShare = share

    if (rising && nowMs - lastKickMs > kickCooldownMs) {
      lastKickMs = nowMs
      triggerKick(((share - gateAt) / (1f - gateAt) * 0.6f + 0.5f).coerceIn(0.5f, 1f))
    }

    heldTarget =
      if (gate && gateRun >= 3) (0.35f + 0.65f * ((share - gateAt) / (1f - gateAt))).coerceIn(0f, 1f) else 0f
  }

  /** Advance the animation by [dt] seconds. Call once per frame. */
  fun step(dt: Float, features: AudioFeatures, nowMs: Long) {
    detect(features, nowMs)
    env *= exp(-dt / (releaseSec * 1.2f))

    // Sustained 808 / bassline level: rises quickly once held, falls slowly.
    val held = heldTarget
    sub808 += (held - sub808) * (1f - exp(-dt / (if (held > sub808) 0.07f else 0.32f)))
    val high = held > 0.35f
    if (high && !wasHigh && nowMs - lastOnsetMs > 220L) {
      lastOnsetMs = nowMs
      side = -side // every new 808 note swings to the other side
    }
    wasHigh = high
    val wedgeRad = Math.toRadians(wedgeDeg.toDouble()).toFloat()
    leanTarget = side * wedgeRad * 0.30f * sub808
    lean += (leanTarget - lean) * (1f - exp(-dt / 0.16f))

    frameCount++
    if (dt > 0.024f) slowFrames++
    if (frameCount >= 60) {
      if (slowFrames > 25 && curDots > 140) {
        curDots = (curDots * 0.8f).toInt()
        rebuild()
      }
      frameCount = 0
      slowFrames = 0
    }

    val glide = 1f - exp(-dt / 0.12f)
    for (a in arcs) {
      val drive = if (a.sustained) sub808 else env
      val goal = restLevel + (1f - restLevel) * (drive * a.gain).coerceAtMost(1f)
      a.amp += (goal - a.amp) * (1f - exp(-dt / (if (goal > a.amp) a.attack else a.release)))
      a.lo += (a.tLo - a.lo) * glide
      a.hi += (a.tHi - a.hi) * glide
      a.len += (a.tLen - a.len) * glide
      a.a1 += (a.tA1 - a.a1) * glide
      a.a2 += (a.tA2 - a.a2) * glide
      val sp = dt * (0.4f + a.amp)
      a.p1 += a.s1 * sp
      a.p2 += a.s2 * sp
      a.p3 += a.s3 * sp
    }
  }

  /**
   * Draw the arcs. The apex is [apexX],[apexY]; the drawing area is [left]..[right] wide and
   * [apexY]-[top] tall.
   */
  fun draw(canvas: Canvas, left: Float, right: Float, top: Float, apexY: Float, density: Float) {
    // Idle: draw nothing; fade the whole fan in and out with the kick envelope.
    val kickFade = (env / 0.12f).coerceIn(0f, 1f)
    val subFade = (sub808 / 0.12f).coerceIn(0f, 1f)
    if (env < 0.004f && sub808 < 0.004f) return

    val w = right - left
    val h = apexY - top
    val cx = (left + right) / 2f
    val wedge = Math.toRadians(wedgeDeg.toDouble()).toFloat()
    val n = sinT.size
    val inv = 1f / (n - 1)
    val dTh = PI.toFloat() * inv
    val edge = max(2, (n * 0.06f).toInt())

    dotPaint.strokeWidth = max(0.8f, dotSizeDp * density)

    for (a in arcs) {
      val wig = wiggle * (0.35f + 0.65f * a.amp)
      // Spacing follows the level: quiet arcs hug the vertical centre line, loud ones fan out.
      val spread = 0.4f + 0.6f * a.amp.coerceAtMost(1f)
      val centre = ((a.lo + a.hi) / 2f + (if (a.sustained) lean else 0f)) * spread
      val half = (a.hi - a.lo) / 2f * (0.85f + 0.15f * a.amp) * spread
      val fade = if (a.sustained) subFade else kickFade
      val reach = a.len * a.amp
      val w1 = wig * a.a1
      val w2 = wig * a.a2
      val w3 = wig * a.a3 * 0.25f

      var sA = sin(a.p1)
      var cA = cos(a.p1)
      val sdA = sin(a.k1 * dTh)
      val cdA = cos(a.k1 * dTh)
      var sB = sin(a.p2)
      var cB = cos(a.p2)
      val sdB = sin(a.k2 * dTh)
      val cdB = cos(a.k2 * dTh)
      var sC = sin(a.p3)
      var cC = cos(a.p3)
      val sdC = sin(a.k3 * dTh)
      val cdC = cos(a.k3 * dTh)

      for (i in 0 until n) {
        val t = i * inv
        var phi = centre + half * (2f * t - 1f) + w3 * sC * sinT[i]
        phi = phi.coerceIn(-wedge, wedge)
        val c = cos(phi)
        val s = sin(phi)
        val lim = min(h / max(c, 0.01f), (w / 2f) / max(abs(s), 0.01f))
        var r = reach * lim * a.sp[i] * (1f + w1 * sA + w2 * sB)
        if (r < 0f) r = 0f
        r = softLimit(r, lim)
        pts[2 * i] = cx + r * s
        pts[2 * i + 1] = apexY - r * c

        val nA = sA * cdA + cA * sdA
        cA = cA * cdA - sA * sdA
        sA = nA
        val nB = sB * cdB + cB * sdB
        cB = cB * cdB - sB * sdB
        sB = nB
        val nC = sC * cdC + cC * sdC
        cC = cC * cdC - sC * sdC
        sC = nC
      }

      val baseA = 255f * a.bright * (0.30f + 0.70f * a.amp) * fade
      dotPaint.alpha = baseA.toInt().coerceIn(0, 255)
      canvas.drawPoints(pts, 2 * edge, (n - 2 * edge) * 2, dotPaint)
      dotPaint.alpha = (baseA * apexFade).toInt().coerceIn(0, 255)
      canvas.drawPoints(pts, 0, edge * 2, dotPaint)
      canvas.drawPoints(pts, (n - edge) * 2, edge * 2, dotPaint)
    }
  }

  private fun softLimit(r: Float, lim: Float): Float {
    val k = lim * 0.92f
    if (r <= k) return r
    val room = lim - k
    return k + room * (1f - exp(-(r - k) / room))
  }

  private companion object {
    const val GATE_CLEAN = 0.55f
    const val GATE_VOICED = 0.72f
    val ACCENT = android.graphics.Color.rgb(40, 215, 225)
  }
}

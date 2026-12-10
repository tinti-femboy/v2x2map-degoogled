package org.opentrafficmap.receiver.hud.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import org.opentrafficmap.receiver.hud.AdviceKind
import org.opentrafficmap.receiver.hud.HudSnapshot
import org.opentrafficmap.receiver.hud.SpeedUnit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The hero graphic: a 270° speed gauge whose outer rim carries the recommended speed band, the speed
 * limit and the RSU's own advisory speed, with the speed itself as the big number in the middle.
 */
class GaugePanel(private val k: Kit) {

    private val start = 135f
    private val sweep = 270f

    fun top(s: HudSnapshot): Double {
        val unit = s.config.unit
        if (s.config.gaugeMax > 0) return s.config.gaugeMax
        val limit = s.approach?.speedLimitMps?.let { unit.fromMps(it) } ?: 0.0
        val want = max(unit.fromMps(s.config.vMaxMps) * 1.25, unit.fromMps(s.ride.maxMps) * 1.05)
        val minTop = when (unit) { SpeedUnit.KMH -> 30.0; SpeedUnit.MPH -> 20.0; SpeedUnit.MS -> 8.0 }
        val step = if (unit == SpeedUnit.MS) 2.0 else 5.0
        return Fmt.niceCeil(max(minTop, max(want, min(limit, want * 1.3))), step)
    }

    /**
     * The speed to show in this frame. While the motion sensors carry the speed, the snapshot (10 Hz) is
     * extrapolated to the frame with the smoothed acceleration, so the number counts up at the display's rate
     * when accelerating hard instead of in 10 Hz steps; the gauge then asks for a redraw every frame.
     */
    private fun displaySpeed(s: HudSnapshot): Double {
        if (!s.fused || !s.hasFix) return s.speedMps
        val acc = s.accelMps2
        if (abs(acc) < 0.3) return s.speedMps
        k.animating = true
        return max(0.0, s.speedMps + acc * k.frameLagS)
    }

    private fun ang(frac: Double): Float = (start + sweep * frac.coerceIn(0.0, 1.0)).toFloat()

    fun draw(c: Canvas, area: RectF, s: HudSnapshot) {
        val unit = s.config.unit
        val top = top(s)
        val radius = min(area.width() * 0.40f, area.height() * 0.44f)
        val cx = area.centerX()
        val cy = area.top + area.height() * 0.5f - radius * 0.02f
        val sw = radius * 0.105f
        val pal = k.pal
        val speed = displaySpeed(s)
        val v = unit.fromMps(speed)
        val frac = (v / top).coerceIn(0.0, 1.0)
        val adv = s.approach?.advice

        // faint backing disc and track
        k.circle(c, cx, cy, radius + sw * 0.9f, k.alpha(pal.panel, 0.55f))
        k.arc(c, cx, cy, radius, start, sweep, pal.track, sw, Paint.Cap.ROUND)

        // ticks and labels
        val major = if (unit == SpeedUnit.MS) 2.0 else if (top > 60) 20.0 else 10.0
        val minor = major / 2
        var t = 0.0
        while (t <= top + 1e-6) {
            val a = Math.toRadians(ang(t / top).toDouble())
            val isMajor = abs(t / major - Math.round(t / major)) < 1e-6
            val r0 = radius - sw * 0.8f
            val r1 = r0 - sw * (if (isMajor) 0.85f else 0.45f)
            k.linePx(c, cx + (r0 * cos(a)).toFloat(), cy + (r0 * sin(a)).toFloat(), cx + (r1 * cos(a)).toFloat(), cy + (r1 * sin(a)).toFloat(),
                if (isMajor) pal.text2 else pal.text3, if (isMajor) k.dp(1.6f) else k.dp(1f), Paint.Cap.BUTT)
            if (isMajor) {
                val rl = r1 - sw * 0.9f
                k.textMid(c, String.format("%.0f", t), cx + (rl * cos(a)).toFloat(), cy + (rl * sin(a)).toFloat(), radius / k.density * 0.115f, pal.text2, Paint.Align.CENTER, Face.MEDIUM)
            }
            t += minor
        }

        // recommended band on the outer rim
        val rim = radius + sw * 0.95f
        if (adv != null && adv.hasBand) {
            val lo = unit.fromMps(adv.loMps)
            val hi = unit.fromMps(adv.hiMps)
            val col = when (adv.kind) { AdviceKind.HOLD -> pal.good; else -> pal.warn }
            val a0 = ang(lo / top)
            val a1 = ang(hi / top)
            k.arc(c, cx, cy, rim, a0, max(a1 - a0, 1.5f), k.alpha(col, 0.28f), sw * 0.62f, Paint.Cap.BUTT)
            k.arc(c, cx, cy, rim, a0, max(a1 - a0, 1.5f), col, sw * 0.26f, Paint.Cap.ROUND)
        }
        // speed limit
        s.approach?.speedLimitMps?.let { lim ->
            val a = Math.toRadians(ang(unit.fromMps(lim) / top).toDouble())
            k.linePx(c, cx + ((radius - sw * 0.7f) * cos(a)).toFloat(), cy + ((radius - sw * 0.7f) * sin(a)).toFloat(),
                cx + ((radius + sw * 0.7f) * cos(a)).toFloat(), cy + ((radius + sw * 0.7f) * sin(a)).toFloat(), pal.bad, k.dp(2.4f), Paint.Cap.BUTT)
        }
        // value arc as a gradient of short segments
        if (frac > 0.002) {
            val n = (frac * 60).toInt().coerceAtLeast(1)
            for (i in 0 until n) {
                val f0 = frac * i / n
                val f1 = frac * (i + 1) / n
                k.arc(c, cx, cy, radius, ang(f0), (ang(f1) - ang(f0)) + 0.7f, colorAt(f0), sw, Paint.Cap.BUTT)
            }
            if (frac > 0.04) k.circle(c, cx + (radius * cos(Math.toRadians(start.toDouble()))).toFloat(), cy + (radius * sin(Math.toRadians(start.toDouble()))).toFloat(), sw / 2f, colorAt(0.0))
            advisoryMarker(c, cx, cy, radius, sw, top, s)
            val ea = Math.toRadians(ang(frac).toDouble())
            val ex = cx + (radius * cos(ea)).toFloat()
            val ey = cy + (radius * sin(ea)).toFloat()
            k.circle(c, ex, ey, sw * 0.5f, colorAt(frac))
            k.circle(c, ex, ey, sw * 0.82f, pal.text)
            k.circle(c, ex, ey, sw * 0.5f, colorAt(frac))
        } else {
            advisoryMarker(c, cx, cy, radius, sw, top, s)
            val ea = Math.toRadians(start.toDouble())
            k.circle(c, cx + (radius * cos(ea)).toFloat(), cy + (radius * sin(ea)).toFloat(), sw * 0.8f, pal.text)
        }

        // the number
        val text = Fmt.speed(speed, unit, 1)
        val dot = text.indexOf('.')
        val intPart = if (dot >= 0) text.substring(0, dot) else text
        val decPart = if (dot >= 0) text.substring(dot) else ""
        val bigDp = radius / k.density * 0.74f
        val decDp = bigDp * 0.5f
        val wInt = k.measure(intPart, bigDp, Face.BOLD)
        val wDec = k.measure(decPart, decDp, Face.BOLD)
        val x0 = cx - (wInt + wDec) / 2f
        val baseline = cy + radius * 0.28f
        k.text(c, intPart, x0, baseline, bigDp, if (s.hasFix) pal.text else pal.text3, Paint.Align.LEFT, Face.BOLD)
        k.text(c, decPart, x0 + wInt, baseline, decDp, k.alpha(pal.text, 0.7f), Paint.Align.LEFT, Face.BOLD)
        k.text(c, unit.label, cx, baseline + radius * 0.2f, radius / k.density * 0.15f, pal.text2, Paint.Align.CENTER, Face.MEDIUM, 0.06f)

        // acceleration in the opening at the bottom
        val acc = s.accelMps2
        val accText = if (!s.hasFix) k.text.t(S.IDLE_NO_GPS) else if (abs(acc) < 0.12) "—" else
            (if (acc > 0) "▲ " else "▼ ") + Fmt.signed(acc, 1) + " m/s²"
        val accCol = if (!s.hasFix) pal.bad else if (abs(acc) < 0.12) pal.text3 else if (acc > 0) pal.accent else pal.warn
        k.text(c, accText, cx, cy + radius * 0.93f, radius / k.density * 0.125f, accCol, Paint.Align.CENTER, Face.MEDIUM)
    }

    /** The speed the signal itself advises (SPATEM advisory speed): a diamond on the track, so it never leaves the gauge. */
    private fun advisoryMarker(c: Canvas, cx: Float, cy: Float, radius: Float, sw: Float, top: Double, s: HudSnapshot) {
        val adv = s.approach?.primary?.forecast?.advisory?.speedMps ?: return
        val f = s.config.unit.fromMps(adv) / top
        if (f !in 0.0..1.0) return
        val a = Math.toRadians(ang(f).toDouble())
        val x = cx + (radius * cos(a)).toFloat()
        val y = cy + (radius * sin(a)).toFloat()
        val r = sw * 0.7f
        k.polygon(c, k.pal.bg, x, y - r * 1.35f, x + r * 1.1f, y, x, y + r * 1.35f, x - r * 1.1f, y)
        k.polygon(c, k.pal.accent, x, y - r, x + r * 0.8f, y, x, y + r, x - r * 0.8f, y)
    }

    private fun colorAt(f: Double): Int {
        val pal = k.pal
        return if (f < 0.5) k.mix(pal.info, pal.accent, (f * 2).toFloat()) else k.mix(pal.accent, pal.good, ((f - 0.5) * 2).toFloat())
    }
}

package org.opentrafficmap.receiver.hud.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.opentrafficmap.receiver.hud.HudSnapshot
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Phase ribbon: the announced signal programme for the next 30–90 s as coloured segments, with a marker
 * where the rider arrives at the current speed and a bracket where the recommended speed would arrive.
 */
class RibbonPanel(private val k: Kit) {

    private val clip = Path()

    fun draw(c: Canvas, area: RectF, s: HudSnapshot) {
        val pal = k.pal
        val t = k.text
        k.panel(c, area, 14f, pal.panel, pal.stroke)
        val ap = s.approach
        val fc = ap?.primary?.forecast
        val adv = ap?.advice

        val padX = k.dp(12f)
        val left = area.left + padX
        val right = area.right - padX
        val barH = min(k.dp(24f), area.height() * 0.30f)
        val barTop = area.top + area.height() * 0.46f
        val barBottom = barTop + barH

        // title
        k.text(c, if (ap == null) "" else t.t(S.ETA).uppercase() + "  " + (adv?.etaS?.let { Fmt.secs(it) } ?: "—"),
            left, area.top + k.dp(19f), 12f, pal.text2, Paint.Align.LEFT, Face.BOLD, 0.06f)
        if (fc == null) {
            k.textMid(c, if (ap == null) t.t(S.CH_NO_APPROACH) else t.t(S.ADV_NO_TIMING), area.centerX(), area.centerY() + k.dp(6f), 13f, pal.text3, Paint.Align.CENTER, Face.REGULAR)
            return
        }

        // horizon
        val eta = adv?.etaS
        val recEta = if (adv != null && adv.hasBand && ap.distM > 1.0) ap.distM / max(0.5, (adv.loMps + adv.hiMps) / 2) else null
        val recEtaFast = if (adv != null && adv.hasBand && adv.hiMps > 0.1) ap.distM / adv.hiMps else null
        val recEtaSlow = if (adv != null && adv.hasBand && adv.loMps > 0.1) ap.distM / adv.loMps else null
        var horizon = 30.0
        for (v in listOf(eta, recEta, recEtaSlow)) if (v != null && v.isFinite()) horizon = max(horizon, v + 12.0)
        val known = fc.knownUntilS
        if (known.isFinite()) horizon = max(horizon, min(known, 90.0))
        horizon = min(90.0, ceil(horizon / 10.0) * 10.0)
        val w = right - left
        fun xAt(sec: Double): Float = left + (w * (sec / horizon).coerceIn(0.0, 1.0)).toFloat()

        // bar, clipped to rounded ends
        k.r.set(left, barTop, right, barBottom)
        c.save()
        clip.reset()
        clip.addRoundRect(k.r, barH / 2, barH / 2, Path.Direction.CW)
        c.clipPath(clip)
        k.rect(c, left, barTop, right, barBottom, pal.track)
        val phases = fc.phases
        for ((i, p) in phases.withIndex()) {
            val start = if (i == 0) 0.0 else (p.startS ?: phases[i - 1].endS ?: continue)
            val end = p.endS ?: if (i == phases.lastIndex) Double.POSITIVE_INFINITY else (phases[i + 1].startS ?: continue)
            if (end <= 0.0 || start >= horizon) continue
            val xa = xAt(max(start, 0.0))
            val xb = xAt(min(end, horizon))
            val col = pal.lamp(p.color)
            k.rect(c, xa, barTop, xb, barBottom, k.alpha(col, 0.92f))
            // uncertainty of the end: lighter band between earliest and latest end
            val lo = p.endMinS; val hi = p.endMaxS
            if (lo != null && hi != null && hi - lo > 1.0) {
                k.rect(c, xAt(max(lo, 0.0)), barTop, xAt(min(hi, horizon)), barBottom, k.alpha(0xFFFFFFFF.toInt(), 0.30f))
            }
            if (xb - xa > k.dp(36f)) {
                val label = labelFor(p.endS?.let { it - max(start, 0.0) })
                if (label.isNotEmpty()) k.textMid(c, label, (xa + xb) / 2, (barTop + barBottom) / 2, 11f, if (pal.dark) pal.bg else 0xFF000000.toInt(), Paint.Align.CENTER, Face.BOLD)
            }
        }
        // beyond the announced programme
        if (known.isFinite() && known < horizon) {
            val xa = xAt(max(known, 0.0))
            k.rect(c, xa, barTop, right, barBottom, k.alpha(pal.panel2, 0.9f))
            k.textMid(c, "?", (xa + right) / 2, (barTop + barBottom) / 2, 12f, pal.text3, Paint.Align.CENTER, Face.BOLD)
        }
        c.restore()
        k.outline(c, k.r.also { it.set(left, barTop, right, barBottom) }, barH / 2 / k.density, pal.stroke, 1f)

        // recommended arrival bracket above the bar
        if (recEtaFast != null && recEtaSlow != null && recEtaSlow.isFinite()) {
            val xa = xAt(recEtaFast); val xb = xAt(recEtaSlow)
            val y = barTop - k.dp(6f)
            val col = pal.good
            k.line(c, xa, y, max(xb, xa + k.dp(3f)), y, col, 3f, Paint.Cap.ROUND)
            k.line(c, xa, y - k.dp(3f), xa, barTop - k.dp(1f), col, 1.4f, Paint.Cap.BUTT)
            k.line(c, max(xb, xa + k.dp(3f)), y - k.dp(3f), max(xb, xa + k.dp(3f)), barTop - k.dp(1f), col, 1.4f, Paint.Cap.BUTT)
        }

        // "now" tick and ETA marker
        k.line(c, left, barTop - k.dp(3f), left, barBottom + k.dp(3f), pal.text, 1.6f, Paint.Cap.BUTT)
        if (eta != null && eta.isFinite()) {
            val x = xAt(min(eta, horizon))
            val over = eta > horizon
            k.line(c, x, barTop - k.dp(5f), x, barBottom + k.dp(5f), pal.text, 2.6f, Paint.Cap.ROUND)
            k.polygon(c, pal.text, x - k.dp(5f), barBottom + k.dp(9f), x + k.dp(5f), barBottom + k.dp(9f), x, barBottom + k.dp(3.5f))
            if (over) k.textMid(c, "›", x - k.dp(7f), (barTop + barBottom) / 2, 18f, pal.text, Paint.Align.RIGHT, Face.BOLD)
        }

        // axis labels (not under the ETA marker, which would hide them)
        var tick = 0
        val step = if (horizon <= 40) 10 else 15
        val etaX = if (eta != null && eta.isFinite()) xAt(min(eta, horizon)) else -1000f
        while (tick <= horizon) {
            val x = xAt(tick.toDouble())
            if (tick > 0) k.line(c, x, barBottom, x, barBottom + k.dp(3f), pal.text3, 1f, Paint.Cap.BUTT)
            val label = if (tick == 0) t.t(S.CH_NOW) else "$tick" + t.t(S.SECONDS_SHORT)
            val clash = Math.abs(x - etaX) < k.dp(if (tick == 0) 30f else 20f)
            if (!clash) k.text(c, label, x, area.bottom - k.dp(7f), 10f, pal.text3, if (tick == 0) Paint.Align.LEFT else Paint.Align.CENTER, Face.MEDIUM)
            tick += step
        }
    }

    private fun labelFor(len: Double?): String = if (len == null || len > 3000) "" else Fmt.secs(len)
}

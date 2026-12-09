package org.opentrafficmap.receiver.hud.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.opentrafficmap.receiver.cits.SignalColor
import org.opentrafficmap.receiver.hud.HudSnapshot
import org.opentrafficmap.receiver.hud.SpeedUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Charts and tables of the ANALYSIS page. */
class AnalysisPanels(private val k: Kit) {

    private val clip = Path()
    private val tile = RectF()

    // ------------------------------------------------------------------ helpers

    private fun niceStep(range: Double, ticks: Int): Double {
        val raw = range / ticks
        val mag = Math.pow(10.0, Math.floor(Math.log10(raw)))
        val f = raw / mag
        return mag * when { f <= 1.0 -> 1.0; f <= 2.0 -> 2.0; f <= 5.0 -> 5.0; else -> 10.0 }
    }

    private fun title(c: Canvas, area: RectF, label: String, right: String = "") {
        val pal = k.pal
        k.text(c, label, area.left + k.dp(12f), area.top + k.dp(19f), 11f, pal.text2, Paint.Align.LEFT, Face.BOLD, 0.08f)
        if (right.isNotEmpty()) k.text(c, right, area.right - k.dp(12f), area.top + k.dp(19f), 11f, pal.text3, Paint.Align.RIGHT, Face.MEDIUM)
    }

    private fun lampOrOff(col: SignalColor?): Int = if (col == null || col == SignalColor.UNKNOWN) k.pal.sigOff else k.pal.lamp(col)

    // ------------------------------------------------------------------- stats grid

    fun stats(c: Canvas, area: RectF, s: HudSnapshot, columns: Int) {
        val pal = k.pal
        val t = k.text
        val unit = s.config.unit
        val st = s.ride
        val moving = if (st.elapsedS > 1) (st.movingS / st.elapsedS * 100).toInt() else 0
        val cross = st.crossings
        val greenShare = if (cross > 0) (st.greenCrossings * 100.0 / cross).toInt() else -1
        data class T(val label: String, val value: String, val sub: String, val color: Int)
        val tiles = listOf(
            T(t.t(S.STATS_DISTANCE), Fmt.km(st.distanceM, unit).substringBefore(' '), if (unit == SpeedUnit.MPH) "mi" else "km", pal.text),
            T(t.t(S.STATS_TIME), Fmt.clock(st.elapsedS), "$moving% " + t.t(S.STATS_MOVING).lowercase(), pal.text),
            T(t.t(S.STATS_AVG), Fmt.speed(st.avgMovingMps, unit, 1), unit.label, pal.accent),
            T(t.t(S.STATS_MAX), Fmt.speed(st.maxMps, unit, 1), unit.label, pal.info),
            T(t.t(S.STATS_STOPS), "${st.stops}", if (st.stoppedS > 1) Fmt.clock(st.stoppedS) else "", if (st.stops == 0) pal.good else pal.warn),
            T(t.t(S.STATS_GREEN), if (greenShare >= 0) "$greenShare%" else "—", if (cross > 0) "${st.greenCrossings}/$cross" else "", if (greenShare < 0) pal.text3 else if (greenShare >= 80) pal.good else if (greenShare >= 50) pal.warn else pal.bad),
            T(t.t(S.STATS_RED_WAIT), Fmt.clock(st.redWaitS), "", if (st.redWaitS < 1) pal.text3 else pal.bad),
            T(t.t(S.STATS_CLIMB), String.format(java.util.Locale.ROOT, "%.0f", if (unit == SpeedUnit.MPH) s.climbM * 3.28084 else s.climbM), unit.distanceLabel, pal.text),
        )
        val rows = Math.ceil(tiles.size / columns.toDouble()).toInt()
        val gap = k.dp(6f)
        val cw = (area.width() - gap * (columns - 1)) / columns
        val ch = (area.height() - gap * (rows - 1)) / rows
        for ((i, tl) in tiles.withIndex()) {
            val col = i % columns; val row = i / columns
            val l = area.left + col * (cw + gap)
            val tp = area.top + row * (ch + gap)
            tile.set(l, tp, l + cw, tp + ch)
            k.panel(c, tile, 12f, pal.panel, pal.stroke)
            k.text(c, tl.label, l + k.dp(10f), tp + k.dp(16f), k.fit(tl.label, cw - k.dp(18f), 10f, Face.BOLD, 6.5f, 0.08f), pal.text3, Paint.Align.LEFT, Face.BOLD, 0.08f)
            val valueDp = min(26f, ch / k.density * 0.42f)
            val size = k.fit(tl.value, cw - k.dp(20f), valueDp, Face.BOLD, 12f)
            k.text(c, tl.value, l + k.dp(10f), tp + ch * 0.66f, size, tl.color, Paint.Align.LEFT, Face.BOLD)
            if (tl.sub.isNotEmpty()) k.text(c, tl.sub, l + k.dp(10f), tp + ch - k.dp(8f), k.fit(tl.sub, cw - k.dp(18f), 10f, Face.MEDIUM, 7f), pal.text2, Paint.Align.LEFT, Face.MEDIUM)
        }
    }

    // ------------------------------------------------------------------ speed chart

    fun speedChart(c: Canvas, area: RectF, s: HudSnapshot) {
        val pal = k.pal
        val t = k.text
        val unit = s.config.unit
        k.panel(c, area, 14f, pal.panel, pal.stroke)
        title(c, area, t.t(S.CH_SPEED) + " · " + unit.label,
            t.t(S.CH_AVG) + " " + Fmt.speed(s.ride.avgMovingMps, unit, 1) + "   " + t.t(S.STATS_MAX).lowercase() + " " + Fmt.speed(s.ride.maxMps, unit, 1))

        val series = s.series
        val padL = k.dp(34f); val padR = k.dp(12f); val padT = k.dp(28f)
        val accH = min(k.dp(38f), area.height() * 0.22f)
        val padB = k.dp(34f) + accH + k.dp(10f)
        val plot = RectF(area.left + padL, area.top + padT, area.right - padR, area.bottom - padB)
        val accTop = plot.bottom + k.dp(38f)
        if (series.size < 2 || plot.width() < 10f) {
            k.textMid(c, t.t(S.IDLE_NO_GPS), area.centerX(), area.centerY(), 13f, pal.text3, Paint.Align.CENTER)
            return
        }
        val now = s.nowMs
        val windowS = (s.config.historyMin * 60.0).coerceAtLeast(60.0)
        val elapsedS = (now - series.first().timeMs) / 1000.0
        val w = min(windowS, max(60.0, elapsedS + 5.0))
        val t0 = now - (w * 1000).toLong()
        fun xAt(ms: Long): Float = plot.left + (plot.width() * ((ms - t0) / (w * 1000.0))).toFloat().coerceIn(0f, plot.width())

        var vMax = 0.0
        for (p in series) if (p.timeMs >= t0) vMax = max(vMax, unit.fromMps(p.speedMps))
        val yMax = max(Fmt.niceCeil(vMax * 1.12, if (unit == SpeedUnit.MS) 2.0 else 5.0), if (unit == SpeedUnit.MS) 6.0 else 20.0)
        fun yAt(v: Double): Float = plot.bottom - (plot.height() * (v / yMax)).toFloat().coerceIn(0f, plot.height())

        // grid
        val step = niceStep(yMax, 4)
        var g = 0.0
        while (g <= yMax + 1e-6) {
            val y = yAt(g)
            k.line(c, plot.left, y, plot.right, y, k.alpha(pal.text3, if (g == 0.0) 0.7f else 0.22f), 1f, Paint.Cap.BUTT)
            k.text(c, String.format(java.util.Locale.ROOT, "%.0f", g), plot.left - k.dp(6f), y + k.dp(4f), 10f, pal.text3, Paint.Align.RIGHT, Face.MEDIUM)
            g += step
        }
        // x labels
        val xStep = if (w <= 90) 15 else if (w <= 200) 30 else 60
        var tx = 0
        while (tx <= w) {
            val ms = now - (tx * 1000L)
            val x = xAt(ms)
            if (tx > 0) k.line(c, x, plot.bottom, x, plot.bottom + k.dp(3f), pal.text3, 1f, Paint.Cap.BUTT)
            val label = if (tx == 0) t.t(S.CH_NOW) else if (tx < 60) "−$tx" + t.t(S.SECONDS_SHORT) else "−" + Fmt.clock(tx.toDouble())
            k.text(c, label, x, plot.bottom + k.dp(14f), 10f, pal.text3, if (tx == 0) Paint.Align.RIGHT else Paint.Align.CENTER, Face.MEDIUM)
            tx += xStep
        }

        c.save()
        clip.reset(); clip.addRect(plot.left - 1f, plot.top - k.dp(6f), plot.right + 1f, plot.bottom + 1f, Path.Direction.CW); c.clipPath(clip)
        // stops
        var stopStart = -1L
        for (p in series) {
            if (p.timeMs < t0) continue
            val still = p.speedMps < 0.6
            if (still && stopStart < 0) stopStart = p.timeMs
            if (!still && stopStart >= 0) { k.rect(c, xAt(stopStart), plot.top, xAt(p.timeMs), plot.bottom, k.alpha(pal.bad, 0.11f)); stopStart = -1 }
        }
        if (stopStart >= 0) k.rect(c, xAt(stopStart), plot.top, xAt(now), plot.bottom, k.alpha(pal.bad, 0.11f))

        // area + line
        val pts = series.filter { it.timeMs >= t0 - 2000 }
        if (pts.size >= 2) {
            k.path.reset()
            k.path.moveTo(xAt(pts[0].timeMs), plot.bottom)
            for (p in pts) k.path.lineTo(xAt(p.timeMs), yAt(unit.fromMps(p.speedMps)))
            k.path.lineTo(xAt(pts.last().timeMs), plot.bottom)
            k.path.close()
            k.fillPath(c, k.alpha(pal.accent, 0.16f))
            // line coloured by speed relative to the axis: blue (slow) → green (fast)
            for (i in 1 until pts.size) {
                val f = (unit.fromMps(pts[i].speedMps) / yMax).toFloat()
                val col = if (f < 0.5f) k.mix(pal.info, pal.accent, f * 2) else k.mix(pal.accent, pal.good, (f - 0.5f) * 2)
                k.linePx(c, xAt(pts[i - 1].timeMs), yAt(unit.fromMps(pts[i - 1].speedMps)), xAt(pts[i].timeMs), yAt(unit.fromMps(pts[i].speedMps)), col, k.dp(2.2f))
            }
        }
        // average
        if (s.ride.avgMovingMps > 0.5) {
            val y = yAt(unit.fromMps(s.ride.avgMovingMps))
            k.line(c, plot.left, y, plot.right, y, k.alpha(pal.text, 0.55f), 1.2f, Paint.Cap.BUTT, floatArrayOf(4f, 4f))
        }
        // crossings: flag per stop-line passage
        for (cr in s.crossings) {
            if (cr.timeMs < t0) continue
            val x = xAt(cr.timeMs)
            val col = lampOrOff(cr.color)
            k.line(c, x, plot.top, x, plot.bottom, k.alpha(col, 0.55f), 1.2f, Paint.Cap.BUTT, floatArrayOf(2f, 3f))
            k.circle(c, x, plot.top + k.dp(2f), k.dp(4.5f), col)
        }
        c.restore()

        // max marker
        val mx = pts.maxByOrNull { it.speedMps }
        if (mx != null && mx.speedMps > 1.0) {
            val x = xAt(mx.timeMs); val y = yAt(unit.fromMps(mx.speedMps))
            k.circle(c, x, y, k.dp(3.2f), pal.text)
            k.text(c, Fmt.speed(mx.speedMps, unit, 1), min(max(x, plot.left + k.dp(20f)), plot.right - k.dp(20f)), y - k.dp(7f), 10f, pal.text, Paint.Align.CENTER, Face.BOLD)
        }
        // current value
        val last = series.last()
        val lx = xAt(last.timeMs); val ly = yAt(unit.fromMps(last.speedMps))
        k.circle(c, lx, ly, k.dp(6f), k.alpha(pal.accent, 0.3f))
        k.circle(c, lx, ly, k.dp(3.6f), pal.accent)

        // acceleration strip
        k.text(c, t.t(S.CH_ACCEL), area.left + k.dp(12f), accTop - k.dp(5f), 9f, pal.text3, Paint.Align.LEFT, Face.BOLD, 0.08f)
        val mid = accTop + accH / 2
        k.line(c, plot.left, mid, plot.right, mid, k.alpha(pal.text3, 0.5f), 1f, Paint.Cap.BUTT)
        val barW = max(k.dp(1.5f), plot.width() / (w.toFloat() * 1.0f))
        c.save()
        clip.reset(); clip.addRect(plot.left, accTop, plot.right, accTop + accH, Path.Direction.CW); c.clipPath(clip)
        for (p in series) {
            if (p.timeMs < t0) continue
            val a = p.accelMps2.coerceIn(-3.0, 3.0)
            if (abs(a) < 0.05) continue
            val h = (accH / 2 * (abs(a) / 3.0)).toFloat()
            val x = xAt(p.timeMs)
            if (a > 0) k.rect(c, x - barW / 2, mid - h, x + barW / 2, mid, k.alpha(pal.accent, 0.9f))
            else k.rect(c, x - barW / 2, mid, x + barW / 2, mid + h, k.alpha(pal.warn, 0.9f))
        }
        c.restore()
        k.text(c, "+3", plot.left - k.dp(6f), accTop + k.dp(8f), 9f, pal.text3, Paint.Align.RIGHT, Face.MEDIUM)
        k.text(c, "−3", plot.left - k.dp(6f), accTop + accH, 9f, pal.text3, Paint.Align.RIGHT, Face.MEDIUM)
    }

    // ------------------------------------------------------------------ time–space

    /**
     * Time on x (past left of the "now" line, future right), distance to the stop line on y (stop line at the
     * bottom). The signal programme runs along the bottom edge; the rider's path is a line that must reach the
     * bottom while the strip under it is green. The green wedge is the speed range that does so.
     */
    fun timeSpace(c: Canvas, area: RectF, s: HudSnapshot) {
        val pal = k.pal
        val t = k.text
        val unit = s.config.unit
        k.panel(c, area, 14f, pal.panel, pal.stroke)
        val ap = s.approach
        title(c, area, t.t(S.CH_TIMESPACE), ap?.let { Fmt.dist(it.distM, unit) + " " + t.t(S.TO_STOP_LINE) } ?: "")
        val fc = ap?.primary?.forecast
        if (ap == null || fc == null) {
            k.textMid(c, t.t(S.CH_NO_APPROACH), area.centerX(), area.centerY(), 13f, pal.text3, Paint.Align.CENTER)
            return
        }
        val padL = k.dp(40f); val padR = k.dp(12f); val padT = k.dp(28f); val stripH = k.dp(14f); val padB = k.dp(22f)
        val plot = RectF(area.left + padL, area.top + padT, area.right - padR, area.bottom - padB - stripH - k.dp(4f))
        val stripTop = plot.bottom + k.dp(4f)
        val strip = RectF(plot.left, stripTop, plot.right, stripTop + stripH)

        val nowMs = s.nowMs
        val trace = ap.trace
        val pastS = if (trace.isEmpty()) 20.0 else min(45.0, max(15.0, (nowMs - trace.first().timeMs) / 1000.0 + 2.0))
        val adv = ap.advice
        var futureS = 30.0
        val eta = adv.etaS
        if (eta != null && eta.isFinite()) futureS = max(futureS, eta + 8.0)
        if (adv.hasBand && adv.loMps > 0.1) futureS = max(futureS, ap.distM / adv.loMps + 8.0)
        adv.nextOpenS?.let { if (it.isFinite()) futureS = max(futureS, it + 15.0) }
        if (fc.knownUntilS.isFinite()) futureS = max(futureS, min(fc.knownUntilS, 90.0))
        futureS = min(90.0, ceil(futureS / 10.0) * 10.0)
        val total = pastS + futureS
        val maxDist = max(Fmt.niceCeil(max(ap.distM, trace.maxOfOrNull { it.distM } ?: 0.0) * 1.08, if (unit == SpeedUnit.MPH) 50.0 else 20.0), 40.0)
        fun xAt(sec: Double): Float = plot.left + (plot.width() * ((sec + pastS) / total)).toFloat()
        fun yAt(d: Double): Float = plot.bottom - (plot.height() * (d / maxDist).coerceIn(0.0, 1.05)).toFloat()
        val nowX = xAt(0.0)

        // distance grid + labels
        val step = niceStep(maxDist, 4)
        var g = 0.0
        while (g <= maxDist + 1e-6) {
            val y = yAt(g)
            k.line(c, plot.left, y, plot.right, y, k.alpha(pal.text3, if (g == 0.0) 0.0f else 0.2f), 1f, Paint.Cap.BUTT)
            k.text(c, String.format(java.util.Locale.ROOT, "%.0f", unit.distance(g)), plot.left - k.dp(6f), y + k.dp(4f), 10f, pal.text3, Paint.Align.RIGHT, Face.MEDIUM)
            g += step
        }
        // time grid
        val tStep = if (total <= 60) 10 else 15
        var tt = -((pastS / tStep).toInt() * tStep)
        while (tt <= futureS) {
            val x = xAt(tt.toDouble())
            k.line(c, x, plot.top, x, strip.bottom, k.alpha(pal.text3, if (tt == 0) 0f else 0.14f), 1f, Paint.Cap.BUTT)
            if (abs(x - nowX) > k.dp(16f)) k.text(c, (if (tt > 0) "+" else if (tt < 0) "−" else "") + abs(tt) + t.t(S.SECONDS_SHORT), x, area.bottom - k.dp(7f), 10f, pal.text3, Paint.Align.CENTER, Face.MEDIUM)
            tt += tStep
        }

        // signal programme strip
        c.save()
        k.r.set(strip); clip.reset(); clip.addRoundRect(k.r, stripH / 2, stripH / 2, Path.Direction.CW); c.clipPath(clip)
        k.rect(c, strip.left, strip.top, strip.right, strip.bottom, pal.track)
        val phases = fc.phases
        for ((i, p) in phases.withIndex()) {
            val start = if (i == 0) -pastS else (p.startS ?: phases[i - 1].endS ?: continue)
            val end = p.endS ?: if (i == phases.lastIndex) futureS else (phases[i + 1].startS ?: continue)
            if (end <= -pastS || start >= futureS) continue
            k.rect(c, xAt(max(start, -pastS)), strip.top, xAt(min(end, futureS)), strip.bottom, k.alpha(pal.lamp(p.color), 0.95f))
        }
        c.restore()

        // green wedge: speeds that arrive inside the window, drawn from the rider's present position
        c.save()
        clip.reset(); clip.addRect(plot.left, plot.top - k.dp(4f), plot.right + 1f, strip.bottom, Path.Direction.CW); c.clipPath(clip)
        val d0 = ap.distM
        if (adv.hasBand && d0 > 1.0) {
            val tFast = d0 / adv.hiMps; val tSlow = d0 / adv.loMps
            k.path.reset()
            k.path.moveTo(nowX, yAt(d0)); k.path.lineTo(xAt(tFast), yAt(0.0)); k.path.lineTo(xAt(tSlow), yAt(0.0)); k.path.close()
            k.fillPath(c, k.alpha(pal.good, 0.22f))
            k.line(c, nowX, yAt(d0), xAt(tFast), yAt(0.0), k.alpha(pal.good, 0.9f), 1.4f, Paint.Cap.BUTT)
            k.line(c, nowX, yAt(d0), xAt(tSlow), yAt(0.0), k.alpha(pal.good, 0.9f), 1.4f, Paint.Cap.BUTT)
        }
        // windows as thin tick marks on the stop line
        for (w in adv.windows) {
            val a = xAt(max(w.opensS, -pastS)); val b = xAt(min(w.closesS, futureS))
            k.line(c, a, yAt(0.0), b, yAt(0.0), k.alpha(pal.sigGreen, 0.9f), 2.4f, Paint.Cap.BUTT)
        }
        // trajectory so far, coloured by speed
        if (trace.size >= 2) {
            val vTop = max(unit.fromMps(s.config.vMaxMps), unit.fromMps(s.ride.maxMps))
            for (i in 1 until trace.size) {
                val a = trace[i - 1]; val b = trace[i]
                val sa = (a.timeMs - nowMs) / 1000.0; val sb = (b.timeMs - nowMs) / 1000.0
                if (sb < -pastS) continue
                val f = (unit.fromMps(b.speedMps) / vTop).toFloat().coerceIn(0f, 1f)
                val col = if (f < 0.5f) k.mix(pal.info, pal.accent, f * 2) else k.mix(pal.accent, pal.good, (f - 0.5f) * 2)
                k.linePx(c, xAt(sa), yAt(a.distM), xAt(sb), yAt(b.distM), col, k.dp(2.6f))
            }
        }
        // projection at the current speed
        if (eta != null && eta.isFinite() && eta > 0.5) {
            val colEta = pal.lamp(adv.arrivalColor)
            k.line(c, nowX, yAt(d0), xAt(min(eta, futureS)), yAt(if (eta > futureS) d0 - d0 * futureS / eta else 0.0), k.alpha(pal.text, 0.85f), 1.6f, Paint.Cap.BUTT, floatArrayOf(5f, 4f))
            if (eta <= futureS) {
                k.circle(c, xAt(eta), yAt(0.0), k.dp(5.5f), pal.text)
                k.circle(c, xAt(eta), yAt(0.0), k.dp(3.6f), if (adv.arrivalColor == null) pal.sigOff else colEta)
            }
        }
        c.restore()
        // now line and rider
        k.line(c, nowX, plot.top, nowX, strip.bottom, k.alpha(pal.text, 0.6f), 1.2f, Paint.Cap.BUTT)
        k.circle(c, nowX, yAt(d0), k.dp(7f), k.alpha(pal.accent, 0.3f))
        k.circle(c, nowX, yAt(d0), k.dp(4.2f), pal.accent)
        k.text(c, t.t(S.CH_NOW), nowX, area.bottom - k.dp(7f), 10f, pal.text, Paint.Align.CENTER, Face.BOLD)
    }

    // ----------------------------------------------------------------------- ledger

    fun ledger(c: Canvas, area: RectF, s: HudSnapshot) {
        val pal = k.pal
        val t = k.text
        val unit = s.config.unit
        k.panel(c, area, 14f, pal.panel, pal.stroke)
        title(c, area, t.t(S.CH_CROSSINGS), if (s.ride.crossings > 0) "${s.ride.crossings}" else "")
        val rows = s.crossings.asReversed()
        if (rows.isEmpty()) {
            k.textMid(c, t.t(S.CH_NO_CROSSINGS), area.centerX(), area.centerY() + k.dp(8f), 13f, pal.text3, Paint.Align.CENTER)
            return
        }
        val top = area.top + k.dp(28f)
        val rowH = k.dp(30f)
        val n = min(rows.size, max(1, ((area.bottom - top - k.dp(6f)) / rowH).toInt()))
        for (i in 0 until n) {
            val cr = rows[i]
            val cy = top + rowH * i + rowH / 2
            if (i > 0) k.line(c, area.left + k.dp(12f), top + rowH * i, area.right - k.dp(12f), top + rowH * i, k.alpha(pal.stroke, 0.7f), 1f, Paint.Cap.BUTT)
            val col = lampOrOff(cr.color)
            k.textMid(c, "−" + Fmt.clock(max(0.0, (s.nowMs - cr.timeMs) / 1000.0)), area.left + k.dp(12f), cy, 12f, pal.text3, Paint.Align.LEFT, Face.MEDIUM)
            k.circle(c, area.left + k.dp(72f), cy, k.dp(6f), col)
            val rightCol = area.right - k.dp(12f)
            val speedStr = Fmt.speedInt(cr.speedMps, unit) + " " + unit.label
            k.textMid(c, speedStr, rightCol, cy, 12f, pal.text, Paint.Align.RIGHT, Face.BOLD)
            var tail = rightCol - k.measure(speedStr, 12f, Face.BOLD) - k.dp(12f)
            if (cr.waitedS >= 1.0) {
                val w = Fmt.secs(cr.waitedS)
                k.textMid(c, w, tail, cy, 12f, pal.bad, Paint.Align.RIGHT, Face.MEDIUM)
                tail -= k.measure(w, 12f, Face.MEDIUM) + k.dp(10f)
            } else if (cr.remainingS != null) {
                val w = "±" + Fmt.secs(cr.remainingS)
                k.textMid(c, w, tail, cy, 12f, pal.text3, Paint.Align.RIGHT, Face.REGULAR)
                tail -= k.measure(w, 12f, Face.REGULAR) + k.dp(10f)
            }
            val name = cr.intersection?.takeIf { it.isNotBlank() } ?: "—"
            k.textFit(c, name, area.left + k.dp(86f), cy, max(k.dp(40f), tail - (area.left + k.dp(86f))), 13f, pal.text, Paint.Align.LEFT, Face.REGULAR)
        }
    }
}

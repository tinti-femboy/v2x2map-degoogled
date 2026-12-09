package org.opentrafficmap.receiver.hud.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.opentrafficmap.receiver.cits.LaneKind
import org.opentrafficmap.receiver.cits.SignalColor
import org.opentrafficmap.receiver.hud.HudSnapshot
import org.opentrafficmap.receiver.hud.LaneGeo
import org.opentrafficmap.receiver.hud.Maneuver
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Top-down picture of the intersection the rider is approaching: lanes coloured by the state of their
 * signal group, stop lines, zebra crossings, manoeuvre arcs of the lane the rider is on, the rider with
 * a fading trail, other road users heard on CAM and hazards heard on DENM.
 */
class ScenePanel(private val k: Kit) {

    private val clip = Path()
    private var smoothScale = 0f
    private var smoothId = Int.MIN_VALUE

    // view transform: screen = (X0, Y0) + sc * (rotated local - (r0, f0))
    private var x0 = 0f
    private var y0 = 0f
    private var sc = 1f
    private var r0 = 0.0
    private var f0 = 0.0
    private var sinH = 0.0
    private var cosH = 1.0

    private var xs = FloatArray(64)
    private var ys = FloatArray(64)

    private fun rgt(x: Double, y: Double) = x * cosH - y * sinH
    private fun fwd(x: Double, y: Double) = x * sinH + y * cosH
    private fun px(x: Double, y: Double): Float = (x0 + sc * (rgt(x, y) - r0)).toFloat()
    private fun py(x: Double, y: Double): Float = (y0 - sc * (fwd(x, y) - f0)).toFloat()

    private fun laneWidthM(l: LaneGeo): Double = when (l.lane.kind) {
        LaneKind.BIKE -> 1.8
        LaneKind.CROSSWALK -> 3.0
        LaneKind.VEHICLE -> 3.1
        else -> 2.0
    }

    fun draw(c: Canvas, area: RectF, s: HudSnapshot, nowMs: Long) {
        val pal = k.pal
        k.panel(c, area, 16f, pal.panel, pal.stroke)
        val sv = s.scene
        c.save()
        clip.reset()
        clip.addRoundRect(area, k.dp(16f), k.dp(16f), Path.Direction.CW)
        c.clipPath(clip)
        if (sv == null) {
            drawIdle(c, area, s, nowMs)
            c.restore()
            return
        }

        val model = sv.model
        val ap = s.approach
        val headingUp = s.config.sceneHeadingUp && sv.riderHeadingDeg != null
        val hRad = Math.toRadians(if (headingUp) sv.riderHeadingDeg ?: 0.0 else 0.0)
        sinH = sin(hRad); cosH = cos(hRad)

        // ---- fit rider + intersection into the panel
        val pad = k.dp(14f)
        val topPad = k.dp(34f)
        val rad = max(model.radiusM * 0.9, 18.0)
        var minR = Double.MAX_VALUE; var maxR = -Double.MAX_VALUE; var minF = Double.MAX_VALUE; var maxF = -Double.MAX_VALUE
        fun include(x: Double, y: Double) {
            val r = rgt(x, y); val f = fwd(x, y)
            minR = min(minR, r); maxR = max(maxR, r); minF = min(minF, f); maxF = max(maxF, f)
        }
        include(sv.riderX, sv.riderY)
        include(rad, 0.0); include(-rad, 0.0); include(0.0, rad); include(0.0, -rad)
        if (headingUp) {
            // keep the rider on the vertical centre line
            val rr = rgt(sv.riderX, sv.riderY)
            val half = max(abs(minR - rr), abs(maxR - rr))
            minR = rr - half; maxR = rr + half
        }
        val availW = area.width() - 2 * pad
        val bottomPad = k.dp(30f)          // room for the rider puck and the scale bar
        val availH = area.height() - bottomPad - topPad
        val target = min(availW / max(maxR - minR, 10.0), availH / max(maxF - minF, 10.0)).toFloat()
        val maxScale = min(availW, availH) / 36f           // never closer than 36 m across
        val minScale = min(availW, availH) / 300f
        val want = target.coerceIn(minScale, maxScale)
        if (smoothId != model.id || smoothScale <= 0f || abs(want / smoothScale - 1f) > 1.5f) { smoothScale = want; smoothId = model.id }
        else smoothScale += (want - smoothScale) * 0.25f
        sc = smoothScale
        r0 = (minR + maxR) / 2
        f0 = (minF + maxF) / 2
        x0 = area.centerX()
        y0 = area.top + topPad + availH / 2

        // ---- lanes
        val widthPx = { l: LaneGeo -> max((laneWidthM(l) * sc).toFloat(), k.dp(if (l.lane.kind == LaneKind.BIKE) 4f else 6f)) }
        // casing, then fill
        for (pass in 0..1) {
            for (sl in sv.lanes) {
                val l = sl.geo
                if (l.role == LaneGeo.Role.CROSSWALK) continue
                val n = fill(l)
                if (n < 2) continue
                val w = widthPx(l)
                if (pass == 0) k.polyline(c, xs, ys, n, pal.stroke, w + k.dp(2f))
                else {
                    val base = when {
                        l.lane.kind == LaneKind.BIKE -> k.mix(pal.panel2, pal.accent, 0.20f)
                        l.role == LaneGeo.Role.EGRESS -> k.mix(pal.panel2, pal.bg, 0.30f)
                        else -> pal.panel2
                    }
                    k.polyline(c, xs, ys, n, base, w)
                }
            }
        }
        // crosswalks
        for (sl in sv.lanes) {
            val l = sl.geo
            if (l.role != LaneGeo.Role.CROSSWALK) continue
            val n = fill(l)
            if (n < 2) continue
            val col = if (sl.color != null && sl.color != SignalColor.UNKNOWN) k.alpha(pal.lamp(sl.color), 0.85f) else k.alpha(pal.text2, 0.55f)
            k.polyline(c, xs, ys, n, col, widthPx(l), floatArrayOf(4f, 4f))
        }
        // signal colour along the last metres of every ingress lane + stop line
        for (sl in sv.lanes) {
            val l = sl.geo
            if (l.role != LaneGeo.Role.INGRESS) continue
            val col = sl.color
            val lamp = if (col == null || col == SignalColor.UNKNOWN) pal.sigOff else pal.lamp(col)
            val w = widthPx(l)
            val a0 = max(0.0, l.stopS - (if (sl.matched) 60.0 else 28.0))
            val n = fillRange(l, a0, l.stopS)
            if (n >= 2) {
                if (sl.matched) k.polyline(c, xs, ys, n, k.alpha(lamp, 0.20f), w + k.dp(7f))
                k.polyline(c, xs, ys, n, k.alpha(lamp, if (sl.matched) 0.62f else 0.30f), w)
            }
            // stop line
            val p = l.poly.pointAt(l.stopS)
            val q = l.poly.pointAt(l.stopS - 1.0)
            val dx = p[0] - q[0]; val dy = p[1] - q[1]
            val len = hypot(dx, dy)
            if (len > 1e-6) {
                val hw = laneWidthM(l) / 2
                val nx = -dy / len * hw; val ny = dx / len * hw
                k.linePx(c, px(p[0] + nx, p[1] + ny), py(p[0] + nx, p[1] + ny), px(p[0] - nx, p[1] - ny), py(p[0] - nx, p[1] - ny),
                    if (sl.matched) lamp else k.alpha(lamp, 0.9f), if (sl.matched) k.dp(3.2f) else k.dp(2.2f), Paint.Cap.BUTT)
            }
            // painted manoeuvre arrow a few metres before the line
            if (w > k.dp(11f) && l.links.isNotEmpty()) {
                val sA = max(0.0, l.stopS - 9.0)
                val pa = l.poly.pointAt(sA)
                val pb = l.poly.pointAt(sA + 1.5)
                val head = Math.toDegrees(atan2((px(pb[0], pb[1]) - px(pa[0], pa[1])).toDouble(), -(py(pb[0], pb[1]) - py(pa[0], pa[1])).toDouble())).toFloat()
                val m = l.links.minByOrNull { it.maneuver.rank }?.maneuver ?: Maneuver.UNKNOWN
                Glyphs.maneuver(k, c, m, px(pa[0], pa[1]), py(pa[0], pa[1]), min(w * 0.42f, k.dp(9f)), head, k.alpha(pal.text2, 0.55f))
            }
        }

        // ---- manoeuvre arcs of the matched lane
        val matched = sv.lanes.firstOrNull { it.matched }?.geo
        if (matched != null && matched.links.isNotEmpty()) {
            val stop = matched.poly.pointAt(matched.stopS)
            val before = matched.poly.pointAt(matched.stopS - 3.0)
            for (lk in matched.links) {
                val to = model.lane(lk.toLaneId)?.poly ?: continue
                if (to.size < 1) continue
                val end = doubleArrayOf(to.xs[0], to.ys[0])
                val toHead = if (to.size > 1) doubleArrayOf(to.xs[1] - to.xs[0], to.ys[1] - to.ys[0]) else doubleArrayOf(end[0] - stop[0], end[1] - stop[1])
                val d = hypot(end[0] - stop[0], end[1] - stop[1])
                val dirx = stop[0] - before[0]; val diry = stop[1] - before[1]
                val dl = hypot(dirx, diry).coerceAtLeast(1e-6)
                val tl = hypot(toHead[0], toHead[1]).coerceAtLeast(1e-6)
                // control point: where the entry direction meets the exit direction (clamped), so the arc bends like the real turn
                val cx = stop[0] + dirx / dl * d * 0.55 - toHead[0] / tl * d * 0.0
                val cy = stop[1] + diry / dl * d * 0.55 - toHead[1] / tl * d * 0.0
                val fc = ap?.links?.firstOrNull { it.signalGroup == lk.signalGroup }?.forecast?.color
                val col = if (fc == null || fc == SignalColor.UNKNOWN) k.alpha(pal.text2, 0.7f) else pal.lamp(fc)
                k.path.reset()
                k.path.moveTo(px(stop[0], stop[1]), py(stop[0], stop[1]))
                k.path.quadTo(px(cx, cy), py(cx, cy), px(end[0], end[1]), py(end[0], end[1]))
                k.strokePath(c, k.alpha(pal.bg, 0.8f), k.dp(5.5f))
                k.strokePath(c, col, k.dp(3f))
                val ex = px(end[0], end[1]); val ey = py(end[0], end[1])
                val hx = ex - px(cx, cy); val hy = ey - py(cx, cy)
                val ang = Math.toDegrees(atan2(hx.toDouble(), -hy.toDouble())).toFloat()
                k.arrow(c, ex, ey, k.dp(6.5f), ang, col)
            }
        }

        // ---- hazards, vehicles
        for (h in sv.hazards) drawHazard(c, px(h.x, h.y), py(h.x, h.y))
        for (v in sv.vehicles) drawVehicle(c, px(v.x, v.y), py(v.x, v.y), v.headingDeg?.let { (it - (if (headingUp) sv.riderHeadingDeg ?: 0.0 else 0.0)).toFloat() }, v.stationType)

        // ---- trail
        val tr = sv.trail
        if (tr.size > 1) {
            val n = tr.size
            for (i in 1 until n) {
                // a GPS glitch or a restart leaves a long straight jump; do not draw it
                if (hypot(tr[i][0] - tr[i - 1][0], tr[i][1] - tr[i - 1][1]) > 40.0) continue
                val f = i / (n - 1f)
                k.linePx(c, px(tr[i - 1][0], tr[i - 1][1]), py(tr[i - 1][0], tr[i - 1][1]), px(tr[i][0], tr[i][1]), py(tr[i][0], tr[i][1]),
                    k.alpha(pal.accent, 0.08f + 0.6f * f), k.dp(1.5f + 2f * f))
            }
        }

        // ---- distance dimension from rider to stop line along the matched lane
        if (matched != null && ap != null) {
            val sRider = matched.stopS - ap.distM
            val a = matched.poly.pointAt(max(0.0, sRider))
            val b = matched.poly.pointAt(matched.stopS)
            if (ap.distM > 6.0) {
                k.line(c, px(a[0], a[1]), py(a[0], a[1]), px(b[0], b[1]), py(b[0], b[1]), k.alpha(pal.accent, 0.8f), 1.6f, Paint.Cap.ROUND, floatArrayOf(3f, 4f))
            }
        }

        // ---- rider
        val rx = px(sv.riderX, sv.riderY); val ry = py(sv.riderX, sv.riderY)
        val accPx = (s.accuracyM * sc).toFloat()
        if (s.hasFix && accPx > k.dp(8f) && accPx < k.dp(70f)) {
            k.circle(c, rx, ry, accPx, k.alpha(pal.accent, 0.10f))
            k.ring(c, rx, ry, accPx, k.alpha(pal.accent, 0.35f), 1f)
        }
        val head = if (headingUp) 0f else (sv.riderHeadingDeg ?: 0.0).toFloat()
        k.circle(c, rx, ry, k.dp(15f), k.alpha(pal.accent, 0.22f))
        k.arrow(c, rx, ry, k.dp(11.5f), head, pal.text)
        k.arrow(c, rx, ry, k.dp(8.5f), head, pal.accent)

        c.restore()

        // ---- overlays that stay inside the card
        val nameStr = model.name?.takeIf { it.isNotBlank() } ?: ("#" + model.id)
        k.chip(c, nameStr, area.left + k.dp(10f), area.top + k.dp(18f), 11f, pal.text2, k.alpha(pal.bg, 0.72f), Paint.Align.LEFT, Face.MEDIUM)
        drawCompass(c, area.right - k.dp(24f), area.top + k.dp(24f), if (headingUp) -(sv.riderHeadingDeg ?: 0.0).toFloat() else 0f)
        drawScaleBar(c, area)
        if (ap != null && ap.distM > 6.0 && matched != null) {
            val mid = matched.poly.pointAt(matched.stopS - ap.distM / 2)
            val lx = px(mid[0], mid[1]); val ly = py(mid[0], mid[1])
            if (lx > area.left + k.dp(30f) && lx < area.right - k.dp(30f) && ly > area.top + k.dp(36f) && ly < area.bottom - k.dp(12f))
                k.chip(c, Fmt.dist(ap.distM, s.config.unit), lx + k.dp(10f), ly, 11f, pal.accent, k.alpha(pal.bg, 0.8f), Paint.Align.LEFT, Face.BOLD)
        }
    }

    private fun fill(l: LaneGeo): Int = fillRange(l, 0.0, l.poly.length)

    /** Fills [xs]/[ys] with the screen positions of lane [l] between arclengths [from] and [to]. */
    private fun fillRange(l: LaneGeo, from: Double, to: Double): Int {
        val p = l.poly
        if (p.size < 2 || to - from < 0.05) return 0
        if (xs.size < p.size + 2) { xs = FloatArray(p.size + 8); ys = FloatArray(p.size + 8) }
        var n = 0
        val a = p.pointAt(from)
        xs[n] = px(a[0], a[1]); ys[n] = py(a[0], a[1]); n++
        for (i in 0 until p.size) {
            val s = p.arcAt(i)
            if (s > from + 1e-6 && s < to - 1e-6) { xs[n] = px(p.xs[i], p.ys[i]); ys[n] = py(p.xs[i], p.ys[i]); n++ }
        }
        val b = p.pointAt(to)
        xs[n] = px(b[0], b[1]); ys[n] = py(b[0], b[1]); n++
        return n
    }

    private fun drawVehicle(c: Canvas, x: Float, y: Float, headingDeg: Float?, type: Int?) {
        val pal = k.pal
        val col = when (type) {
            1 -> pal.text
            2 -> pal.good
            3, 4 -> pal.warn
            5, 7 -> pal.info
            6, 11 -> pal.accent
            8, 9 -> pal.bad
            15 -> pal.accent
            else -> pal.text2
        }
        val r = k.dp(if (type == 1 || type == 2) 4f else 5.5f)
        if (headingDeg != null) {
            val a = Math.toRadians(headingDeg.toDouble())
            k.linePx(c, x, y, x + (sin(a) * r * 2.4).toFloat(), y - (cos(a) * r * 2.4).toFloat(), k.alpha(col, 0.8f), k.dp(2f))
        }
        k.circle(c, x, y, r + k.dp(1.5f), k.alpha(k.pal.bg, 0.8f))
        k.circle(c, x, y, r, col)
    }

    private fun drawHazard(c: Canvas, x: Float, y: Float) {
        val pal = k.pal
        val r = k.dp(11f)
        k.polygon(c, k.alpha(pal.bg, 0.9f), x, y - r * 1.25f, x + r * 1.2f, y + r * 0.8f, x - r * 1.2f, y + r * 0.8f)
        k.polygon(c, pal.warn, x, y - r, x + r * 0.95f, y + r * 0.62f, x - r * 0.95f, y + r * 0.62f)
        k.text(c, "!", x, y + r * 0.42f, 12f, pal.bg, Paint.Align.CENTER, Face.BOLD)
    }

    private fun drawCompass(c: Canvas, cx: Float, cy: Float, rotDeg: Float) {
        val pal = k.pal
        k.circle(c, cx, cy, k.dp(15f), k.alpha(pal.bg, 0.72f))
        val a = Math.toRadians(rotDeg.toDouble())
        val tx = cx + (sin(a) * k.dp(9f)).toFloat(); val ty = cy - (cos(a) * k.dp(9f)).toFloat()
        k.arrow(c, tx, ty, k.dp(4.5f), rotDeg, pal.bad)
        k.text(c, "N", cx + (sin(a + Math.PI) * k.dp(7f)).toFloat(), cy - (cos(a + Math.PI) * k.dp(7f)).toFloat() + k.dp(3f), 8f, pal.text3, Paint.Align.CENTER, Face.BOLD)
    }

    private fun drawScaleBar(c: Canvas, area: RectF) {
        val pal = k.pal
        val steps = doubleArrayOf(5.0, 10.0, 20.0, 25.0, 50.0, 100.0, 200.0)
        var len = steps[0]
        for (st in steps) { if (st * sc <= k.dp(110f)) len = st }
        val w = (len * sc).toFloat()
        val x = area.left + k.dp(12f)
        val y = area.bottom - k.dp(12f)
        k.line(c, x, y, x + w, y, pal.text2, 1.6f, Paint.Cap.BUTT)
        k.line(c, x, y - k.dp(3f), x, y + k.dp(3f), pal.text2, 1.6f, Paint.Cap.BUTT)
        k.line(c, x + w, y - k.dp(3f), x + w, y + k.dp(3f), pal.text2, 1.6f, Paint.Cap.BUTT)
        k.text(c, "${len.toInt()} m", x + w + k.dp(6f), y + k.dp(4f), 10f, pal.text2, Paint.Align.LEFT, Face.MEDIUM)
    }

    // --------------------------------------------------------------- idle

    private fun drawIdle(c: Canvas, area: RectF, s: HudSnapshot, nowMs: Long) {
        val pal = k.pal
        val cx = area.centerX(); val cy = area.centerY() - area.height() * 0.08f
        val maxR = min(area.width(), area.height()) * 0.36f
        // slow radar pulses
        k.animating = true
        val phase = ((nowMs % 3000L) / 3000f)
        for (i in 0 until 3) {
            val f = (phase + i / 3f) % 1f
            k.ring(c, cx, cy, maxR * (0.25f + 0.75f * f), k.alpha(pal.accent, 0.35f * (1f - f)), 1.4f)
        }
        k.circle(c, cx, cy, k.dp(6f), pal.accent)
        k.ring(c, cx, cy, k.dp(11f), k.alpha(pal.accent, 0.5f), 1.2f)

        val y0 = cy + maxR + k.dp(26f)
        val title = if (!s.hasFix) k.text.t(S.IDLE_NO_GPS) else k.text.t(S.IDLE_TITLE)
        k.text(c, title, cx, y0, 17f, pal.text, Paint.Align.CENTER, Face.MEDIUM)
        val near = s.nearest
        val sub = when {
            near != null -> k.text.t(S.IDLE_NEAREST) + " " + Fmt.dist(near.distM, s.config.unit) +
                (near.relBearingDeg?.let { " · " + bearingWord(it) } ?: "")
            s.modelCount == 0 && s.hub.total == 0L -> k.text.t(S.IDLE_NO_MAP)
            else -> ""
        }
        if (sub.isNotEmpty()) k.text(c, sub, cx, y0 + k.dp(22f), 13f, pal.text2, Paint.Align.CENTER, Face.REGULAR)
        if (near != null) {
            val label = k.text.t(if (near.hasSpat) S.IDLE_SPAT_LIVE else S.IDLE_MAP_ONLY)
            val col = if (near.hasSpat) pal.good else pal.warn
            val w = k.measure(label, 11f, Face.MEDIUM) + k.dp(14f)
            k.chip(c, label, cx - w / 2, y0 + k.dp(48f), 11f, col, k.alpha(col, 0.16f))
        }
    }

    private fun bearingWord(rel: Double): String {
        val a = abs(rel)
        return when {
            a < 25 -> k.text.t(S.AHEAD)
            a > 155 -> k.text.t(S.BEHIND)
            rel > 0 -> k.text.t(S.RIGHT)
            else -> k.text.t(S.LEFT)
        }
    }
}

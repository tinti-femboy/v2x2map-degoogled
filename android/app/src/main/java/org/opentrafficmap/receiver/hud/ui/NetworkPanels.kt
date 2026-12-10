package org.opentrafficmap.receiver.hud.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.opentrafficmap.receiver.hud.AlertKind
import org.opentrafficmap.receiver.hud.Family
import org.opentrafficmap.receiver.hud.HudSnapshot
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Panels of the V2X page: what is on the air, who is around, what needs attention. */
class NetworkPanels(private val k: Kit) {

    private val clip = Path()
    private val tile = RectF()

    private fun title(c: Canvas, area: RectF, label: String, right: String = "") {
        val pal = k.pal
        k.text(c, label, area.left + k.dp(12f), area.top + k.dp(19f), 11f, pal.text2, Paint.Align.LEFT, Face.BOLD, 0.08f)
        if (right.isNotEmpty()) k.text(c, right, area.right - k.dp(12f), area.top + k.dp(19f), 11f, pal.text3, Paint.Align.RIGHT, Face.MEDIUM)
    }

    private fun familyColor(f: Family): Int = when (f) {
        Family.CAM -> k.pal.accent
        Family.DENM -> k.pal.warn
        Family.SPAT -> k.pal.good
        Family.MAP -> k.pal.info
        Family.OTHER -> k.pal.text3
    }

    // --------------------------------------------------------------- message rate

    /** Stacked bars: messages heard in each of the last 60 seconds, split by message family. */
    fun rateChart(c: Canvas, area: RectF, s: HudSnapshot) {
        val pal = k.pal
        val t = k.text
        k.panel(c, area, 14f, pal.panel, pal.stroke)
        title(c, area, t.t(S.CH_MSGS))
        val hub = s.hub
        val order = listOf(Family.MAP, Family.SPAT, Family.CAM, Family.DENM, Family.OTHER)

        // legend, right-aligned beside the big number: with totals if they fit, else just the names
        val ly = area.top + k.dp(42f)
        val minLeft = area.left + k.dp(112f)
        val shown = order.filter { (hub.totalByFamily[it] ?: 0L) > 0L || it != Family.OTHER }
        fun labelOf(f: Family, counts: Boolean) = if (counts) f.label + " " + compact(hub.totalByFamily[f] ?: 0L) else f.label
        fun widthOf(counts: Boolean) = shown.sumOf { (k.measure(labelOf(it, counts), 10f, Face.MEDIUM) + k.dp(20f)).toDouble() }.toFloat()
        val counts = area.right - k.dp(12f) - widthOf(true) >= minLeft
        var lx = area.right - k.dp(12f)
        for (f in shown.asReversed()) {
            val label = labelOf(f, counts)
            val w = k.measure(label, 10f, Face.MEDIUM)
            if (lx - w - k.dp(14f) < minLeft) break
            k.text(c, label, lx, ly, 10f, pal.text2, Paint.Align.RIGHT, Face.MEDIUM)
            k.circle(c, lx - w - k.dp(7f), ly - k.dp(3.5f), k.dp(3.2f), familyColor(f))
            lx -= w + k.dp(20f)
        }

        val plot = RectF(area.left + k.dp(30f), area.top + k.dp(52f), area.right - k.dp(12f), area.bottom - k.dp(22f))
        val n = hub.seconds
        if (n <= 0 || plot.width() < 10f) return
        var peak = 1
        for (i in 0 until n) {
            var sum = 0
            for (f in order) sum += hub.perSecond[f]?.getOrNull(i) ?: 0
            peak = max(peak, sum)
        }
        val yMax = niceMax(peak)
        // grid
        for (g in 0..2) {
            val v = yMax * g / 2.0
            val y = plot.bottom - (plot.height() * g / 2f)
            k.line(c, plot.left, y, plot.right, y, k.alpha(pal.text3, if (g == 0) 0.7f else 0.2f), 1f, Paint.Cap.BUTT)
            k.text(c, String.format(java.util.Locale.ROOT, "%.0f", v), plot.left - k.dp(6f), y + k.dp(4f), 10f, pal.text3, Paint.Align.RIGHT, Face.MEDIUM)
        }
        val bw = plot.width() / n
        val gapPx = max(0.6f, bw * 0.16f)
        for (i in 0 until n) {
            var y = plot.bottom
            val x0 = plot.left + bw * i + gapPx / 2
            val x1 = plot.left + bw * (i + 1) - gapPx / 2
            for (f in order) {
                val v = hub.perSecond[f]?.getOrNull(i) ?: 0
                if (v <= 0) continue
                val h = plot.height() * (v / yMax.toFloat())
                k.rect(c, x0, y - h, x1, y, familyColor(f))
                y -= h
            }
        }
        k.text(c, "−60" + t.t(S.SECONDS_SHORT), plot.left, area.bottom - k.dp(7f), 10f, pal.text3, Paint.Align.LEFT, Face.MEDIUM)
        k.text(c, "−30", plot.centerX(), area.bottom - k.dp(7f), 10f, pal.text3, Paint.Align.CENTER, Face.MEDIUM)
        k.text(c, t.t(S.CH_NOW), plot.right, area.bottom - k.dp(7f), 10f, pal.text3, Paint.Align.RIGHT, Face.MEDIUM)
        // current rate big, top-left under the title
        k.text(c, String.format(java.util.Locale.ROOT, "%.1f", hub.ratePerSec), area.left + k.dp(12f), area.top + k.dp(44f), 22f, pal.text, Paint.Align.LEFT, Face.BOLD)
        k.text(c, t.t(S.NET_RATE), area.left + k.dp(12f) + k.measure(String.format(java.util.Locale.ROOT, "%.1f", hub.ratePerSec), 22f, Face.BOLD) + k.dp(6f),
            area.top + k.dp(44f), 11f, pal.text2, Paint.Align.LEFT, Face.MEDIUM)
    }

    private fun compact(n: Long): String = if (n < 10_000) "$n" else if (n < 1_000_000) String.format(java.util.Locale.ROOT, "%.1fk", n / 1000.0) else String.format(java.util.Locale.ROOT, "%.1fM", n / 1e6)

    private fun niceMax(v: Int): Double {
        val steps = doubleArrayOf(2.0, 4.0, 5.0, 10.0, 20.0, 40.0, 50.0, 100.0, 200.0, 500.0, 1000.0)
        for (st in steps) if (v <= st) return st
        return (Math.ceil(v / 500.0) * 500.0)
    }

    // ----------------------------------------------------------------- network tiles

    fun netStats(c: Canvas, area: RectF, s: HudSnapshot, columns: Int) {
        val pal = k.pal
        val t = k.text
        val hub = s.hub
        data class T(val label: String, val value: String, val sub: String, val color: Int)
        val signed = if (hub.total > 0) "${(hub.securedShare * 100).toInt()}%" else "—"
        val tiles = listOf(
            T(t.t(S.NET_STATIONS), "${hub.stationsSeen}", "", pal.accent),
            T(t.t(S.NET_RSUS), "${hub.rsusSeen}", s.nearestRsuM?.let { Fmt.dist(it, s.config.unit) } ?: "", pal.good),
            T(t.t(S.NET_SIGNED), signed, "", if (hub.total == 0L) pal.text3 else if (hub.securedShare > 0.8) pal.good else pal.warn),
            T(t.t(S.NET_MODELS), "${s.modelCount}", "", pal.info),
            T("SPAT", compact(hub.totalByFamily[Family.SPAT] ?: 0L), "", pal.good),
            T("MAP", compact(hub.totalByFamily[Family.MAP] ?: 0L), "", pal.info),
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
            k.text(c, tl.label.uppercase(), l + k.dp(10f), tp + k.dp(16f), k.fit(tl.label.uppercase(), cw - k.dp(18f), 10f, Face.BOLD, 6.5f, 0.08f), pal.text3, Paint.Align.LEFT, Face.BOLD, 0.08f)
            val size = k.fit(tl.value, cw - k.dp(20f), min(24f, ch / k.density * 0.42f), Face.BOLD, 12f)
            k.text(c, tl.value, l + k.dp(10f), tp + ch * 0.68f, size, tl.color, Paint.Align.LEFT, Face.BOLD)
            if (tl.sub.isNotEmpty()) k.text(c, tl.sub, l + cw - k.dp(10f), tp + ch - k.dp(8f), k.fit(tl.sub, cw - k.dp(18f), 10f, Face.MEDIUM, 7f), pal.text2, Paint.Align.RIGHT, Face.MEDIUM)
        }
    }

    // ------------------------------------------------------------------------ radar

    /** Where the radar disc sits inside its panel, and how many metres its rim stands for. */
    class RadarDisc(val cx: Float, val cy: Float, val radius: Float, val rangeM: Double, val headingDeg: Double?)

    /** Geometry of the disc in [area] (range not known yet: 0), or null when the panel is too small for one. */
    fun radarGeometry(area: RectF): RadarDisc? {
        val availTop = area.top + k.dp(28f)
        val availH = area.bottom - k.dp(24f) - availTop
        val radius = min(area.width() / 2 - k.dp(14f), availH / 2)
        if (radius < k.dp(20f)) return null
        return RadarDisc(area.centerX(), availTop + availH / 2, radius, 0.0, null)
    }

    /**
     * Panel, title with the heading the app believes, and legend of the heading-up radar. With a map behind the
     * disc this is drawn with the disc cut out of the clip, so the map shows through.
     */
    fun radarFrame(c: Canvas, area: RectF, s: HudSnapshot, mapBehind: Boolean) {
        val pal = k.pal
        val t = k.text
        k.panel(c, area, 14f, pal.panel, pal.stroke)
        val hdg = s.courseDeg
        title(c, area, t.t(S.CH_RADAR), if (hdg == null) t.t(S.HEADING_UNKNOWN) else t.t(S.HEADING) + " " + Fmt.compass(hdg, t.german) + (if (s.fused) " · IMU" else ""))
        // legend
        val ly = area.bottom - k.dp(9f)
        var x = area.left + k.dp(12f)
        fun legend(label: String, col: Int, kind: Int) {
            when (kind) { 0 -> k.ring(c, x + k.dp(3f), ly - k.dp(3.5f), k.dp(3.4f), col, 1.5f); 2 -> k.polygon(c, col, x + k.dp(3f), ly - k.dp(7f), x + k.dp(6.5f), ly, x - k.dp(0.5f), ly); else -> k.circle(c, x + k.dp(3f), ly - k.dp(3.5f), k.dp(3f), col) }
            k.text(c, label, x + k.dp(10f), ly, 9f, pal.text2, Paint.Align.LEFT, Face.MEDIUM)
            x += k.measure(label, 9f, Face.MEDIUM) + k.dp(24f)
        }
        legend("MAP", pal.good, 0); legend("CAM", pal.accent, 1); legend("DENM", pal.warn, 2)
        if (mapBehind) k.text(c, t.t(S.MAP_CREDIT), area.right - k.dp(12f), ly, 9f, pal.text3, Paint.Align.RIGHT, Face.MEDIUM)
    }

    /**
     * Heading-up radar: the rider in the middle, everything the receiver knows about around them. With
     * [mapBehind] the disc is only veiled (the map is visible through it with [mapAlpha]) instead of filled.
     * Returns the geometry and the range the rim stands for, for the host to align the map with.
     */
    fun radarDisc(c: Canvas, area: RectF, s: HudSnapshot, nowMs: Long, mapBehind: Boolean, mapAlpha: Float): RadarDisc? {
        val pal = k.pal
        val g = radarGeometry(area) ?: return null
        val cx = g.cx; val cy = g.cy; val radius = g.radius

        // gather objects as (distance m, bearing relative to heading, kind, colour)
        class Obj(val dist: Double, val rel: Double, val kind: Int, val color: Int)
        val objs = ArrayList<Obj>()
        val sv = s.scene
        val heading = s.courseDeg ?: 0.0
        s.nearest?.let { n -> n.relBearingDeg?.let { objs += Obj(n.distM, it, 0, if (n.hasSpat) pal.good else pal.warn) } }
        if (sv != null) {
            for (v in sv.vehicles) {
                val dx = v.x - sv.riderX; val dy = v.y - sv.riderY
                val bearing = Math.toDegrees(Math.atan2(dx, dy))
                objs += Obj(hypot(dx, dy), norm(bearing - (sv.riderHeadingDeg ?: heading)), 1, pal.accent)
            }
            for (h in sv.hazards) {
                val dx = h.x - sv.riderX; val dy = h.y - sv.riderY
                val bearing = Math.toDegrees(Math.atan2(dx, dy))
                objs += Obj(hypot(dx, dy), norm(bearing - (sv.riderHeadingDeg ?: heading)), 2, pal.warn)
            }
        } else {
            for (a in s.alerts) if (a.kind == AlertKind.HAZARD && a.distM != null && a.relBearingDeg != null) objs += Obj(a.distM, a.relBearingDeg, 2, pal.warn)
        }
        var far = 0.0
        for (o in objs) far = max(far, o.dist)
        val ranges = doubleArrayOf(50.0, 100.0, 200.0, 400.0, 600.0, 1000.0)
        var range = ranges.last()
        for (r in ranges) if (far * 1.08 <= r) { range = r; break }

        c.save()
        clip.reset(); clip.addCircle(cx, cy, radius + k.dp(2f), Path.Direction.CW); c.clipPath(clip)
        // filled disc, or a veil that lets the map behind it show through
        k.circle(c, cx, cy, radius, if (mapBehind) k.alpha(pal.bg, 1f - mapAlpha) else pal.bg)
        // rings + cross hairs
        for (i in 1..2) k.ring(c, cx, cy, radius * i / 2f, k.alpha(pal.text3, if (mapBehind) 0.5f else 0.35f), 1f)
        k.line(c, cx - radius, cy, cx + radius, cy, k.alpha(pal.text3, 0.25f), 1f, Paint.Cap.BUTT)
        k.line(c, cx, cy - radius, cx, cy + radius, k.alpha(pal.text3, 0.25f), 1f, Paint.Cap.BUTT)
        // sweep
        k.animating = true
        val sweep = ((nowMs % 4000L) / 4000f) * 360f
        for (i in 0 until 10) {
            k.arc(c, cx, cy, radius / 2f, sweep - 90f - i * 4f, 4.5f, k.alpha(pal.accent, 0.18f * (1f - i / 10f)), radius, Paint.Cap.BUTT)
        }
        // objects
        for (o in objs) {
            val rr = (min(o.dist, range) / range * radius).toFloat()
            val a = Math.toRadians(o.rel)
            val x = cx + (sin(a) * rr).toFloat(); val y = cy - (cos(a) * rr).toFloat()
            when (o.kind) {
                0 -> { k.ring(c, x, y, k.dp(7f), o.color, 2f); k.circle(c, x, y, k.dp(3f), o.color) }
                2 -> k.polygon(c, o.color, x, y - k.dp(7f), x + k.dp(6.5f), y + k.dp(5f), x - k.dp(6.5f), y + k.dp(5f))
                else -> k.circle(c, x, y, k.dp(3.6f), o.color)
            }
        }
        // where north is, on the rim: the radar turns with the heading the app believes
        run {
            val a = Math.toRadians(-heading)
            val nx = cx + (sin(a) * (radius - k.dp(9f))).toFloat(); val ny = cy - (cos(a) * (radius - k.dp(9f))).toFloat()
            k.circle(c, nx, ny, k.dp(8f), k.alpha(pal.bg, 0.8f))
            k.textMid(c, "N", nx, ny, 10f, pal.bad, Paint.Align.CENTER, Face.BOLD)
        }
        c.restore()
        // outline: hides the ragged edge of the cut-out the map shows through
        k.ring(c, cx, cy, radius, pal.stroke, 1.5f)
        // rider
        k.arrow(c, cx, cy, k.dp(7f), 0f, pal.text)
        k.arrow(c, cx, cy, k.dp(5f), 0f, pal.accent)
        // range labels
        k.text(c, Fmt.dist(range, s.config.unit), cx + radius - k.dp(3f), cy - k.dp(4f), 9f, pal.text3, Paint.Align.RIGHT, Face.MEDIUM)
        k.text(c, Fmt.dist(range / 2, s.config.unit), cx + radius / 2f - k.dp(3f), cy - k.dp(4f), 9f, pal.text3, Paint.Align.RIGHT, Face.MEDIUM)
        return RadarDisc(cx, cy, radius, range, s.courseDeg)
    }

    private fun norm(deg: Double): Double { var d = deg % 360.0; if (d > 180) d -= 360.0; if (d < -180) d += 360.0; return d }

    // ---------------------------------------------------------------------- alerts

    fun alerts(c: Canvas, area: RectF, s: HudSnapshot) {
        val pal = k.pal
        val t = k.text
        k.panel(c, area, 14f, pal.panel, pal.stroke)
        val list = s.alerts.sortedByDescending { it.severity }
        title(c, area, t.t(S.CH_ALERTS), if (list.isNotEmpty()) "${list.size}" else "")
        if (list.isEmpty()) {
            k.circle(c, area.centerX(), area.centerY() - k.dp(4f), k.dp(14f), k.alpha(pal.good, 0.18f))
            k.glyph(c, "go", area.centerX(), area.centerY() - k.dp(4f), k.dp(16f), pal.good)
            k.textMid(c, t.t(S.CH_NO_ALERTS), area.centerX(), area.centerY() + k.dp(24f), 13f, pal.text2, Paint.Align.CENTER)
            return
        }
        val top = area.top + k.dp(28f)
        val rowH = k.dp(40f)
        val n = min(list.size, max(1, ((area.bottom - top - k.dp(4f)) / rowH).toInt()))
        for (i in 0 until n) {
            val a = list[i]
            val cy = top + rowH * i + rowH / 2
            val col = when (a.severity) { 2 -> pal.bad; 1 -> pal.warn; else -> pal.accent }
            k.r2.set(area.left + k.dp(10f), cy - rowH / 2 + k.dp(3f), area.right - k.dp(10f), cy + rowH / 2 - k.dp(3f))
            k.fill(c, k.r2, 10f, k.alpha(col, 0.13f))
            k.rect(c, area.left + k.dp(10f), cy - rowH / 2 + k.dp(9f), area.left + k.dp(13f), cy + rowH / 2 - k.dp(9f), col)
            val label = when (a.kind) {
                AlertKind.HAZARD -> a.cause?.let { t.cause(it) } ?: t.t(S.AL_HAZARD)
                AlertKind.SIGNAL_FLASH -> t.t(S.AL_SIGNAL_FLASH)
                AlertKind.SIGNAL_FAILURE -> t.t(S.AL_SIGNAL_FAILURE)
                AlertKind.SIGNAL_OFF -> t.t(S.AL_SIGNAL_OFF)
                AlertKind.SIGNAL_NO_SPAT -> t.t(S.AL_NO_SPAT)
                AlertKind.GPS_POOR -> t.t(S.AL_GPS_POOR)
                AlertKind.GPS_LOST -> t.t(S.AL_GPS_LOST)
                AlertKind.DATA_STALE -> t.t(S.AL_DATA_STALE)
            }
            val detail = if (a.distM != null) Fmt.dist(a.distM, s.config.unit) + (a.relBearingDeg?.let { " " + bearingWord(it) } ?: "") else ""
            val textRight = if (detail.isNotEmpty()) area.right - k.dp(20f) - k.measure(detail, 12f, Face.BOLD) - k.dp(8f) else area.right - k.dp(18f)
            k.textFit(c, label, area.left + k.dp(22f), cy, textRight - (area.left + k.dp(22f)), 13f, pal.text, Paint.Align.LEFT, Face.MEDIUM)
            if (detail.isNotEmpty()) k.textMid(c, detail, area.right - k.dp(18f), cy, 12f, col, Paint.Align.RIGHT, Face.BOLD)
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

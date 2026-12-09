package org.opentrafficmap.receiver.hud.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import org.opentrafficmap.receiver.hud.HudSnapshot
import kotlin.math.max
import kotlin.math.min

/** What the host tells the renderer besides the snapshot. */
class UiState(
    val page: Int,
    val demo: Boolean,
    val palette: HudPalette,
    /** Clock for pulses and sweeps, in ms; the host passes the display's frame time. -1 = use the snapshot's clock. */
    val animMs: Long = -1L,
)

/**
 * Lays out the three HUD pages and draws them. Pure drawing on [Canvas]: no Views, no resources, so the same
 * code renders on the phone and, through a small android.graphics stand-in, to PNG on a JVM (tools/hud-preview).
 */
class HudRenderer(density: Float, text: HudText) {

    companion object { const val PAGES = 3 }

    private val kit = Kit(density, HudPalette.DARK, text)
    private val gauge = GaugePanel(kit)
    private val card = CardPanel(kit)
    private val ribbon = RibbonPanel(kit)
    private val scene = ScenePanel(kit)
    private val analysis = AnalysisPanels(kit)
    private val network = NetworkPanels(kit)

    private val area = RectF()
    private val a = RectF()
    private val b = RectF()
    private val c2 = RectF()
    private val d = RectF()

    /** Rect of the close button, valid after [draw]; the view uses it for hit testing. */
    val closeRect = RectF()

    /** True when the last [draw] showed something that moves: the host should keep redrawing every frame. */
    val animating: Boolean get() = kit.animating

    private var animMs = 0L

    fun draw(c: Canvas, w: Float, h: Float, s: HudSnapshot?, ui: UiState) {
        kit.pal = ui.palette
        kit.animating = false
        animMs = if (ui.animMs >= 0) ui.animMs else s?.nowMs ?: 0L
        val pal = kit.pal
        kit.rect(c, 0f, 0f, w, h, pal.bg)
        if (s == null) return
        val landscape = w > h * 1.15f
        val m = kit.dp(12f)
        val topBar = kit.dp(44f)
        area.set(m, m, w - m, m + topBar)
        drawTopBar(c, area, s, ui)

        val body = RectF(m, m + topBar + kit.dp(8f), w - m, h - m)
        when (ui.page) {
            0 -> drawRide(c, body, s, landscape)
            1 -> drawAnalysis(c, body, s, landscape)
            else -> drawNetwork(c, body, s, landscape)
        }
    }

    // ------------------------------------------------------------------ top bar

    private fun drawTopBar(c: Canvas, r: RectF, s: HudSnapshot, ui: UiState) {
        val pal = kit.pal
        // close button
        closeRect.set(r.left, r.top, r.left + r.height(), r.bottom)
        kit.fill(c, closeRect, 12f, pal.panel)
        val cx = closeRect.centerX(); val cy = closeRect.centerY(); val q = r.height() * 0.17f
        kit.line(c, cx - q, cy - q, cx + q, cy + q, pal.text2, 2.2f)
        kit.line(c, cx - q, cy + q, cx + q, cy - q, pal.text2, 2.2f)

        // right cluster: demo badge + page dots
        val cyc = r.centerY()
        val dotR = kit.dp(4f)
        val gap = kit.dp(14f)
        var rx = r.right
        for (i in 0 until PAGES) {
            val px = rx - gap * (PAGES - i) + gap / 2
            kit.circle(c, px, cyc, if (i == ui.page) dotR * 1.25f else dotR, if (i == ui.page) pal.text else pal.text3)
        }
        rx -= gap * PAGES + kit.dp(6f)
        if (ui.demo) rx -= kit.chip(c, kit.text.t(S.DEMO), rx, cyc, 12f, pal.bg, pal.warn, Paint.Align.RIGHT, Face.BOLD) + kit.dp(6f)
        val limit = rx

        // status chips, in order of importance, as many as fit
        var x = closeRect.right + kit.dp(8f)
        fun put(label: String, fg: Int) {
            val wChip = kit.measure(label, 12f, Face.MEDIUM) + kit.dp(14f)
            if (x + wChip > limit) return
            x += kit.chip(c, label, x, cyc, 12f, fg, kit.alpha(fg, 0.16f)) + kit.dp(6f)
        }
        val unitAcc = if (s.accuracyM.isNaN()) "" else String.format(java.util.Locale.ROOT, "%.0f", s.accuracyM)
        put(if (!s.hasFix) "GPS —" else "GPS" + (if (s.fused) "+IMU" else "") + " ±$unitAcc m", if (!s.hasFix) pal.bad else if (s.accuracyM > 15) pal.warn else pal.good)
        s.approach?.dataAgeS?.let { age ->
            put("SPAT " + String.format(java.util.Locale.ROOT, "%.1f", age) + " s", if (s.approach.fresh) pal.good else pal.warn)
        }
        put("V2X " + String.format(java.util.Locale.ROOT, "%.0f/s", s.hub.ratePerSec), if (s.hub.ratePerSec > 0.2) pal.accent else pal.text3)
    }

    // -------------------------------------------------------------------- pages

    private fun drawRide(c: Canvas, body: RectF, s: HudSnapshot, landscape: Boolean) {
        val gap = kitDp(8f)
        val cfg = s.config
        val links = card.hasLinks(s)
        val linksH = kitDp(34f)
        val ribbonH = kitDp(78f)
        if (!landscape) {
            val cardH = min(max(body.height() * 0.135f, kitDp(92f)), kitDp(120f))
            var y = body.top
            a.set(body.left, y, body.right, y + cardH); card.draw(c, a, s); y += cardH + gap
            if (links) { a.set(body.left, y, body.right, y + linksH); card.drawLinks(c, a, s); y += linksH + gap }
            if (cfg.showTimeline) { a.set(body.left, y, body.right, y + ribbonH); ribbon.draw(c, a, s); y += ribbonH + gap }
            val rest = body.bottom - y
            if (cfg.showScene) {
                val gaugeH = rest * 0.46f
                a.set(body.left, y, body.right, y + gaugeH); gauge.draw(c, a, s); y += gaugeH + gap * 0.5f
                a.set(body.left, y, body.right, body.bottom); scene.draw(c, a, s, animMs)
            } else {
                a.set(body.left, y, body.right, body.bottom); gauge.draw(c, a, s)
            }
        } else {
            val leftW = min(body.height() * 1.0f, body.width() * 0.44f)
            val rightX = body.left + leftW + gap * 1.5f
            // left: gauge + ribbon
            var yl = body.top
            val ribbonLeft = if (cfg.showTimeline) ribbonH else 0f
            a.set(body.left, yl, body.left + leftW, body.bottom - ribbonLeft - (if (cfg.showTimeline) gap else 0f)); gauge.draw(c, a, s)
            if (cfg.showTimeline) { a.set(body.left, body.bottom - ribbonH, body.left + leftW, body.bottom); ribbon.draw(c, a, s) }
            // right: card + links + scene
            var y = body.top
            val cardH = min(max(body.height() * 0.30f, kitDp(88f)), kitDp(112f))
            a.set(rightX, y, body.right, y + cardH); card.draw(c, a, s); y += cardH + gap
            if (links) { a.set(rightX, y, body.right, y + linksH); card.drawLinks(c, a, s); y += linksH + gap }
            if (cfg.showScene) { a.set(rightX, y, body.right, body.bottom); scene.draw(c, a, s, animMs) }
        }
    }

    private fun drawAnalysis(c: Canvas, body: RectF, s: HudSnapshot, landscape: Boolean) {
        val gap = kitDp(8f)
        if (!landscape) {
            val statsH = kitDp(124f)
            var y = body.top
            a.set(body.left, y, body.right, y + statsH); analysis.stats(c, a, s, 4); y += statsH + gap
            val rest = body.bottom - y
            val chartH = rest * 0.33f
            val tsH = rest * 0.31f
            a.set(body.left, y, body.right, y + chartH); analysis.speedChart(c, a, s); y += chartH + gap
            a.set(body.left, y, body.right, y + tsH); analysis.timeSpace(c, a, s); y += tsH + gap
            a.set(body.left, y, body.right, body.bottom); analysis.ledger(c, a, s)
        } else {
            val leftW = (body.width() - gap) * 0.5f
            val statsH = kitDp(112f)
            a.set(body.left, body.top, body.left + leftW, body.top + statsH); analysis.stats(c, a, s, 4)
            a.set(body.left, body.top + statsH + gap, body.left + leftW, body.bottom); analysis.speedChart(c, a, s)
            val x = body.left + leftW + gap
            val tsH = (body.height() - gap) * 0.56f
            a.set(x, body.top, body.right, body.top + tsH); analysis.timeSpace(c, a, s)
            a.set(x, body.top + tsH + gap, body.right, body.bottom); analysis.ledger(c, a, s)
        }
    }

    private fun drawNetwork(c: Canvas, body: RectF, s: HudSnapshot, landscape: Boolean) {
        val gap = kitDp(8f)
        if (!landscape) {
            val statsH = kitDp(112f)
            var y = body.top
            val chartH = kitDp(176f)
            a.set(body.left, y, body.right, y + chartH); network.rateChart(c, a, s); y += chartH + gap
            a.set(body.left, y, body.right, y + statsH); network.netStats(c, a, s, 3); y += statsH + gap
            val rest = body.bottom - y
            val radarH = rest * 0.52f
            a.set(body.left, y, body.right, y + radarH); network.radar(c, a, s, animMs); y += radarH + gap
            a.set(body.left, y, body.right, body.bottom); network.alerts(c, a, s)
        } else {
            val colW = (body.width() - gap * 2) / 3f
            val statsH = kitDp(104f)
            a.set(body.left, body.top, body.left + colW, body.bottom - statsH - gap); network.rateChart(c, a, s)
            a.set(body.left, body.bottom - statsH, body.left + colW, body.bottom); network.netStats(c, a, s, 3)
            a.set(body.left + colW + gap, body.top, body.left + colW * 2 + gap, body.bottom); network.radar(c, a, s, animMs)
            a.set(body.left + (colW + gap) * 2, body.top, body.right, body.bottom); network.alerts(c, a, s)
        }
    }

    private fun kitDp(v: Float) = kit.dp(v)
}

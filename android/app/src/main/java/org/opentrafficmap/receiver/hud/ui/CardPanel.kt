package org.opentrafficmap.receiver.hud.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import org.opentrafficmap.receiver.cits.SignalColor
import org.opentrafficmap.receiver.hud.Advice
import org.opentrafficmap.receiver.hud.AdviceKind
import org.opentrafficmap.receiver.hud.ApproachView
import org.opentrafficmap.receiver.hud.HudSnapshot
import org.opentrafficmap.receiver.hud.Lamp
import org.opentrafficmap.receiver.hud.Maneuver
import org.opentrafficmap.receiver.hud.lampFor
import kotlin.math.min

/**
 * The "next light" card: a lamp with the countdown, the advice in one word, the speed band to ride and a
 * line of facts. Under it a strip with one pill per manoeuvre when the lane serves several signal groups.
 */
class CardPanel(private val k: Kit) {

    private class Content(
        val glyph: String,
        val title: String,
        val titleColor: Int,
        val sub: String,
        val subColor: Int,
        val foot: String,
    )

    fun hasLinks(s: HudSnapshot): Boolean = (s.approach?.links?.count { it.forecast != null } ?: 0) > 1

    fun draw(c: Canvas, area: RectF, s: HudSnapshot) {
        val pal = k.pal
        val ap = s.approach
        val lamp = lampOf(ap)
        val content = content(s, ap, lamp)
        val edge = if (ap == null) pal.stroke else k.alpha(content.titleColor, 0.55f)

        k.fill(c, area, 18f, pal.panel)
        if (ap != null) k.fill(c, area, 18f, k.alpha(content.titleColor, 0.08f))
        k.outline(c, area, 18f, edge, if (ap == null) 1f else 2f)

        val pad = k.dp(12f)
        val d = area.height() - 2 * pad
        val lx = area.left + pad + d / 2
        val ly = area.centerY()
        drawLamp(c, lx, ly, d / 2, lamp)

        val tx = lx + d / 2 + k.dp(16f)
        val right = area.right - pad
        val avail = right - tx
        val h = area.height()

        // title row: glyph + word
        val titleDp = min(30f, h / k.density * 0.30f)
        val glyphSize = k.dp(titleDp) * 0.95f
        val titleY = area.top + h * 0.30f
        k.glyph(c, content.glyph, tx + glyphSize * 0.55f, titleY, glyphSize, content.titleColor)
        val titleX = tx + glyphSize * 1.3f
        val titleSize = k.fit(content.title, right - titleX, titleDp, Face.BOLD, 14f)
        k.textMid(c, content.title, titleX, titleY, titleSize, content.titleColor, Paint.Align.LEFT, Face.BOLD)

        // sub row: target speed / timing
        if (content.sub.isNotEmpty()) {
            val subDp = min(24f, h / k.density * 0.24f)
            k.textFit(c, content.sub, tx, area.top + h * 0.58f, avail, subDp, content.subColor, Paint.Align.LEFT, Face.BOLD)
        }
        // foot row
        if (content.foot.isNotEmpty()) {
            val footDp = min(14f, h / k.density * 0.135f)
            k.textFit(c, content.foot, tx, area.top + h * 0.83f, avail, footDp, pal.text2, Paint.Align.LEFT, Face.REGULAR)
        }
    }

    /** Lamp disc with the seconds to the next change and a ring that empties over 30 s (60 s for red). */
    private fun drawLamp(c: Canvas, cx: Float, cy: Float, radius: Float, lamp: Lamp?) {
        val pal = k.pal
        val color = lamp?.color
        val remaining = lamp?.seconds
        val known = lamp?.known == true
        val tint = if (color == null || color == SignalColor.UNKNOWN) pal.sigOff else pal.lamp(color)
        val ring = k.dp(5f)
        k.circle(c, cx, cy, radius + k.dp(2f), k.alpha(tint, if (color == null) 0f else 0.14f))
        k.ring(c, cx, cy, radius - ring / 2f, pal.track, 5f)
        if (remaining != null && known) {
            val full = if (color?.isRedFamily == true) 60.0 else 30.0
            val frac = (remaining / full).coerceIn(0.02, 1.0).toFloat()
            k.arc(c, cx, cy, radius - ring / 2f, -90f, 360f * frac, tint, ring, Paint.Cap.ROUND)
        }
        val inner = radius - ring * 1.7f
        k.circle(c, cx, cy, inner, k.alpha(tint, if (color == null) 0.25f else 0.95f))
        // soft highlight
        k.circle(c, cx - inner * 0.28f, cy - inner * 0.30f, inner * 0.42f, k.alpha(0xFFFFFFFF.toInt(), if (color == null) 0f else 0.12f))
        val label = when {
            color == null -> "—"
            remaining != null && known -> Fmt.secsNum(remaining)
            else -> "?"
        }
        val dp = inner / k.density * (if (label.length > 2) 0.78f else 1.0f)
        val ink = if (color == null || color == SignalColor.UNKNOWN) pal.text3 else if (pal.dark) pal.bg else k.alpha(0xFF000000.toInt(), 0.85f)
        k.textMid(c, label, cx, cy - inner * 0.05f, dp, ink, Paint.Align.CENTER, Face.BOLD)
        if (color != null && remaining != null && known) k.textMid(c, k.text.t(S.SECONDS_SHORT), cx, cy + inner * 0.55f, inner / k.density * 0.34f, k.alpha(ink, 0.7f), Paint.Align.CENTER, Face.MEDIUM)
    }

    /**
     * The lamp follows the advice (see [lampFor]); without a fresh forecast it is just the live head.
     */
    private fun lampOf(ap: ApproachView?): Lamp? {
        val fc = ap?.primary?.forecast ?: return null
        return if (ap.fresh) lampFor(ap.advice, fc) else Lamp.live(fc)
    }

    private fun content(s: HudSnapshot, ap: ApproachView?, lamp: Lamp?): Content {
        val pal = k.pal
        val t = k.text
        val unit = s.config.unit
        if (ap == null) {
            val near = s.nearest
            val sub = if (near != null) t.t(S.IDLE_NEAREST) + " " + Fmt.dist(near.distM, unit) else ""
            return Content("dot", t.t(S.ADV_NONE), pal.text2, sub, pal.text2, if (!s.hasFix) t.t(S.IDLE_NO_GPS) else "")
        }
        val adv: Advice = ap.advice
        val fc = ap.primary?.forecast
        val dist = Fmt.dist(ap.distM, unit) + " " + t.t(S.TO_STOP_LINE)
        val sig = signalName(fc?.color)
        val lampCol = if (fc == null) pal.text2 else pal.lamp(fc.color)
        val remaining = fc?.remainingS
        if (!ap.fresh && ap.dataAgeS != null)
            return Content("dot", t.t(S.ADV_STALE), pal.warn, "", pal.warn, dist)
        if (fc == null)
            return Content("dot", t.t(S.ADV_NO_TIMING), pal.warn, "", pal.warn, dist)
        val arrival = when (adv.arrivalColor) {
            SignalColor.GREEN, SignalColor.GREEN_PERMISSIVE -> t.t(S.ON_ARRIVAL_GREEN)
            SignalColor.YELLOW, SignalColor.FLASH_YELLOW -> t.t(S.ON_ARRIVAL_YELLOW)
            SignalColor.RED, SignalColor.RED_AMBER, SignalColor.FLASH_RED -> t.t(S.ON_ARRIVAL_RED)
            else -> if (adv.etaS != null) t.t(S.ON_ARRIVAL_UNKNOWN) else ""
        }
        // When the lamp shows the light the rider will meet, say in words what the live head is doing.
        val live = if (lamp?.ahead == true && fc.color.canPass && remaining != null && fc.current?.endS != null)
            sig + " " + t.t(S.ENDS_IN) + " " + Fmt.secs(remaining) else sig
        val foot = live + " · " + dist
        return when (adv.kind) {
            AdviceKind.HOLD -> Content("hold", t.t(S.ADV_HOLD), pal.good, band(adv, s), pal.good,
                foot + (if (arrival.isNotEmpty()) " · $arrival" else ""))
            AdviceKind.SPEED_UP -> Content("up", t.t(S.ADV_SPEED_UP), pal.warn, band(adv, s), pal.warn, foot + (if (arrival.isNotEmpty()) " · $arrival" else ""))
            AdviceKind.SLOW_DOWN -> Content("down", t.t(S.ADV_SLOW_DOWN), pal.warn, band(adv, s), pal.warn, foot + (if (arrival.isNotEmpty()) " · $arrival" else ""))
            AdviceKind.STOP -> Content("stop", t.t(if (ap.distM > 60.0) S.ADV_STOP_FAR else S.ADV_STOP), pal.bad,
                adv.nextOpenS?.let { t.t(S.NEXT_GREEN_IN) + " " + Fmt.secs(it) } ?: "",
                pal.bad, foot + (adv.waitS?.takeIf { it > 1.0 }?.let { " · " + t.t(S.WAIT_ABOUT) + " " + Fmt.secs(it) } ?: ""))
            AdviceKind.WAIT -> Content("stop", t.t(S.ADV_WAIT), pal.bad, adv.nextOpenS?.let { t.t(S.NEXT_GREEN_IN) + " " + Fmt.secs(it) } ?: "", pal.bad, foot)
            AdviceKind.GO -> Content("go", t.t(S.ADV_GO), pal.good, remaining?.let { t.t(S.ENDS_IN) + " " + Fmt.secs(it) } ?: "", pal.good, foot)
            AdviceKind.CLEAR -> Content("clear", t.t(S.ADV_CLEAR), pal.warn, remaining?.let { t.t(S.ENDS_IN) + " " + Fmt.secs(it) } ?: "", pal.warn, foot)
            AdviceKind.NONE -> {
                val c = fc.color
                val title = signalName(c)
                val sub = when {
                    c.isRedFamily -> fc.nextOpenS()?.let { t.t(S.NEXT_GREEN_IN) + " " + Fmt.secs(it) } ?: ""
                    c.canPass -> remaining?.let { t.t(S.ENDS_IN) + " " + Fmt.secs(it) } ?: ""
                    else -> ""
                }
                Content("dot", title, lampCol, sub, lampCol, dist)
            }
        }
    }

    private fun band(adv: Advice, s: HudSnapshot): String {
        val unit = s.config.unit
        val lo = unit.fromMps(adv.loMps); val hi = unit.fromMps(adv.hiMps)
        val a = Math.round(lo).toInt(); val b = Math.round(hi).toInt()
        return (if (a >= b) "$a" else "$a–$b") + " " + unit.label
    }

    private fun signalName(c: SignalColor?): String = k.text.t(when (c) {
        SignalColor.GREEN -> S.SIG_GREEN
        SignalColor.GREEN_PERMISSIVE -> S.SIG_GREEN_PERMISSIVE
        SignalColor.YELLOW -> S.SIG_YELLOW
        SignalColor.RED -> S.SIG_RED
        SignalColor.RED_AMBER -> S.SIG_RED_AMBER
        SignalColor.FLASH_RED -> S.SIG_FLASH_RED
        SignalColor.FLASH_YELLOW -> S.SIG_FLASH_YELLOW
        SignalColor.DARK -> S.SIG_DARK
        else -> S.SIG_UNKNOWN
    })

    // ----------------------------------------------------------------- links strip

    /** One pill per signal group: manoeuvre pictogram, colour dot, seconds left. */
    fun drawLinks(c: Canvas, area: RectF, s: HudSnapshot) {
        val ap = s.approach ?: return
        val pal = k.pal
        val links = ap.links.filter { it.forecast != null }
        if (links.size < 2) return
        val gap = k.dp(8f)
        val cell = (area.width() - gap * (links.size - 1)) / links.size
        for ((i, lv) in links.withIndex()) {
            val left = area.left + i * (cell + gap)
            k.r2.set(left, area.top, left + cell, area.bottom)
            val primary = lv === ap.primary || lv.signalGroup == ap.primary?.signalGroup
            val col = lv.forecast?.color?.let { pal.lamp(it) } ?: pal.sigOff
            k.fill(c, k.r2, 12f, if (primary) k.alpha(col, 0.16f) else pal.panel)
            k.outline(c, k.r2, 12f, if (primary) k.alpha(col, 0.7f) else pal.stroke, if (primary) 1.6f else 1f)
            val cy = area.centerY()
            val m = lv.maneuvers.minByOrNull { it.rank } ?: Maneuver.STRAIGHT
            Glyphs.maneuver(k, c, m, left + k.dp(18f), cy, k.dp(8.5f), 0f, if (primary) pal.text else pal.text2)
            k.circle(c, left + k.dp(40f), cy, k.dp(6f), col)
            val rem = lv.forecast?.remainingS
            val txt = if (rem != null) Fmt.secs(rem) else "?"
            k.textMid(c, txt, left + k.dp(54f), cy, 14f, if (primary) pal.text else pal.text2, Paint.Align.LEFT, Face.BOLD)
            if (cell > k.dp(130f)) k.textMid(c, "${k.text.t(S.GROUP)} ${lv.signalGroup}", left + cell - k.dp(8f), cy, 11f, pal.text3, Paint.Align.RIGHT, Face.REGULAR)
        }
    }
}

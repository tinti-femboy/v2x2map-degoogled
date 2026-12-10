package org.opentrafficmap.receiver.hud.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.cos
import kotlin.math.sin

enum class Face { REGULAR, MEDIUM, BOLD, MONO }

/**
 * Small set of drawing helpers shared by all HUD panels. Every helper sets the complete Paint state it
 * needs, so nothing leaks from one call to the next. Sizes are in dp unless the name says `Px`.
 */
class Kit(val density: Float, var pal: HudPalette, val text: HudText) {

    private val p = Paint().apply { isAntiAlias = true }

    /** Seconds between the snapshot being taken and this frame being drawn (0 when unknown); lets fast-moving numbers be extrapolated. */
    var frameLagS: Double = 0.0

    /** Set by a panel while it draws something that moves; the host then redraws on every display frame. */
    var animating = false
    val path = Path()
    val r = RectF()
    val r2 = RectF()

    private val regular: Typeface = Typeface.DEFAULT
    private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val bold: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val mono: Typeface = Typeface.create("monospace", Typeface.BOLD)

    fun dp(v: Float) = v * density

    // ------------------------------------------------------------------ colour

    fun alpha(c: Int, a: Float): Int =
        Color.argb((Color.alpha(c) * a).toInt().coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))

    fun mix(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun m(x: Int, y: Int) = (x + (y - x) * k).toInt().coerceIn(0, 255)
        return Color.argb(m(Color.alpha(a), Color.alpha(b)), m(Color.red(a), Color.red(b)), m(Color.green(a), Color.green(b)), m(Color.blue(a), Color.blue(b)))
    }

    // -------------------------------------------------------------- primitives

    private fun fillPaint(color: Int): Paint { p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.color = color; return p }

    private fun strokePaint(color: Int, widthPx: Float, cap: Paint.Cap = Paint.Cap.ROUND, dashDp: FloatArray? = null): Paint {
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.color = color; p.strokeWidth = widthPx
        p.strokeCap = cap; p.strokeJoin = Paint.Join.ROUND
        if (dashDp != null) p.setPathEffect(DashPathEffect(floatArrayOf(dp(dashDp[0]), dp(dashDp[1])), 0f))
        return p
    }

    fun rect(c: Canvas, l: Float, t: Float, rr: Float, b: Float, color: Int) { c.drawRect(l, t, rr, b, fillPaint(color)) }

    fun fill(c: Canvas, rect: RectF, radiusDp: Float, color: Int) {
        c.drawRoundRect(rect, dp(radiusDp), dp(radiusDp), fillPaint(color))
    }

    fun outline(c: Canvas, rect: RectF, radiusDp: Float, color: Int, widthDp: Float = 1f) {
        c.drawRoundRect(rect, dp(radiusDp), dp(radiusDp), strokePaint(color, dp(widthDp)))
    }

    fun panel(c: Canvas, rect: RectF, radiusDp: Float = 14f, fillColor: Int = pal.panel, strokeColor: Int = pal.stroke) {
        fill(c, rect, radiusDp, fillColor)
        outline(c, rect, radiusDp, strokeColor, 1f)
    }

    fun line(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, color: Int, widthDp: Float, cap: Paint.Cap = Paint.Cap.ROUND, dashDp: FloatArray? = null) {
        c.drawLine(x1, y1, x2, y2, strokePaint(color, dp(widthDp), cap, dashDp))
    }

    fun linePx(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, color: Int, widthPx: Float, cap: Paint.Cap = Paint.Cap.ROUND) {
        c.drawLine(x1, y1, x2, y2, strokePaint(color, widthPx, cap))
    }

    fun circle(c: Canvas, x: Float, y: Float, radius: Float, color: Int) { c.drawCircle(x, y, radius, fillPaint(color)) }

    fun ring(c: Canvas, x: Float, y: Float, radius: Float, color: Int, widthDp: Float) {
        c.drawCircle(x, y, radius, strokePaint(color, dp(widthDp)))
    }

    /** Arc around (cx, cy); angles in degrees, 0 = 3 o'clock, clockwise positive. */
    fun arc(c: Canvas, cx: Float, cy: Float, radius: Float, startDeg: Float, sweepDeg: Float, color: Int, widthPx: Float, cap: Paint.Cap = Paint.Cap.ROUND) {
        r.set(cx - radius, cy - radius, cx + radius, cy + radius)
        c.drawArc(r, startDeg, sweepDeg, false, strokePaint(color, widthPx, cap))
    }

    fun polyline(c: Canvas, xs: FloatArray, ys: FloatArray, n: Int, color: Int, widthPx: Float, dashDp: FloatArray? = null) {
        if (n < 2) return
        path.reset()
        path.moveTo(xs[0], ys[0])
        for (i in 1 until n) path.lineTo(xs[i], ys[i])
        c.drawPath(path, strokePaint(color, widthPx, Paint.Cap.ROUND, dashDp))
    }

    fun polygon(c: Canvas, color: Int, vararg xy: Float) {
        path.reset()
        path.moveTo(xy[0], xy[1])
        var i = 2
        while (i + 1 < xy.size) { path.lineTo(xy[i], xy[i + 1]); i += 2 }
        path.close()
        c.drawPath(path, fillPaint(color))
    }

    fun strokePath(c: Canvas, color: Int, widthPx: Float, cap: Paint.Cap = Paint.Cap.ROUND) { c.drawPath(path, strokePaint(color, widthPx, cap)) }
    fun fillPath(c: Canvas, color: Int) { c.drawPath(path, fillPaint(color)) }

    /** Triangle pointing along [headingDeg] (0 = up, clockwise). */
    fun arrow(c: Canvas, cx: Float, cy: Float, size: Float, headingDeg: Float, color: Int) {
        val a = Math.toRadians(headingDeg.toDouble())
        val s = sin(a).toFloat(); val co = cos(a).toFloat()
        fun px(x: Float, y: Float) = cx + x * co - y * s
        fun py(x: Float, y: Float) = cy + x * s + y * co
        polygon(c, color,
            px(0f, -size), py(0f, -size),
            px(size * 0.72f, size * 0.78f), py(size * 0.72f, size * 0.78f),
            px(0f, size * 0.38f), py(0f, size * 0.38f),
            px(-size * 0.72f, size * 0.78f), py(-size * 0.72f, size * 0.78f))
    }

    // -------------------------------------------------------------------- text

    private fun textPaint(sizeDp: Float, color: Int, align: Paint.Align, face: Face, spacingEm: Float): Paint {
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.color = color
        p.textSize = dp(sizeDp); p.textAlign = align
        p.setTypeface(when (face) { Face.REGULAR -> regular; Face.MEDIUM -> medium; Face.BOLD -> bold; Face.MONO -> mono })
        if (spacingEm != 0f) p.letterSpacing = spacingEm
        p.fontFeatureSettings = "tnum"
        return p
    }

    fun measure(s: String, sizeDp: Float, face: Face = Face.REGULAR, spacingEm: Float = 0f): Float =
        textPaint(sizeDp, Color.BLACK, Paint.Align.LEFT, face, spacingEm).measureText(s)

    /** Text with its baseline at [y]. */
    fun text(c: Canvas, s: String, x: Float, y: Float, sizeDp: Float, color: Int, align: Paint.Align = Paint.Align.LEFT, face: Face = Face.REGULAR, spacingEm: Float = 0f) {
        c.drawText(s, x, y, textPaint(sizeDp, color, align, face, spacingEm))
    }

    /** Text whose x-height centre sits at [cy]. */
    fun textMid(c: Canvas, s: String, x: Float, cy: Float, sizeDp: Float, color: Int, align: Paint.Align = Paint.Align.LEFT, face: Face = Face.REGULAR, spacingEm: Float = 0f) {
        val tp = textPaint(sizeDp, color, align, face, spacingEm)
        val fm = tp.getFontMetrics()
        c.drawText(s, x, cy - (fm.ascent + fm.descent) / 2f + dp(sizeDp) * 0.02f, tp)
    }

    /** Largest size ≤ [sizeDp] at which [s] fits into [maxWidthPx]. */
    fun fit(s: String, maxWidthPx: Float, sizeDp: Float, face: Face = Face.REGULAR, minDp: Float = 8f, spacingEm: Float = 0f): Float {
        var size = sizeDp
        while (size > minDp && measure(s, size, face, spacingEm) > maxWidthPx) size -= 0.5f
        return size
    }

    fun textFit(c: Canvas, s: String, x: Float, cy: Float, maxWidthPx: Float, sizeDp: Float, color: Int, align: Paint.Align = Paint.Align.LEFT, face: Face = Face.REGULAR) {
        textMid(c, s, x, cy, fit(s, maxWidthPx, sizeDp, face), color, align, face)
    }

    /** Pill with text; returns its width in px. [x] is the left edge ([align] LEFT) or right edge (RIGHT). */
    fun chip(c: Canvas, s: String, x: Float, cy: Float, sizeDp: Float, fg: Int, bg: Int, align: Paint.Align = Paint.Align.LEFT, face: Face = Face.MEDIUM, padDp: Float = 7f): Float {
        val w = measure(s, sizeDp, face) + dp(padDp) * 2
        val h = dp(sizeDp) * 1.75f
        val left = if (align == Paint.Align.RIGHT) x - w else x
        r2.set(left, cy - h / 2, left + w, cy + h / 2)
        fill(c, r2, sizeDp, bg)
        textMid(c, s, left + w / 2, cy, sizeDp, fg, Paint.Align.CENTER, face)
        return w
    }

    // -------------------------------------------------------------- composite

    /** Chevrons / glyphs used by the advice banner. [kind] is one of the AdviceKind names. */
    fun glyph(c: Canvas, name: String, cx: Float, cy: Float, size: Float, color: Int) {
        val w = size * 0.16f
        when (name) {
            "up" -> {
                path.reset(); path.moveTo(cx - size * 0.5f, cy + size * 0.12f); path.lineTo(cx, cy - size * 0.38f); path.lineTo(cx + size * 0.5f, cy + size * 0.12f)
                strokePath(c, color, w)
                path.reset(); path.moveTo(cx - size * 0.5f, cy + size * 0.5f); path.lineTo(cx, cy); path.lineTo(cx + size * 0.5f, cy + size * 0.5f)
                strokePath(c, alpha(color, 0.55f), w)
            }
            "down" -> {
                path.reset(); path.moveTo(cx - size * 0.5f, cy - size * 0.12f); path.lineTo(cx, cy + size * 0.38f); path.lineTo(cx + size * 0.5f, cy - size * 0.12f)
                strokePath(c, color, w)
                path.reset(); path.moveTo(cx - size * 0.5f, cy - size * 0.5f); path.lineTo(cx, cy); path.lineTo(cx + size * 0.5f, cy - size * 0.5f)
                strokePath(c, alpha(color, 0.55f), w)
            }
            "hold" -> {
                linePx(c, cx - size * 0.5f, cy - size * 0.18f, cx + size * 0.5f, cy - size * 0.18f, color, w)
                linePx(c, cx - size * 0.5f, cy + size * 0.18f, cx + size * 0.5f, cy + size * 0.18f, color, w)
            }
            "stop" -> {
                r2.set(cx - size * 0.46f, cy - size * 0.46f, cx + size * 0.46f, cy + size * 0.46f)
                c.drawRoundRect(r2, size * 0.14f, size * 0.14f, fillPaint(color))
            }
            "go" -> {
                path.reset(); path.moveTo(cx - size * 0.42f, cy + size * 0.02f); path.lineTo(cx - size * 0.1f, cy + size * 0.34f); path.lineTo(cx + size * 0.46f, cy - size * 0.32f)
                strokePath(c, color, w * 1.2f)
            }
            "clear" -> {
                polygon(c, color, cx - size * 0.4f, cy - size * 0.42f, cx + size * 0.48f, cy, cx - size * 0.4f, cy + size * 0.42f)
            }
            else -> {
                circle(c, cx, cy, size * 0.12f, color)
            }
        }
    }
}

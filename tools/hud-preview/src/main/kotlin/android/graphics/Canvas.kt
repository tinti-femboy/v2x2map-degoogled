package android.graphics

import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage

/** Canvas backed by Graphics2D so the HUD can be rendered to PNG on the JVM. Test sources only. */
class Canvas(val image: BufferedImage) {
    private val g: Graphics2D = image.createGraphics().also {
        it.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        it.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        it.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        it.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    }
    private data class State(val tx: AffineTransform, val clip: java.awt.Shape?)
    private val stack = ArrayList<State>()

    fun getWidth() = image.width
    fun getHeight() = image.height

    fun save(): Int { stack += State(g.transform, g.clip); return stack.size }
    fun restore() { if (stack.isNotEmpty()) { val s = stack.removeAt(stack.size - 1); g.transform = s.tx; g.clip = s.clip } }
    fun restoreToCount(n: Int) { while (stack.size >= n && stack.isNotEmpty()) restore() }
    fun translate(dx: Float, dy: Float) { g.translate(dx.toDouble(), dy.toDouble()) }
    fun scale(sx: Float, sy: Float) { g.scale(sx.toDouble(), sy.toDouble()) }
    fun scale(sx: Float, sy: Float, px: Float, py: Float) { translate(px, py); scale(sx, sy); translate(-px, -py) }
    fun rotate(deg: Float) { g.rotate(Math.toRadians(deg.toDouble())) }
    fun rotate(deg: Float, px: Float, py: Float) { g.rotate(Math.toRadians(deg.toDouble()), px.toDouble(), py.toDouble()) }

    fun clipRect(l: Float, t: Float, r: Float, b: Float): Boolean { g.clip(Rectangle2D.Float(l, t, r - l, b - t)); return true }
    fun clipRect(r: RectF): Boolean = clipRect(r.left, r.top, r.right, r.bottom)
    fun clipPath(p: Path): Boolean { g.clip(p.p2d); return true }
    fun clipPath(p: Path, op: Region.Op): Boolean {
        if (op == Region.Op.DIFFERENCE) {
            val cur = g.clip ?: java.awt.Rectangle(-100000, -100000, 200000, 200000)
            val a = java.awt.geom.Area(cur)
            a.subtract(java.awt.geom.Area(p.p2d))
            g.clip = a
        } else g.clip(p.p2d)
        return true
    }

    fun drawColor(c: Int) {
        val old = g.composite
        g.composite = AlphaComposite.SrcOver
        g.color = java.awt.Color(c, true)
        g.fill(java.awt.Rectangle(0, 0, image.width, image.height).also { })
        g.composite = old
    }

    private fun applyStroke(p: Paint) {
        val cap = when (p.strokeCap) { Paint.Cap.BUTT -> BasicStroke.CAP_BUTT; Paint.Cap.ROUND -> BasicStroke.CAP_ROUND; Paint.Cap.SQUARE -> BasicStroke.CAP_SQUARE }
        val join = when (p.strokeJoin) { Paint.Join.MITER -> BasicStroke.JOIN_MITER; Paint.Join.ROUND -> BasicStroke.JOIN_ROUND; Paint.Join.BEVEL -> BasicStroke.JOIN_BEVEL }
        val dash = (p.getPathEffect() as? DashPathEffect)
        g.stroke = if (dash != null && dash.intervals.isNotEmpty() && dash.intervals.all { it > 0f })
            BasicStroke(maxOf(p.strokeWidth, 0.01f), cap, join, 10f, dash.intervals, dash.phase)
        else BasicStroke(maxOf(p.strokeWidth, 0.01f), cap, join, 10f)
    }

    private fun draw(shape: java.awt.Shape, p: Paint) {
        g.color = java.awt.Color(p.color, true)
        when (p.style) {
            Paint.Style.FILL -> g.fill(shape)
            Paint.Style.STROKE -> { applyStroke(p); g.draw(shape) }
            Paint.Style.FILL_AND_STROKE -> { g.fill(shape); applyStroke(p); g.draw(shape) }
        }
    }

    fun drawRect(l: Float, t: Float, r: Float, b: Float, p: Paint) = draw(Rectangle2D.Float(l, t, r - l, b - t), p)
    fun drawRect(r: RectF, p: Paint) = drawRect(r.left, r.top, r.right, r.bottom, p)
    fun drawRoundRect(r: RectF, rx: Float, ry: Float, p: Paint) = draw(RoundRectangle2D.Float(r.left, r.top, r.width(), r.height(), rx * 2, ry * 2), p)
    fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, rx: Float, ry: Float, p: Paint) =
        draw(RoundRectangle2D.Float(l, t, r - l, b - t, rx * 2, ry * 2), p)
    fun drawCircle(x: Float, y: Float, rad: Float, p: Paint) = draw(Ellipse2D.Float(x - rad, y - rad, rad * 2, rad * 2), p)
    fun drawOval(r: RectF, p: Paint) = draw(Ellipse2D.Float(r.left, r.top, r.width(), r.height()), p)
    fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float, p: Paint) {
        g.color = java.awt.Color(p.color, true); applyStroke(p); g.draw(Line2D.Float(x1, y1, x2, y2))
    }
    fun drawPath(path: Path, p: Paint) = draw(path.p2d, p)
    fun drawArc(r: RectF, start: Float, sweep: Float, useCenter: Boolean, p: Paint) {
        val arc = Arc2D.Float(r.left, r.top, r.width(), r.height(), -start, -sweep, if (useCenter) Arc2D.PIE else Arc2D.OPEN)
        draw(arc, p)
    }
    fun drawArc(l: Float, t: Float, r: Float, b: Float, start: Float, sweep: Float, useCenter: Boolean, p: Paint) =
        drawArc(RectF(l, t, r, b), start, sweep, useCenter, p)

    fun drawText(s: String, x: Float, y: Float, p: Paint) {
        g.color = java.awt.Color(p.color, true)
        g.font = p.awtFont()
        val w = p.measureText(s)
        val dx = when (p.textAlign) { Paint.Align.LEFT -> 0f; Paint.Align.CENTER -> -w / 2f; Paint.Align.RIGHT -> -w }
        g.drawString(s, x + dx, y)
    }

    fun dispose() { g.dispose() }
}

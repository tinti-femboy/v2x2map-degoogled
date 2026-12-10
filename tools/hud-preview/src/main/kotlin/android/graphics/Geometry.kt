package android.graphics

/** JVM stand-ins for the `android.graphics` types the HUD drawing code uses. Test sources only. */
open class RectF() {
    @JvmField var left = 0f
    @JvmField var top = 0f
    @JvmField var right = 0f
    @JvmField var bottom = 0f

    constructor(l: Float, t: Float, r: Float, b: Float) : this() { left = l; top = t; right = r; bottom = b }
    constructor(o: RectF) : this(o.left, o.top, o.right, o.bottom)

    fun width() = right - left
    fun height() = bottom - top
    fun centerX() = (left + right) / 2f
    fun centerY() = (top + bottom) / 2f
    fun isEmpty() = left >= right || top >= bottom
    fun set(l: Float, t: Float, r: Float, b: Float) { left = l; top = t; right = r; bottom = b }
    fun set(o: RectF) { set(o.left, o.top, o.right, o.bottom) }
    fun inset(dx: Float, dy: Float) { left += dx; top += dy; right -= dx; bottom -= dy }
    fun offset(dx: Float, dy: Float) { left += dx; right += dx; top += dy; bottom += dy }
    fun offsetTo(x: Float, y: Float) { offset(x - left, y - top) }
    fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
    fun union(o: RectF) { left = minOf(left, o.left); top = minOf(top, o.top); right = maxOf(right, o.right); bottom = maxOf(bottom, o.bottom) }
    fun setEmpty() { set(0f, 0f, 0f, 0f) }
    override fun toString() = "RectF($left, $top, $right, $bottom)"
}

open class Rect() {
    @JvmField var left = 0
    @JvmField var top = 0
    @JvmField var right = 0
    @JvmField var bottom = 0

    constructor(l: Int, t: Int, r: Int, b: Int) : this() { left = l; top = t; right = r; bottom = b }

    fun width() = right - left
    fun height() = bottom - top
    fun centerX() = (left + right) / 2
    fun centerY() = (top + bottom) / 2
    fun set(l: Int, t: Int, r: Int, b: Int) { left = l; top = t; right = r; bottom = b }
    fun contains(x: Int, y: Int) = x >= left && x < right && y >= top && y < bottom
}

open class PathEffect
class DashPathEffect(@JvmField val intervals: FloatArray, @JvmField val phase: Float) : PathEffect()

class Typeface private constructor(val family: String, val style: Int) {
    companion object {
        const val NORMAL = 0
        const val BOLD = 1
        const val ITALIC = 2
        const val BOLD_ITALIC = 3

        @JvmField val DEFAULT = Typeface(java.awt.Font.SANS_SERIF, NORMAL)
        @JvmField val DEFAULT_BOLD = Typeface(java.awt.Font.SANS_SERIF, BOLD)
        @JvmField val SANS_SERIF = Typeface(java.awt.Font.SANS_SERIF, NORMAL)
        @JvmField val MONOSPACE = Typeface(java.awt.Font.MONOSPACED, NORMAL)

        @JvmStatic fun create(family: Typeface?, style: Int): Typeface = Typeface(family?.family ?: java.awt.Font.SANS_SERIF, style)
        @JvmStatic fun create(family: String?, style: Int): Typeface = when {
            family == null -> Typeface(java.awt.Font.SANS_SERIF, style)
            family.contains("mono") -> Typeface(java.awt.Font.MONOSPACED, style)
            else -> Typeface(java.awt.Font.SANS_SERIF, style)
        }
    }

    fun awt(size: Float): java.awt.Font {
        val st = (if (style and BOLD != 0) java.awt.Font.BOLD else 0) or (if (style and ITALIC != 0) java.awt.Font.ITALIC else 0)
        return java.awt.Font(family, st, 1).deriveFont(size)
    }
}

class Path() {
    @JvmField val p2d = java.awt.geom.Path2D.Float()

    constructor(o: Path) : this() { p2d.append(o.p2d, false) }

    fun reset() { p2d.reset() }
    fun rewind() { p2d.reset() }
    fun moveTo(x: Float, y: Float) { p2d.moveTo(x.toDouble(), y.toDouble()) }
    fun lineTo(x: Float, y: Float) { if (p2d.currentPoint == null) p2d.moveTo(x.toDouble(), y.toDouble()) else p2d.lineTo(x.toDouble(), y.toDouble()) }
    fun quadTo(x1: Float, y1: Float, x2: Float, y2: Float) { p2d.quadTo(x1.toDouble(), y1.toDouble(), x2.toDouble(), y2.toDouble()) }
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
        p2d.curveTo(x1.toDouble(), y1.toDouble(), x2.toDouble(), y2.toDouble(), x3.toDouble(), y3.toDouble())
    }
    fun close() { if (p2d.currentPoint != null) p2d.closePath() }

    fun addRect(l: Float, t: Float, r: Float, b: Float, dir: Direction) {
        p2d.append(java.awt.geom.Rectangle2D.Float(l, t, r - l, b - t), false)
    }
    fun addRect(r: RectF, dir: Direction) = addRect(r.left, r.top, r.right, r.bottom, dir)
    fun addRoundRect(r: RectF, rx: Float, ry: Float, dir: Direction) {
        p2d.append(java.awt.geom.RoundRectangle2D.Float(r.left, r.top, r.width(), r.height(), rx * 2, ry * 2), false)
    }
    fun addCircle(x: Float, y: Float, radius: Float, dir: Direction) {
        p2d.append(java.awt.geom.Ellipse2D.Float(x - radius, y - radius, radius * 2, radius * 2), false)
    }
    fun addOval(r: RectF, dir: Direction) { p2d.append(java.awt.geom.Ellipse2D.Float(r.left, r.top, r.width(), r.height()), false) }
    /** Android angles: 0 = 3 o'clock, positive = clockwise (screen coordinates). AWT arcs run counter-clockwise from 3 o'clock. */
    fun arcTo(r: RectF, startAngle: Float, sweepAngle: Float, forceMoveTo: Boolean) {
        val arc = java.awt.geom.Arc2D.Float(r.left, r.top, r.width(), r.height(), -startAngle, -sweepAngle, java.awt.geom.Arc2D.OPEN)
        p2d.append(arc, !forceMoveTo && p2d.currentPoint != null)
    }
    fun addArc(r: RectF, startAngle: Float, sweepAngle: Float) = arcTo(r, startAngle, sweepAngle, true)
    fun isEmpty(): Boolean = p2d.currentPoint == null
    fun computeBounds(out: RectF, exact: Boolean) {
        val b = p2d.bounds2D
        out.set(b.minX.toFloat(), b.minY.toFloat(), b.maxX.toFloat(), b.maxY.toFloat())
    }
    fun offset(dx: Float, dy: Float) { p2d.transform(java.awt.geom.AffineTransform.getTranslateInstance(dx.toDouble(), dy.toDouble())) }

    enum class Direction { CW, CCW }
}

/** Only what the HUD uses: the clip operations. */
class Region {
    enum class Op { DIFFERENCE, INTERSECT, UNION, XOR, REVERSE_DIFFERENCE, REPLACE }
}

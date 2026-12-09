package android.graphics

import java.awt.font.FontRenderContext

class Paint() {
    companion object { const val ANTI_ALIAS_FLAG = 1 }

    enum class Style { FILL, STROKE, FILL_AND_STROKE }
    enum class Cap { BUTT, ROUND, SQUARE }
    enum class Join { MITER, ROUND, BEVEL }
    enum class Align { LEFT, CENTER, RIGHT }

    class FontMetrics {
        @JvmField var top = 0f
        @JvmField var ascent = 0f
        @JvmField var descent = 0f
        @JvmField var bottom = 0f
        @JvmField var leading = 0f
    }

    constructor(flags: Int) : this() { aa = flags and ANTI_ALIAS_FLAG != 0 }
    constructor(o: Paint) : this() { set(o) }

    @JvmField var colorInt: Int = Color.BLACK
    private var styleV = Style.FILL
    private var widthV = 0f
    private var capV = Cap.BUTT
    private var joinV = Join.MITER
    private var alignV = Align.LEFT
    private var sizeV = 12f
    private var tf: Typeface = Typeface.DEFAULT
    private var effect: PathEffect? = null
    private var spacing = 0f
    private var aa = false

    fun set(o: Paint) {
        colorInt = o.colorInt; styleV = o.styleV; widthV = o.widthV; capV = o.capV; joinV = o.joinV
        alignV = o.alignV; sizeV = o.sizeV; tf = o.tf; effect = o.effect; spacing = o.spacing; aa = o.aa
    }

    fun reset() { set(Paint()) }

    var color: Int
        get() = colorInt
        set(v) { colorInt = v }
    var style: Style
        get() = styleV
        set(v) { styleV = v }
    var strokeWidth: Float
        get() = widthV
        set(v) { widthV = v }
    var strokeCap: Cap
        get() = capV
        set(v) { capV = v }
    var strokeJoin: Join
        get() = joinV
        set(v) { joinV = v }
    var textAlign: Align
        get() = alignV
        set(v) { alignV = v }
    var textSize: Float
        get() = sizeV
        set(v) { sizeV = v }
    // android.graphics.Paint returns the argument from these two setters; the JVM descriptor must match.
    fun getTypeface(): Typeface? = tf
    fun setTypeface(t: Typeface?): Typeface? { tf = t ?: Typeface.DEFAULT; return t }
    fun getPathEffect(): PathEffect? = effect
    fun setPathEffect(e: PathEffect?): PathEffect? { effect = e; return e }
    var letterSpacing: Float
        get() = spacing
        set(v) { spacing = v }
    var isAntiAlias: Boolean
        get() = aa
        set(v) { aa = v }
    var isFakeBoldText: Boolean = false
    var fontFeatureSettings: String? = null
    var alpha: Int
        get() = Color.alpha(colorInt)
        set(v) { colorInt = (colorInt and 0x00FFFFFF) or ((v and 255) shl 24) }

    // ---- JVM-side helpers (not part of android.graphics.Paint)
    fun awtFont(): java.awt.Font {
        var f = tf.awt(sizeV)
        if (spacing != 0f) f = f.deriveFont(mapOf(java.awt.font.TextAttribute.TRACKING to spacing))
        return f
    }

    private val frc = FontRenderContext(null, true, true)

    fun measureText(s: String): Float = awtFont().getStringBounds(s, frc).width.toFloat()
    fun measureText(s: CharSequence, start: Int, end: Int): Float = measureText(s.subSequence(start, end).toString())

    fun getTextBounds(s: String, start: Int, end: Int, out: Rect) {
        val t = s.substring(start, end)
        val gv = awtFont().createGlyphVector(frc, t)
        val b = gv.visualBounds
        out.set(Math.floor(b.minX).toInt(), Math.floor(b.minY).toInt(), Math.ceil(b.maxX).toInt(), Math.ceil(b.maxY).toInt())
    }

    fun getFontMetrics(): FontMetrics {
        val lm = awtFont().getLineMetrics("Hg", frc)
        return FontMetrics().apply {
            ascent = -lm.ascent; descent = lm.descent; top = -lm.ascent; bottom = lm.descent; leading = lm.leading
        }
    }

    fun fontSpacing(): Float { val m = getFontMetrics(); return m.descent - m.ascent + m.leading }
}

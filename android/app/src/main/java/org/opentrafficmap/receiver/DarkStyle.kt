package org.opentrafficmap.receiver

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URL
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Turns a light MapLibre / Mapbox style into a dark one, so the base map follows the app's dark mode
 * whatever style the tile server offers.
 *
 * Android's force-dark only restyles views; the map is drawn by the GPU from a style document that has
 * no notion of dark mode. So the style JSON itself is rewritten before it is loaded: every colour is
 * remapped according to what it paints, not just inverted —
 *
 *  * **surfaces** (background, land, water, parks, buildings): lightness inverted into a dark range, so land
 *    becomes near-black and buildings, which are darker than land by day, come out lighter than it,
 *  * **lines** (roads, rails, boundaries): not inverted but darkened into a mid range, so roads stay lighter
 *    than the land they cross (an inverted map has dark roads with bright casings),
 *  * **text, icons and dots**: inverted to light, **halos and dot outlines**: to dark.
 *
 * Colour literals are found in plain properties, in expressions (`interpolate`, `step`, `match`, `case`,
 * `coalesce`, `let`, `rgb[a]`, `to-color`) and in legacy function objects. Anything unrecognised is left
 * alone, so the worst case is a patch of the map that stays light. Pure Kotlin on `org.json`: unit tested.
 */
object DarkStyle {

    enum class Role { SURFACE, LINE, TEXT, HALO }

    private val PAINT_ROLES = mapOf(
        "background-color" to Role.SURFACE,
        "fill-color" to Role.SURFACE,
        "fill-extrusion-color" to Role.SURFACE,
        "fill-outline-color" to Role.LINE,
        "line-color" to Role.LINE,
        "line-gradient" to Role.LINE,
        "circle-color" to Role.TEXT,            // dots are data, like icons: they must stay vivid on the dark map
        "circle-stroke-color" to Role.HALO,
        "text-color" to Role.TEXT,
        "icon-color" to Role.TEXT,
        "text-halo-color" to Role.HALO,
        "icon-halo-color" to Role.HALO,
    )

    /** A style whose typical surface is darker than this is dark already. */
    private const val DARK_MEDIAN_L = 0.35

    /** Raster tiles (satellite, scanned maps) cannot be recoloured, only dimmed. */
    private const val RASTER_BRIGHTNESS_MAX = 0.6

    /** Sprite patterns cannot be recoloured either; fade them so they do not glow on the dark map. */
    private const val PATTERN_OPACITY = 0.3

    // ---------------------------------------------------------------------------------------------- API

    /** Style names or URLs that announce a dark style. */
    fun looksDark(name: String?, url: String?): Boolean {
        val s = (name.orEmpty() + " " + url.orEmpty()).lowercase(Locale.ROOT)
        return listOf("dark", "night", "noir", "black").any { s.contains(it) }
    }

    /**
     * The dark version of [json], or null when it is not a style, is dark already or has nothing to recolour
     * (the caller then loads the original). Relative sprite / glyph / source URLs are made absolute against
     * [baseUrl] because a style loaded from a string has no location to resolve them from.
     */
    fun darken(json: String, baseUrl: String? = null): String? {
        val style = try { JSONObject(json) } catch (_: JSONException) { return null }
        val layers = style.optJSONArray("layers") ?: return null
        if (isDark(layers)) return null

        var changed = 0
        val mapper: (Rgba, Role) -> Rgba = { c, role -> changed++; recolor(c, role) }
        val out = JSONArray()
        for (i in 0 until layers.length()) {
            val layer = layers.optJSONObject(i)
            out.put(if (layer == null) layers.opt(i) else processLayer(layer, mapper).also { if (it.second) changed++ }.first)
        }
        if (changed == 0) return null
        style.put("layers", out)
        if (baseUrl != null) resolveUrls(style, baseUrl)
        return style.toString()
    }

    // ----------------------------------------------------------------------------------- recolouring

    /** The dark counterpart of [c] for something painted as [role]. Alpha is kept. */
    fun recolor(c: Rgba, role: Role): Rgba {
        val hsl = toHsl(c)
        val (l, s) = when (role) {
            Role.SURFACE -> (0.05 + 0.55 * (1 - hsl.l)) to hsl.s * 0.65
            // white minor roads and light casings land close together; saturated major roads stay distinct by hue
            Role.LINE -> (0.13 + 0.26 * min(hsl.l, 0.9) / 0.9) to hsl.s * 0.85
            Role.TEXT -> (0.95 - 0.75 * hsl.l).coerceIn(0.5, 0.92) to hsl.s * 0.8
            Role.HALO -> (0.05 + 0.25 * (1 - hsl.l)) to hsl.s * 0.7
        }
        return fromHsl(hsl.h, min(1.0, s), l, c.a)
    }

    /** Median lightness of everything painted as a surface; below [DARK_MEDIAN_L] the style is dark already. */
    private fun isDark(layers: JSONArray): Boolean {
        val seen = ArrayList<Double>()
        val mapper: (Rgba, Role) -> Rgba = { c, role -> if (role == Role.SURFACE && c.a > 0.5) seen += toHsl(c).l; c }
        for (i in 0 until layers.length()) layers.optJSONObject(i)?.let { processLayer(it, mapper) }
        if (seen.isEmpty()) return false
        seen.sort()
        return seen[seen.size / 2] < DARK_MEDIAN_L
    }

    /** Returns the layer with its colours mapped, and whether a non-colour property was changed as well. */
    private fun processLayer(layer: JSONObject, f: (Rgba, Role) -> Rgba): Pair<JSONObject, Boolean> {
        val out = JSONObject(layer.toString())
        val paint = out.optJSONObject("paint")
        var extra = false
        if (paint != null) {
            for ((prop, role) in PAINT_ROLES) {
                if (!paint.has(prop)) continue
                paint.put(prop, value(paint.get(prop), role, f))
            }
            if (out.optString("type") == "fill" && paint.has("fill-pattern")) {
                extra = scaleOpacity(paint, "fill-opacity", PATTERN_OPACITY) || extra
            }
        }
        if (out.optString("type") == "raster") {
            val p = paint ?: JSONObject().also { out.put("paint", it) }
            val cur = p.opt("raster-brightness-max")
            if (cur == null || cur is Number) { p.put("raster-brightness-max", min((cur as? Number)?.toDouble() ?: 1.0, RASTER_BRIGHTNESS_MAX)); extra = true }
        }
        return out to extra
    }

    private fun scaleOpacity(paint: JSONObject, key: String, factor: Double): Boolean {
        val cur = paint.opt(key)
        if (cur != null && cur !is Number) return false          // an expression: not ours to rewrite
        paint.put(key, ((cur as? Number)?.toDouble() ?: 1.0) * factor)
        return true
    }

    // ----------------------------------------------------------------------- values and expressions

    private fun value(v: Any?, role: Role, f: (Rgba, Role) -> Rgba): Any? = when (v) {
        is String -> parseColor(v)?.let { format(f(it, role)) } ?: v
        is JSONArray -> expression(v, role, f)
        is JSONObject -> legacyFunction(v, role, f)
        else -> v
    }

    /** Positions of an expression's arguments that produce its result, i.e. where colours can appear. */
    private fun isOutput(op: String, i: Int, n: Int): Boolean = when (op) {
        "interpolate", "interpolate-hcl", "interpolate-lab" -> i >= 4 && i % 2 == 0
        "step" -> i >= 2 && i % 2 == 0
        "case" -> (i >= 2 && i % 2 == 0 && i < n - 1) || i == n - 1
        "match" -> (i >= 3 && i % 2 == 1 && i < n - 1) || i == n - 1       // not the labels, which are property values
        "coalesce", "to-color" -> i >= 1
        "let" -> (i >= 2 && i % 2 == 0) || i == n - 1                        // not the variable names
        else -> false
    }

    private fun expression(a: JSONArray, role: Role, f: (Rgba, Role) -> Rgba): Any {
        val op = a.optString(0, "")
        val n = a.length()
        if ((op == "rgb" && n == 4) || (op == "rgba" && n == 5)) {
            val c = (1 until n).map { (a.opt(it) as? Number)?.toDouble() }
            if (c.any { it == null }) return a                           // computed channels: not ours to rewrite
            val alpha = if (n == 5) c[3]!! else 1.0
            return format(f(Rgba(c[0]!! / 255, c[1]!! / 255, c[2]!! / 255, alpha), role))   // a colour string is a valid literal
        }
        val out = JSONArray()
        for (i in 0 until n) out.put(if (isOutput(op, i, n)) value(a.opt(i), role, f) else a.opt(i))
        return out
    }

    private fun legacyFunction(o: JSONObject, role: Role, f: (Rgba, Role) -> Rgba): JSONObject {
        val out = JSONObject(o.toString())
        out.optJSONArray("stops")?.let { stops ->
            val ns = JSONArray()
            for (i in 0 until stops.length()) {
                val st = stops.optJSONArray(i)
                ns.put(if (st != null && st.length() >= 2) JSONArray().put(st.opt(0)).put(value(st.opt(1), role, f)) else stops.opt(i))
            }
            out.put("stops", ns)
        }
        if (out.has("default")) out.put("default", value(out.get("default"), role, f))
        return out
    }

    // --------------------------------------------------------------------------------------------- URLs

    /** Makes `sprite`, `glyphs` and the sources' `url` / `tiles` / `data` absolute against [base]. */
    internal fun resolveUrls(style: JSONObject, base: String) {
        fun absolute(u: String): String =
            if (u.contains("://") || u.startsWith("data:")) u
            else try { URL(URL(base), u).toString() } catch (_: Exception) { u }

        when (val sprite = style.opt("sprite")) {
            is String -> style.put("sprite", absolute(sprite))
            is JSONArray -> for (i in 0 until sprite.length()) {
                val o = sprite.optJSONObject(i) ?: continue
                (o.opt("url") as? String)?.let { o.put("url", absolute(it)) }
            }
        }
        (style.opt("glyphs") as? String)?.let { style.put("glyphs", absolute(it)) }
        val sources = style.optJSONObject("sources") ?: return
        for (key in sources.keys().asSequence().toList()) {
            val src = sources.optJSONObject(key) ?: continue
            for (k in listOf("url", "data")) (src.opt(k) as? String)?.let { src.put(k, absolute(it)) }
            val tiles = src.optJSONArray("tiles") ?: continue
            for (i in 0 until tiles.length()) (tiles.opt(i) as? String)?.let { tiles.put(i, absolute(it)) }
        }
    }

    // ------------------------------------------------------------------------------------------ colours

    class Rgba(val r: Double, val g: Double, val b: Double, val a: Double)
    class Hsl(val h: Double, val s: Double, val l: Double)

    fun format(c: Rgba): String {
        fun ch(v: Double) = Math.round(v.coerceIn(0.0, 1.0) * 255).toInt()
        val a = c.a.coerceIn(0.0, 1.0)
        val alpha = if (a >= 0.9995) "1" else String.format(Locale.ROOT, "%.3f", a).trimEnd('0').trimEnd('.').ifEmpty { "0" }
        return "rgba(${ch(c.r)},${ch(c.g)},${ch(c.b)},$alpha)"
    }

    fun toHsl(c: Rgba): Hsl {
        val mx = max(c.r, max(c.g, c.b)); val mn = min(c.r, min(c.g, c.b))
        val l = (mx + mn) / 2
        val d = mx - mn
        if (d < 1e-9) return Hsl(0.0, 0.0, l)
        val s = d / (1 - abs(2 * l - 1))
        val h = when (mx) {
            c.r -> ((c.g - c.b) / d) % 6
            c.g -> (c.b - c.r) / d + 2
            else -> (c.r - c.g) / d + 4
        } * 60
        return Hsl((h + 360) % 360, s.coerceIn(0.0, 1.0), l)
    }

    fun fromHsl(h: Double, s: Double, l: Double, a: Double): Rgba {
        val c = (1 - abs(2 * l - 1)) * s
        val hp = ((h % 360) + 360) % 360 / 60
        val x = c * (1 - abs(hp % 2 - 1))
        val (r1, g1, b1) = when (hp.toInt()) {
            0 -> Triple(c, x, 0.0)
            1 -> Triple(x, c, 0.0)
            2 -> Triple(0.0, c, x)
            3 -> Triple(0.0, x, c)
            4 -> Triple(x, 0.0, c)
            else -> Triple(c, 0.0, x)
        }
        val m = l - c / 2
        return Rgba(r1 + m, g1 + m, b1 + m, a)
    }

    private val NAMED = mapOf(
        "transparent" to Rgba(0.0, 0.0, 0.0, 0.0),
        "white" to rgb(255, 255, 255), "black" to rgb(0, 0, 0),
        "gray" to rgb(128, 128, 128), "grey" to rgb(128, 128, 128),
        "silver" to rgb(192, 192, 192), "lightgray" to rgb(211, 211, 211), "lightgrey" to rgb(211, 211, 211),
        "darkgray" to rgb(169, 169, 169), "darkgrey" to rgb(169, 169, 169), "dimgray" to rgb(105, 105, 105), "dimgrey" to rgb(105, 105, 105),
        "red" to rgb(255, 0, 0), "green" to rgb(0, 128, 0), "blue" to rgb(0, 0, 255), "yellow" to rgb(255, 255, 0),
        "orange" to rgb(255, 165, 0), "purple" to rgb(128, 0, 128), "brown" to rgb(165, 42, 42), "pink" to rgb(255, 192, 203),
        "cyan" to rgb(0, 255, 255), "magenta" to rgb(255, 0, 255), "lime" to rgb(0, 255, 0), "navy" to rgb(0, 0, 128),
        "beige" to rgb(245, 245, 220), "ivory" to rgb(255, 255, 240), "khaki" to rgb(240, 230, 140),
    )

    private fun rgb(r: Int, g: Int, b: Int) = Rgba(r / 255.0, g / 255.0, b / 255.0, 1.0)

    /** CSS colour syntax as the style spec allows it; null for anything else (so non-colour strings stay untouched). */
    fun parseColor(raw: String): Rgba? {
        val s = raw.trim().lowercase(Locale.ROOT)
        if (s.isEmpty()) return null
        if (s[0] == '#') return parseHex(s.substring(1))
        val open = s.indexOf('(')
        if (open > 0 && s.endsWith(")")) {
            val fn = s.substring(0, open).trim()
            val args = s.substring(open + 1, s.length - 1).split(',', ' ', '/').map { it.trim() }.filter { it.isNotEmpty() }
            fun num(t: String, scale: Double): Double? =
                if (t.endsWith("%")) t.dropLast(1).toDoubleOrNull()?.let { it / 100 * scale } else t.removeSuffix("deg").toDoubleOrNull()
            try {
                when (fn) {
                    "rgb", "rgba" -> {
                        if (args.size !in 3..4) return null
                        val c = (0..2).map { num(args[it], 255.0) ?: return null }
                        val a = if (args.size == 4) num(args[3], 1.0) ?: return null else 1.0
                        return Rgba(c[0] / 255, c[1] / 255, c[2] / 255, a.coerceIn(0.0, 1.0))
                    }
                    "hsl", "hsla" -> {
                        if (args.size !in 3..4) return null
                        val h = num(args[0], 360.0) ?: return null
                        val sat = num(args[1], 1.0) ?: return null
                        val lig = num(args[2], 1.0) ?: return null
                        val a = if (args.size == 4) num(args[3], 1.0) ?: return null else 1.0
                        return fromHsl(h, sat.coerceIn(0.0, 1.0), lig.coerceIn(0.0, 1.0), a.coerceIn(0.0, 1.0))
                    }
                }
            } catch (_: NumberFormatException) { return null }
            return null
        }
        return NAMED[s]
    }

    private fun parseHex(h: String): Rgba? {
        if (h.any { Character.digit(it, 16) < 0 }) return null
        fun d(i: Int, n: Int) = h.substring(i, i + n).let { if (n == 1) it + it else it }.toInt(16) / 255.0
        return when (h.length) {
            3 -> Rgba(d(0, 1), d(1, 1), d(2, 1), 1.0)
            4 -> Rgba(d(0, 1), d(1, 1), d(2, 1), d(3, 1))
            6 -> Rgba(d(0, 2), d(2, 2), d(4, 2), 1.0)
            8 -> Rgba(d(0, 2), d(2, 2), d(4, 2), d(6, 2))
            else -> null
        }
    }
}

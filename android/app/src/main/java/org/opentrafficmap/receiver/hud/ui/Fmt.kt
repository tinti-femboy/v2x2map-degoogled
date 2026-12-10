package org.opentrafficmap.receiver.hud.ui

import org.opentrafficmap.receiver.hud.SpeedUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Number formatting for the HUD (locale independent: decimal point, no grouping). */
object Fmt {
    private fun f(fmt: String, vararg a: Any) = String.format(Locale.ROOT, fmt, *a)

    fun speed(mps: Double, unit: SpeedUnit, decimals: Int = 1): String = f("%.${decimals}f", unit.fromMps(mps))

    fun speedInt(mps: Double, unit: SpeedUnit): String = f("%.0f", unit.fromMps(mps))

    /** Metres (feet for mph) as "84 m" / "1.2 km" / "310 ft" / "0.4 mi". */
    fun dist(m: Double, unit: SpeedUnit): String {
        if (unit == SpeedUnit.MPH) {
            val ft = m * 3.28084
            return if (abs(ft) < 1000) f("%.0f ft", ft) else f("%.1f mi", ft / 5280.0)
        }
        return if (abs(m) < 1000) f("%.0f m", m) else f("%.1f km", m / 1000.0)
    }

    fun distShort(m: Double, unit: SpeedUnit): String = dist(m, unit)

    /** Whole seconds, "12 s", or "1:42" from 100 s. */
    fun secs(s: Double): String {
        val v = ceil(s - 1e-6).toInt().coerceAtLeast(0)
        return if (v < 100) "$v s" else f("%d:%02d", v / 60, v % 60)
    }

    /** Just the number for use inside the lamp. */
    fun secsNum(s: Double): String {
        val v = ceil(s - 1e-6).toInt().coerceAtLeast(0)
        return if (v < 100) "$v" else f("%d:%02d", v / 60, v % 60)
    }

    /** 0..360° as "237° SW" (eight points; German uses O for east). */
    fun compass(deg: Double, german: Boolean): String {
        val d = ((deg % 360.0) + 360.0) % 360.0
        val names = if (german) arrayOf("N", "NO", "O", "SO", "S", "SW", "W", "NW") else arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return f("%d° %s", Math.round(d).toInt() % 360, names[((d + 22.5) / 45.0).toInt() % 8])
    }

    fun signed(v: Double, decimals: Int = 1): String = f("%+.${decimals}f", v)

    fun clock(totalS: Double): String {
        val t = totalS.roundToInt().coerceAtLeast(0)
        val h = t / 3600
        val m = (t % 3600) / 60
        val s = t % 60
        return if (h > 0) f("%d:%02d:%02d", h, m, s) else f("%d:%02d", m, s)
    }

    fun km(m: Double, unit: SpeedUnit): String =
        if (unit == SpeedUnit.MPH) f("%.2f mi", m / 1609.344) else f("%.2f km", m / 1000.0)

    /** Round [v] up to a "nice" axis maximum. */
    fun niceCeil(v: Double, step: Double): Double = ceil(v / step) * step

    fun lerp(a: Double, b: Double, t: Double) = a + (b - a) * t
    fun floorTo(v: Double, step: Double) = floor(v / step) * step
}

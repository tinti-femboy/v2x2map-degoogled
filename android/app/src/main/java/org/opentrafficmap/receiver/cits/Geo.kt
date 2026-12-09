package org.opentrafficmap.receiver.cits

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt

/** Small-area geodesy: equirectangular projection around a reference point (good to cm within a few km). */
object Geo {
    fun mPerDegLat(latDeg: Double): Double {
        val phi = latDeg * PI / 180.0
        return 111132.92 - 559.82 * cos(2 * phi) + 1.175 * cos(4 * phi)
    }

    fun mPerDegLon(latDeg: Double): Double {
        val phi = latDeg * PI / 180.0
        return 111412.84 * cos(phi) - 93.5 * cos(3 * phi) + 0.118 * cos(5 * phi)
    }

    /** East offset in metres of [lon] from [refLon] at latitude [refLat]. */
    fun east(refLat: Double, refLon: Double, lon: Double) = (lon - refLon) * mPerDegLon(refLat)

    /** North offset in metres of [lat] from [refLat]. */
    fun north(refLat: Double, lat: Double) = (lat - refLat) * mPerDegLat(refLat)

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val midLat = (lat1 + lat2) / 2
        return hypot((lon2 - lon1) * mPerDegLon(midLat), (lat2 - lat1) * mPerDegLat(midLat))
    }

    /** Compass bearing (degrees clockwise from north) from point 1 to point 2. */
    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val midLat = (lat1 + lat2) / 2
        return compass((lon2 - lon1) * mPerDegLon(midLat), (lat2 - lat1) * mPerDegLat(midLat))
    }

    /** Compass bearing of the vector (east, north). */
    fun compass(dx: Double, dy: Double): Double {
        val d = atan2(dx, dy) * 180.0 / PI
        return if (d < 0) d + 360.0 else d
    }

    /** Signed smallest difference `a - b` in degrees, in (-180, 180]. */
    fun angleDiff(a: Double, b: Double): Double {
        var d = (a - b) % 360.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return d
    }
}

/** Open polyline in local metres (x east, y north) with arclength helpers. */
class Polyline(val xs: DoubleArray, val ys: DoubleArray) {
    val size: Int get() = xs.size
    private val cum = DoubleArray(xs.size)
    val length: Double

    init {
        for (i in 1 until xs.size) cum[i] = cum[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
        length = if (xs.isEmpty()) 0.0 else cum[xs.size - 1]
    }

    fun reversed() = Polyline(xs.reversedArray(), ys.reversedArray())

    /** Arclength of node [i] from the first node. */
    fun arcAt(i: Int): Double = cum[i]

    /** Compass heading of segment [i] (from node i to node i+1). */
    fun headingOfSegment(i: Int): Double = Geo.compass(xs[i + 1] - xs[i], ys[i + 1] - ys[i])

    fun startHeading(): Double = if (size < 2) 0.0 else headingOfSegment(0)
    fun endHeading(): Double = if (size < 2) 0.0 else headingOfSegment(size - 2)

    /** Result of [project]. [s] is the arclength of the foot point from the first node (negative / > length inside an extension). */
    class Projection(val s: Double, val lateralRight: Double, val headingDeg: Double, val dist: Double)

    /**
     * Foot point of (px, py) on the polyline. The first/last segment may be virtually extended by
     * [extendStart]/[extendEnd] metres so that points beyond the explicit nodes still project.
     */
    fun project(px: Double, py: Double, extendStart: Double = 0.0, extendEnd: Double = 0.0): Projection? {
        if (size < 2) return null
        var best: Projection? = null
        for (i in 0 until size - 1) {
            val ax = xs[i]; val ay = ys[i]
            val dx = xs[i + 1] - ax; val dy = ys[i + 1] - ay
            val len2 = dx * dx + dy * dy
            if (len2 < 1e-9) continue
            val len = sqrt(len2)
            var t = ((px - ax) * dx + (py - ay) * dy) / len2
            val lo = if (i == 0) -extendStart / len else 0.0
            val hi = if (i == size - 2) 1.0 + extendEnd / len else 1.0
            t = t.coerceIn(lo, hi)
            val fx = ax + t * dx; val fy = ay + t * dy
            val dist = hypot(px - fx, py - fy)
            if (best == null || dist < best.dist) {
                val cross = dx * (py - ay) - dy * (px - ax)       // > 0: point is left of the direction of travel
                best = Projection(cum[i] + t * len, -cross / len, Geo.compass(dx, dy), dist)
            }
        }
        return best
    }

    /** Point at arclength [s] (clamped to the polyline); returns (x, y). */
    fun pointAt(s: Double): DoubleArray {
        if (size == 0) return doubleArrayOf(0.0, 0.0)
        if (s <= 0.0 || size == 1) return doubleArrayOf(xs[0], ys[0])
        if (s >= length) return doubleArrayOf(xs[size - 1], ys[size - 1])
        var i = 1
        while (i < size - 1 && cum[i] < s) i++
        val seg = cum[i] - cum[i - 1]
        val t = if (seg < 1e-9) 0.0 else (s - cum[i - 1]) / seg
        return doubleArrayOf(xs[i - 1] + t * (xs[i] - xs[i - 1]), ys[i - 1] + t * (ys[i] - ys[i - 1]))
    }
}

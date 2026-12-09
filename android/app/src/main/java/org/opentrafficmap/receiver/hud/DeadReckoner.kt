package org.opentrafficmap.receiver.hud

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Where the rider is, how fast and which way, at one instant between two GPS fixes. */
class Motion(
    val lat: Double,
    val lon: Double,
    /** Offset from the last fix position, metres east / north. */
    val eastM: Double,
    val northM: Double,
    val speedMps: Double,
    val courseDeg: Double?,
    /** Acceleration along the direction of travel, m/s². */
    val accelMps2: Double,
    /** Path length since the last fix, metres. */
    val travelledM: Double,
    /** True when the phone's motion sensors contributed; false for plain constant-velocity extrapolation. */
    val fused: Boolean,
)

/**
 * Fills the second between two GPS fixes (a phone delivers one a second) with the phone's motion sensors.
 *
 * Every fix anchors position, Doppler speed and course. Between fixes the world-frame horizontal acceleration
 * (linear acceleration rotated into east/north by the rotation-vector sensor) is projected on the direction of
 * travel and integrated to a speed and a distance, while the yaw rate about the vertical axis (gyroscope, also
 * in the world frame, so it does not matter how the phone is mounted) turns the course through bends.
 *
 * Accelerometers drift and phones sit in loose mounts, so the sensors are never trusted blindly:
 *  - at each fix the speed change the sensors predicted over the last second is compared with the change the
 *    GPS measured; the persistent part is learned as a **bias** and subtracted,
 *  - the remaining disagreement feeds a **trust** factor in 0..1 that scales the integrated acceleration. A
 *    wrongly oriented phone (trust → 0) degrades to plain GPS with constant-velocity extrapolation,
 *  - integration never runs further than [MAX_HORIZON_S] past a fix and never strays more than
 *    [MAX_SPEED_DEV] m/s from the anchor speed,
 *  - when a new fix disagrees with what was just shown, the difference is faded out over [SMOOTH_TAU_S]
 *    instead of being shown as a jump.
 *
 * All times are milliseconds on one clock (the engine uses wall-clock time of *measurement*, so a fix that
 * took 300 ms to arrive is still anchored 300 ms in the past and the samples since are re-integrated).
 * Pure Kotlin so it is covered by JVM unit tests; thread-safe because sensors call in from their own thread.
 */
class DeadReckoner {

    companion object {
        /** No integration beyond this long after a fix (GPS is then considered lost anyway). */
        const val MAX_HORIZON_S = 3.0
        /** How much sensor history to keep, seconds. */
        const val KEEP_S = 6.0
        /** A longer silence between samples is not integrated across. */
        const val MAX_GAP_S = 0.25
        /** The integrated speed never moves further than this from the last Doppler speed, m/s. */
        const val MAX_SPEED_DEV = 4.0
        /** Accelerations smaller than this (after bias) are sensor noise, m/s². */
        const val DEADBAND = 0.06
        /** The sensors count as running while their newest sample is younger than this, ms. */
        const val ALIVE_MS = 500L
        /** Below this trust the sensors are ignored. */
        const val MIN_TRUST = 0.15
        /** Time constant with which a correction jump fades out, seconds. */
        const val SMOOTH_TAU_S = 0.7
        /** A jump larger than this is a real relocation, shown at once, metres. */
        const val MAX_SMOOTH_M = 30.0
        private const val M_PER_DEG = 111_320.0
        private const val G_LIMIT = 4.0
        /** GPS acceleration below which an interval counts as steady (bias can be read off), m/s². */
        private const val STEADY_A = 0.35
        private const val MAX_BIAS = 1.0
    }

    /** Master switch (setting). When false the estimate is plain constant-velocity extrapolation. */
    @Volatile var enabled: Boolean = true

    private class Anchor(val t: Long, val lat: Double, val lon: Double, val v: Double, val courseDeg: Double?)

    // t [ms], aEast, aNorth, yaw rate about up [rad/s]
    private val samples = ArrayDeque<DoubleArray>()
    private var anchor: Anchor? = null

    /** Learned along-track bias of the accelerometer path, m/s². */
    var bias: Double = 0.0; private set
    /** 0..1: how far the sensors have recently agreed with GPS. */
    var trust: Double = 0.6; private set

    // what was shown last, to fade out corrections
    private var shownT = Long.MIN_VALUE
    private var shownLat = 0.0
    private var shownLon = 0.0
    private var shownV = 0.0
    private var shownCourse: Double? = null
    private var jumpE = 0.0
    private var jumpN = 0.0
    private var jumpV = 0.0
    private var jumpC = 0.0
    private var jumpT = 0L

    private class Run {
        var v = 0.0
        var c: Double? = null          // course, radians clockwise from north
        var e = 0.0
        var n = 0.0
        var s = 0.0
        var a = 0.0
        var dvRaw = 0.0                // ∫ along-track acceleration, no bias, no trust: for calibration
        var used = 0                   // samples integrated
    }

    @Synchronized
    fun reset() {
        samples.clear(); anchor = null; bias = 0.0; trust = 0.6
        shownT = Long.MIN_VALUE; jumpE = 0.0; jumpN = 0.0; jumpV = 0.0; jumpC = 0.0
    }

    /** One motion sample: horizontal acceleration in the world frame and yaw rate about the vertical (CCW +). */
    @Synchronized
    fun onSample(tMs: Long, aEast: Double, aNorth: Double, yawRateUp: Double) {
        val last = samples.lastOrNull()
        if (last != null && tMs <= last[0].toLong()) return
        samples.addLast(doubleArrayOf(tMs.toDouble(), aEast, aNorth, yawRateUp))
        val cut = tMs - (KEEP_S * 1000).toLong()
        while (samples.isNotEmpty() && samples.first()[0] < cut) samples.removeFirst()
    }

    /** A GPS fix; [tMs] is when it was measured, not when it arrived. */
    @Synchronized
    fun onFix(tMs: Long, lat: Double, lon: Double, speedMps: Double, courseDeg: Double?) {
        val prev = anchor
        if (prev != null && tMs <= prev.t) return
        if (prev != null) calibrate(prev, tMs, speedMps)

        val next = Anchor(tMs, lat, lon, max(0.0, speedMps), courseDeg)
        // fade the difference between what was just shown and what the new anchor says about the same instant
        val st = shownT
        anchor = next
        if (st != Long.MIN_VALUE && st >= tMs) {
            val raw = estimateRaw(next, st)
            val dE = (shownLon - raw.lon) * M_PER_DEG * cos(Math.toRadians(raw.lat))
            val dN = (shownLat - raw.lat) * M_PER_DEG
            if (abs(dE) + abs(dN) <= MAX_SMOOTH_M) {
                jumpE = dE; jumpN = dN; jumpV = shownV - raw.speedMps
                val sc = shownCourse; val rc = raw.courseDeg
                jumpC = if (sc != null && rc != null) angleDiff(sc, rc) else 0.0
                jumpT = st
            } else clearJump()
        } else clearJump()
    }

    /** Best estimate of the rider's motion at [nowMs], or null before the first fix. */
    @Synchronized
    fun estimate(nowMs: Long): Motion? {
        val a = anchor ?: return null
        val raw = estimateRaw(a, nowMs)
        var e = raw.eastM; var n = raw.northM; var v = raw.speedMps; var c = raw.courseDeg
        val age = (nowMs - jumpT) / 1000.0
        if ((jumpE != 0.0 || jumpN != 0.0 || jumpV != 0.0 || jumpC != 0.0) && age >= 0.0) {
            val f = exp(-age / SMOOTH_TAU_S)
            if (f < 0.01) clearJump() else {
                e += jumpE * f; n += jumpN * f; v = max(0.0, v + jumpV * f)
                if (c != null) c = norm360(c + jumpC * f)
            }
        }
        val lat = a.lat + n / M_PER_DEG
        val lon = a.lon + e / (M_PER_DEG * cos(Math.toRadians(a.lat)))
        shownT = nowMs; shownLat = lat; shownLon = lon; shownV = v; shownCourse = c
        return Motion(lat, lon, e, n, v, c, raw.accelMps2, raw.travelledM, raw.fused)
    }

    // ------------------------------------------------------------------------------- internals

    private fun clearJump() { jumpE = 0.0; jumpN = 0.0; jumpV = 0.0; jumpC = 0.0 }

    private fun useImu(): Boolean = enabled && trust >= MIN_TRUST

    private fun estimateRaw(a: Anchor, nowMs: Long): Motion {
        val imu = useImu()
        val r = run(a, nowMs, bias, if (imu) trust else 0.0, imu)
        val c = r.c?.let { norm360(Math.toDegrees(it)) }
        val lat = a.lat + r.n / M_PER_DEG
        val lon = a.lon + r.e / (M_PER_DEG * cos(Math.toRadians(a.lat)))
        // "fused" = the sensors are alive and trusted (a fix that just arrived has no samples after it yet)
        val alive = samples.lastOrNull()?.let { nowMs - it[0].toLong() <= ALIVE_MS } == true
        return Motion(lat, lon, r.e, r.n, r.v, c ?: a.courseDeg, r.a, r.s, imu && alive && r.c != null)
    }

    /**
     * Integrate from the anchor to [untilMs]. With [useSamples] false (or no samples) this is constant-velocity
     * extrapolation along the anchor course, which is what the HUD did before the sensors were used.
     */
    private fun run(a: Anchor, untilMs: Long, bias: Double, trust: Double, useSamples: Boolean): Run {
        val r = Run()
        r.v = a.v
        r.c = a.courseDeg?.let { Math.toRadians(it) }
        val limit = min(untilMs, a.t + (MAX_HORIZON_S * 1000).toLong())
        var t = a.t
        if (useSamples && r.c != null) {
            for (sm in samples) {
                val ts = sm[0].toLong()
                if (ts <= a.t) continue
                if (ts > limit) break
                val dt = min((ts - t) / 1000.0, MAX_GAP_S)
                step(a, r, dt, sm, bias, trust)
                t = ts
            }
        }
        // from the last sample (or the anchor) to the end: constant velocity
        val tail = (limit - t) / 1000.0
        if (tail > 0.0) {
            val cm = r.c
            if (cm != null) { r.e += r.v * sin(cm) * tail; r.n += r.v * cos(cm) * tail }
            r.s += r.v * tail
        }
        return r
    }

    private fun step(a: Anchor, r: Run, dt: Double, sm: DoubleArray, bias: Double, trust: Double) {
        if (dt <= 0.0) return
        val c = r.c ?: return
        val along = sm[1] * sin(c) + sm[2] * cos(c)
        r.dvRaw += along * dt
        var acc = (along - bias) * trust
        if (abs(acc) < DEADBAND) acc = 0.0
        acc = acc.coerceIn(-G_LIMIT, G_LIMIT)
        val vNew = (r.v + acc * dt).coerceIn(max(0.0, a.v - MAX_SPEED_DEV), a.v + MAX_SPEED_DEV)
        val vm = (r.v + vNew) / 2.0
        // turn only while moving: a phone being jostled at a standstill must not swing the heading around
        val cNew = if (vm > 0.5) c - sm[3] * dt else c
        val cm = (c + cNew) / 2.0
        r.e += vm * sin(cm) * dt
        r.n += vm * cos(cm) * dt
        r.s += vm * dt
        r.v = vNew; r.c = cNew; r.a = acc
        r.used++
    }

    /**
     * Compare the speed change the sensors predicted since [prev] with the one GPS measured, and adapt.
     *  - Over an interval GPS calls steady, whatever the sensors report is bias: learn it.
     *  - The disagreement left after that is the evidence for or against the sensors. It counts for most while
     *    the rider is really accelerating (a sensor that reads nothing, the wrong way round or sideways cannot
     *    hide then); trust falls quickly and recovers slowly, so a bad mounting switches the sensors off.
     */
    private fun calibrate(prev: Anchor, tMs: Long, vNew: Double) {
        val dt = (tMs - prev.t) / 1000.0
        if (dt < 0.4 || dt > 2.5) return
        if (prev.courseDeg == null || prev.v < 1.0 || vNew < 1.0) return        // standing: nothing to learn from
        val r = run(prev, tMs, 0.0, 1.0, true)
        if (r.used < 5) return
        val aImu = r.dvRaw / dt
        val aGps = (vNew - prev.v) / dt
        val diff = aImu - aGps
        val steady = abs(aGps) < STEADY_A
        if (steady && abs(diff) < MAX_BIAS) bias = (bias + 0.25 * (diff - bias)).coerceIn(-MAX_BIAS, MAX_BIAS)
        val resid = abs(diff - bias)
        val agree = exp(-(resid / 0.5) * (resid / 0.5))
        val informative = !steady || resid >= 0.35
        val alpha = if (agree < trust) 0.5 else if (informative) 0.3 else 0.05
        trust = (trust + alpha * (agree - trust)).coerceIn(0.0, 1.0)
    }

    private fun angleDiff(to: Double, from: Double): Double {
        var d = (to - from) % 360.0
        if (d > 180) d -= 360.0 else if (d < -180) d += 360.0
        return d
    }

    private fun norm360(d: Double): Double = ((d % 360.0) + 360.0) % 360.0

}

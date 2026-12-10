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
    /** Acceleration along the direction of travel, m/s², smoothed over about a quarter second. */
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
 *    phone that moves about in a hand or bag (trust → 0) degrades to plain GPS with constant-velocity
 *    extrapolation. Agreement is judged relative to how hard the vehicle accelerates, so a car that pulls
 *    8 m/s² is not distrusted for a 10 % scale error that would matter on a bicycle,
 *  - the phone's **yaw** is aligned with GPS: a rotation-vector sensor in a car (steel body, motors, magnets)
 *    or a different magnetic declination can point the sensor frame tens of degrees off. Whenever GPS reports
 *    a clear acceleration, braking or bend, the direction in which the sensors saw it is compared with the one
 *    GPS saw, and the difference is learned as a correction. This is checked out-of-sample: the correction
 *    learned so far has to predict the *next* interval, otherwise trust falls,
 *  - integration never runs further than [MAX_HORIZON_S] past a fix and never strays more than
 *    [MAX_SPEED_DEV] m/s from the anchor speed (sized for a performance car: well over 1 g),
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
        const val MAX_SPEED_DEV = 20.0
        /** Accelerations smaller than this (after bias) are sensor noise, m/s². */
        const val DEADBAND = 0.06
        /** The sensors count as running while their newest sample is younger than this, ms. */
        const val ALIVE_MS = 500L
        /** Below this trust the sensors are switched off... */
        const val MIN_TRUST = 0.2
        /** ...and back on only once trust has recovered to this (hysteresis, so the readout does not flap). */
        const val ON_TRUST = 0.4
        /** Time constant of the acceleration the display may extrapolate with, seconds. */
        private const val ACC_SMOOTH_S = 0.25
        /** Time constant with which a correction jump fades out, seconds. */
        const val SMOOTH_TAU_S = 0.7
        /** A jump larger than this is a real relocation, shown at once, metres. */
        const val MAX_SMOOTH_M = 30.0
        private const val M_PER_DEG = 111_320.0
        /** Acceleration the integrator accepts, m/s² (a performance EV launches at roughly 1 g). */
        private const val G_LIMIT = 15.0
        /** From this trust on the sensors are applied in full; between [MIN_TRUST] and this, scaled down. */
        private const val FULL_TRUST = 0.55
        /** Misalignment between the yaw offset a single interval shows and the one learned so far that still counts as agreement, radians. */
        private const val ALIGN_TOL = 0.5
        /** Disagreement tolerated at rest and per m/s² of GPS acceleration, m/s². */
        private const val TOL_BASE = 0.5
        private const val TOL_REL = 0.2
        /** GPS acceleration (vector) needed to learn the yaw correction from an interval, m/s². */
        private const val ALIGN_MIN_A = 0.8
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
    var trust: Double = 0.55; private set
    private var imuOn = true

    // yaw correction between the sensor frame and true east/north, as a running average of unit vectors
    private var zE = 0.0
    private var zN = 0.0
    /** Learned rotation of the sensor frame to east/north, degrees (0 until GPS has shown an acceleration). */
    val yawCorrectionDeg: Double get() = Math.toDegrees(phi())
    private fun phi(): Double = if (zE == 0.0 && zN == 0.0) 0.0 else kotlin.math.atan2(zN, zE)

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
        var aSm = 0.0                  // applied acceleration, smoothed
        // raw sensor-frame sums over the integrated samples, for the yaw alignment
        var rawE = 0.0; var rawN = 0.0; var rawW = 0.0; var rawDt = 0.0
    }

    @Synchronized
    fun reset() {
        samples.clear(); anchor = null; bias = 0.0; trust = 0.55; imuOn = true; zE = 0.0; zN = 0.0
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
        if (prev != null) calibrate(prev, tMs, speedMps, courseDeg)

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

    private fun useImu(): Boolean = enabled && imuOn

    /** Weight of the sensors: none at [MIN_TRUST], full from [FULL_TRUST]. */
    private fun scaleOf(t: Double): Double = ((t - MIN_TRUST) / (FULL_TRUST - MIN_TRUST)).coerceIn(0.0, 1.0)

    private fun estimateRaw(a: Anchor, nowMs: Long): Motion {
        val imu = useImu()
        val r = run(a, nowMs, bias, if (imu) scaleOf(trust) else 0.0, imu)
        val c = r.c?.let { norm360(Math.toDegrees(it)) }
        val lat = a.lat + r.n / M_PER_DEG
        val lon = a.lon + r.e / (M_PER_DEG * cos(Math.toRadians(a.lat)))
        // "fused" = the sensors are alive and trusted (a fix that just arrived has no samples after it yet)
        val alive = samples.lastOrNull()?.let { nowMs - it[0].toLong() <= ALIVE_MS } == true
        return Motion(lat, lon, r.e, r.n, r.v, c ?: a.courseDeg, r.aSm, r.s, imu && alive && r.c != null)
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
        if (useSamples) {
            val ph = phi()
            val cp = cos(ph); val sp = sin(ph)
            for (sm in samples) {
                val ts = sm[0].toLong()
                if (ts <= a.t) continue
                if (ts > limit) break
                val dt = min((ts - t) / 1000.0, MAX_GAP_S)
                step(a, r, dt, sm, bias, trust, cp, sp)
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

    private fun step(a: Anchor, r: Run, dt: Double, sm: DoubleArray, bias: Double, trust: Double, cp: Double, sp: Double) {
        if (dt <= 0.0) return
        r.rawE += sm[1] * dt; r.rawN += sm[2] * dt; r.rawW += sm[3] * dt; r.rawDt += dt
        r.used++
        val c = r.c ?: return
        // sensor frame -> east/north by the learned yaw correction
        val aE = sm[1] * cp - sm[2] * sp
        val aN = sm[1] * sp + sm[2] * cp
        val along = aE * sin(c) + aN * cos(c)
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
        r.aSm += (acc - r.aSm) * (dt / (ACC_SMOOTH_S + dt))
    }

    /**
     * Compare what the sensors predicted since [prev] with what GPS measured, and adapt.
     *  - Over an interval GPS calls steady, whatever the sensors report is bias: learn it.
     *  - The disagreement left after that is the evidence for or against the sensors. It counts for most while
     *    the vehicle is really accelerating (a sensor that reads nothing, the wrong way round or sideways
     *    cannot hide then) and is judged relative to that acceleration; trust falls quickly and recovers
     *    slowly, so a bad mounting switches the sensors off.
     *  - When GPS shows a clear acceleration, braking or bend, the *direction* the sensors saw it in is compared
     *    with GPS's and the difference is folded into the yaw correction. The check above uses the correction
     *    as it was before this interval, so it is out-of-sample evidence.
     */
    private fun calibrate(prev: Anchor, tMs: Long, vNew: Double, courseNew: Double?) {
        val dt = (tMs - prev.t) / 1000.0
        if (dt < 0.4 || dt > 2.5) return
        if (vNew < 1.0) return                                                    // standing: nothing to learn from
        val r = run(prev, tMs, 0.0, 1.0, true)
        if (r.used < 5 || r.rawDt < 0.7 * dt) return                              // sensors stalled

        val aGps = (vNew - prev.v) / dt
        val movingAtStart = prev.v >= 1.0 && prev.courseDeg != null

        // what GPS saw, as a vector (along the course plus the bend's centripetal part), against the mean the
        // sensors saw in their own frame: the difference of their directions is the yaw offset of this interval
        val cStart = (if (movingAtStart) prev.courseDeg else courseNew)
        var phiM = Double.NaN
        var tMag = 0.0
        if (cStart != null) {
            val mE = r.rawE / r.rawDt; val mN = r.rawN / r.rawDt
            val w = r.rawW / r.rawDt                                              // yaw rate, CCW +
            val cMid = Math.toRadians(cStart) - 0.5 * w * dt
            val aLat = (prev.v + vNew) / 2.0 * -w                                 // to the right when turning clockwise
            val tE = aGps * sin(cMid) + aLat * cos(cMid)
            val tN = aGps * cos(cMid) - aLat * sin(cMid)
            tMag = kotlin.math.hypot(tE, tN)
            val aMag = kotlin.math.hypot(mE, mN)
            if (tMag >= ALIGN_MIN_A && aMag >= 0.4 && aMag / tMag in 0.4..2.5) phiM = kotlin.math.atan2(tN, tE) - kotlin.math.atan2(mN, mE)
        }

        if (movingAtStart) {
            val aImu = r.dvRaw / dt
            val diff = aImu - aGps
            val steady = abs(aGps) < STEADY_A
            if (steady && abs(diff) < MAX_BIAS) bias = (bias + 0.25 * (diff - bias)).coerceIn(-MAX_BIAS, MAX_BIAS)
            val resid = abs(diff - bias)
            val tol = TOL_BASE + TOL_REL * abs(aGps)
            var agree = exp(-(resid / tol) * (resid / tol))
            // a clear acceleration or bend also shows the *direction* of the sensors' frame: random garbage and a
            // swinging phone cannot reproduce the yaw offset learned so far, whatever their along-track part is
            if (!phiM.isNaN() && !(zE == 0.0 && zN == 0.0)) {
                val d = angleDiffRad(phiM, phi())
                agree = min(agree, exp(-(d / ALIGN_TOL) * (d / ALIGN_TOL)))
            }
            val informative = !steady || resid >= 0.35
            val alpha = if (agree < trust) 0.5 else if (informative) 0.3 else 0.02
            trust = (trust + alpha * (agree - trust)).coerceIn(0.0, 1.0)
            if (trust < MIN_TRUST) imuOn = false else if (trust >= ON_TRUST) imuOn = true
        }

        if (!phiM.isNaN()) {
            val wt = min(tMag, 6.0)
            val ux = cos(phiM) * wt; val uy = sin(phiM) * wt
            if (zE == 0.0 && zN == 0.0) { zE = ux; zN = uy } else { zE += 0.35 * (ux - zE); zN += 0.35 * (uy - zN) }
        }
    }

    private fun angleDiffRad(a: Double, b: Double): Double {
        var d = (a - b) % (2 * Math.PI)
        if (d > Math.PI) d -= 2 * Math.PI else if (d < -Math.PI) d += 2 * Math.PI
        return abs(d)
    }

    private fun angleDiff(to: Double, from: Double): Double {
        var d = (to - from) % 360.0
        if (d > 180) d -= 360.0 else if (d < -180) d += 360.0
        return d
    }

    private fun norm360(d: Double): Double = ((d % 360.0) + 360.0) % 360.0

}

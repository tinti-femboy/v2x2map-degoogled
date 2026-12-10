package org.opentrafficmap.receiver.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Drives [DeadReckoner] with a simulated ride: a true trajectory, 1 Hz GPS with latency and noise, and a
 * 50 Hz motion sensor with bias and noise. The estimate is read at 10 Hz like the HUD does and compared with
 * the truth and with what the HUD had before (last Doppler speed, constant velocity).
 */
class DeadReckonerTest {

    private val lat0 = 52.0
    private val lon0 = 13.0
    private val mLat = 111_320.0
    private val mLon = 111_320.0 * cos(Math.toRadians(lat0))

    /** Truth: north-bound, speed v(t) = v0 + a·t (a may be a function), optionally turning. */
    private class Truth(val v0: Double, val accel: (Double) -> Double, val yawRate: (Double) -> Double, val course0: Double = 0.0) {
        // integrate on a fine grid once
        val dt = 0.005
        val n = 40_000
        val v = DoubleArray(n); val c = DoubleArray(n); val e = DoubleArray(n); val nn = DoubleArray(n)
        init {
            var vv = v0; var cc = Math.toRadians(course0); var ee = 0.0; var no = 0.0
            for (i in 0 until n) {
                val t = i * dt
                v[i] = vv; c[i] = cc; e[i] = ee; nn[i] = no
                val a = accel(t); val w = yawRate(t)             // w: CCW +
                val vN = max(0.0, vv + a * dt)
                val cN = cc - w * dt
                val vm = (vv + vN) / 2; val cm = (cc + cN) / 2
                ee += vm * sin(cm) * dt; no += vm * cos(cm) * dt
                vv = vN; cc = cN
            }
        }
        fun at(t: Double) = (t / dt).toInt().coerceIn(0, n - 1)
        fun speed(t: Double) = v[at(t)]
        fun course(t: Double) = Math.toDegrees(c[at(t)])
        fun east(t: Double) = e[at(t)]
        fun north(t: Double) = nn[at(t)]
        /** World-frame acceleration an ideal sensor would see: along-track plus centripetal. */
        fun worldAccel(t: Double): DoubleArray {
            val i = at(t); val cc = c[i]
            val along = accel(t); val lateral = v[i] * -yawRate(t)      // to the right of travel when turning clockwise
            val fe = sin(cc); val fn = cos(cc)
            val re = cos(cc); val rn = -sin(cc)
            return doubleArrayOf(along * fe + lateral * re, along * fn + lateral * rn)
        }
    }

    private class Result(val speedErr: Double, val holdSpeedErr: Double, val posErr: Double, val cvPosErr: Double,
                         val courseErr: Double, val holdCourseErr: Double, val dr: DeadReckoner, val fusedShare: Double,
                         /** RMS speed error of the estimate, and of holding the last fix, over the ticks where the sensors were used. */
                         val fusedTickErr: Double, val fusedTickHoldErr: Double)

    /**
     * @param imu maps the ideal world acceleration to what the sensor reports (bias, noise, mounting error)
     * @param warmupS errors are only scored after this time
     */
    private fun simulate(
        truth: Truth, seconds: Double = 40.0, warmupS: Double = 12.0, gpsLatencyS: Double = 0.25,
        gpsSpeedNoise: Double = 0.05, imu: (Random, DoubleArray) -> DoubleArray, enabled: Boolean = true, seed: Long = 7,
    ): Result {
        val rnd = Random(seed)
        val dr = DeadReckoner().also { it.enabled = enabled }
        val gpsEveryMs = 1000L
        val sensorEveryMs = 20L
        val tickEveryMs = 100L
        var sS = 0.0; var sH = 0.0; var pS = 0.0; var pC = 0.0; var cS = 0.0; var cH = 0.0; var k = 0
        var fusedN = 0; var fE = 0.0; var fH = 0.0
        var lastFixT = -1L; var lastFixSpeed = 0.0; var lastFixCourse = 0.0
        val pending = ArrayList<LongArray>()               // fixes in flight: [measuredAt, arriveAt]
        var t = 0L
        val end = (seconds * 1000).toLong()
        while (t <= end) {
            // fixes measured at whole seconds arrive after the latency
            if (t % gpsEveryMs == 0L) pending.add(longArrayOf(t, t + (gpsLatencyS * 1000).toLong()))
            val it = pending.iterator()
            while (it.hasNext()) {
                val f = it.next()
                if (f[1] <= t) {
                    val ts = f[0] / 1000.0
                    val sp = max(0.0, truth.speed(ts) + rnd.nextGaussian() * gpsSpeedNoise)
                    dr.onFix(f[0], lat0 + truth.north(ts) / mLat, lon0 + truth.east(ts) / mLon, sp, ((truth.course(ts) % 360) + 360) % 360)
                    lastFixT = f[0]; lastFixSpeed = sp; lastFixCourse = ((truth.course(ts) % 360) + 360) % 360
                    it.remove()
                }
            }
            if (t % sensorEveryMs == 0L) {
                val ts = t / 1000.0
                val w = imu(rnd, truth.worldAccel(ts))
                dr.onSample(t, w[0], w[1], -truth.yawRate(ts) * -1.0 + rnd.nextGaussian() * 0.005)
            }
            if (t % tickEveryMs == 0L && lastFixT >= 0 && t / 1000.0 >= warmupS) {
                val ts = t / 1000.0
                val m = dr.estimate(t)!!
                if (m.fused) { fusedN++; fE += sq(m.speedMps - truth.speed(ts)); fH += sq(lastFixSpeed - truth.speed(ts)) }
                sS += sq(m.speedMps - truth.speed(ts))
                sH += sq(lastFixSpeed - truth.speed(ts))
                val ex = (m.lon - lon0) * mLon - truth.east(ts); val ey = (m.lat - lat0) * mLat - truth.north(ts)
                pS += ex * ex + ey * ey
                // constant velocity from the last fix, as before
                val fts = lastFixT / 1000.0
                val cvE = truth.east(fts) + lastFixSpeed * sin(Math.toRadians(lastFixCourse)) * (ts - fts)
                val cvN = truth.north(fts) + lastFixSpeed * cos(Math.toRadians(lastFixCourse)) * (ts - fts)
                pC += sq(cvE - truth.east(ts)) + sq(cvN - truth.north(ts))
                cS += sq(angle(m.courseDeg!!, truth.course(ts)))
                cH += sq(angle(lastFixCourse, truth.course(ts)))
                k++
            }
            t += 10
        }
        return Result(sqrt(sS / k), sqrt(sH / k), sqrt(pS / k), sqrt(pC / k), sqrt(cS / k), sqrt(cH / k), dr, fusedN.toDouble() / k,
            if (fusedN > 0) sqrt(fE / fusedN) else 0.0, if (fusedN > 0) sqrt(fH / fusedN) else 0.0)
    }

    private fun sq(x: Double) = x * x
    private fun angle(a: Double, b: Double): Double { var d = (a - b) % 360; if (d > 180) d -= 360; if (d < -180) d += 360; return d }

    /** A sensor with noise and constant bias along north (the direction of travel). */
    private fun sensor(bias: Double, noise: Double): (Random, DoubleArray) -> DoubleArray = { r, a ->
        doubleArrayOf(a[0] + r.nextGaussian() * noise, a[1] + bias + r.nextGaussian() * noise)
    }

    /** Rider that keeps changing speed: sprints, coasts and brakes. */
    private fun stopAndGo() = Truth(5.0, { t -> 1.2 * sin(t * 0.9) + 0.3 * sin(t * 2.3) }, { 0.0 })

    @Test fun fusionBeatsHoldingTheLastFix() {
        val r = simulate(stopAndGo(), imu = sensor(0.15, 0.4))
        println("speed RMS: fused %.3f vs hold %.3f; position RMS fused %.2f vs const-velocity %.2f m; fused %.0f%%"
            .format(r.speedErr, r.holdSpeedErr, r.posErr, r.cvPosErr, r.fusedShare * 100))
        assertTrue("speed error ${r.speedErr} vs ${r.holdSpeedErr}", r.speedErr < r.holdSpeedErr * 0.5)
        assertTrue("position error ${r.posErr} vs ${r.cvPosErr}", r.posErr < r.cvPosErr * 0.7)
        assertTrue("sensors in use", r.fusedShare > 0.95)
    }

    @Test fun learnsTheAccelerometerBias() {
        val truth = Truth(5.0, { 0.0 }, { 0.0 })
        val r = simulate(truth, seconds = 40.0, imu = sensor(0.5, 0.2))
        println("bias learned %.2f (true 0.50), trust %.2f; speed RMS %.3f".format(r.dr.bias, r.dr.trust, r.speedErr))
        assertEquals(0.5, r.dr.bias, 0.12)
        assertTrue(r.dr.trust > 0.6)
        assertTrue("steady ride is not made worse: ${r.speedErr}", r.speedErr < 0.12)
    }

    @Test fun gpsLatencyIsReIntegrated() {
        // 0.6 s old fixes: without re-integrating the samples since the measurement the estimate would lag by a lot
        val slow = simulate(stopAndGo(), gpsLatencyS = 0.6, imu = sensor(0.0, 0.2))
        assertTrue("speed ${slow.speedErr} vs hold ${slow.holdSpeedErr}", slow.speedErr < slow.holdSpeedErr * 0.5)
    }

    @Test fun courseFollowsABendBetweenFixes() {
        // 17°/s clockwise turn at 5 m/s, a tight roundabout entry
        val truth = Truth(5.0, { 0.0 }, { -0.3 }, course0 = 10.0)
        val r = simulate(truth, seconds = 30.0, warmupS = 5.0, imu = sensor(0.0, 0.2))
        println("course RMS fused %.2f° vs hold %.2f°; position fused %.2f vs cv %.2f m".format(r.courseErr, r.holdCourseErr, r.posErr, r.cvPosErr))
        assertTrue("course ${r.courseErr} vs ${r.holdCourseErr}", r.courseErr < r.holdCourseErr * 0.35)
        assertTrue("position ${r.posErr} vs ${r.cvPosErr}", r.posErr < r.cvPosErr * 0.6)
    }

    @Test fun aConstantlyRotatedSensorFrameIsLearned() {
        // the sensor frame is rotated by 90° (a rotation-vector sensor pointing the wrong way): the yaw alignment
        // against GPS learns the rotation, so the sensors stay usable instead of being switched off
        val wrong: (Random, DoubleArray) -> DoubleArray = { r, a -> doubleArrayOf(a[1] + r.nextGaussian() * 0.3, -a[0] + r.nextGaussian() * 0.3) }
        val r = simulate(stopAndGo(), seconds = 60.0, warmupS = 20.0, imu = wrong)
        println("rotated 90°: correction %.0f°, trust %.2f, fused %.0f%%, speed RMS %.3f vs hold %.3f"
            .format(r.dr.yawCorrectionDeg, r.dr.trust, r.fusedShare * 100, r.speedErr, r.holdSpeedErr))
        assertEquals(90.0, abs(r.dr.yawCorrectionDeg), 12.0)
        assertTrue("fused ${r.fusedShare}", r.fusedShare > 0.9)
        assertTrue("${r.speedErr} vs ${r.holdSpeedErr}", r.speedErr < r.holdSpeedErr * 0.5)
    }

    @Test fun anInvertedSensorIsLearnedToo() {
        val inv: (Random, DoubleArray) -> DoubleArray = { r, a -> doubleArrayOf(-a[0] + r.nextGaussian() * 0.3, -a[1] + r.nextGaussian() * 0.3) }
        val r = simulate(stopAndGo(), seconds = 60.0, warmupS = 25.0, imu = inv)
        println("inverted: correction %.0f°, trust %.2f, speed RMS %.3f vs hold %.3f".format(r.dr.yawCorrectionDeg, r.dr.trust, r.speedErr, r.holdSpeedErr))
        assertEquals(180.0, abs(r.dr.yawCorrectionDeg), 12.0)
        assertTrue("${r.speedErr} vs ${r.holdSpeedErr}", r.speedErr < r.holdSpeedErr * 0.5)
    }

    @Test fun aSwingingPhoneSwitchesTheSensorsOff() {
        // the phone swings in a bag: its frame is rotated by a different random angle every second, so nothing
        // can be learned and the sensors must not be trusted
        var phase = 0.0; var angle = 0.0
        val swing: (Random, DoubleArray) -> DoubleArray = { r, a ->
            phase += 0.02
            if (phase >= 1.0) { phase = 0.0; angle = r.nextDouble() * 2 * Math.PI }
            val c = cos(angle); val s = sin(angle)
            doubleArrayOf(a[0] * c - a[1] * s + r.nextGaussian() * 0.3, a[0] * s + a[1] * c + r.nextGaussian() * 0.3)
        }
        val r = simulate(stopAndGo(), seconds = 80.0, warmupS = 25.0, imu = swing)
        println("swinging: trust %.2f, fused %.0f%% of ticks; where fused: speed RMS %.3f vs hold %.3f"
            .format(r.dr.trust, r.fusedShare * 100, r.fusedTickErr, r.fusedTickHoldErr))
        assertTrue("sensors mostly off: ${r.fusedShare}", r.fusedShare < 0.4)
        assertTrue("and when on, not much worse than GPS alone: ${r.fusedTickErr} vs ${r.fusedTickHoldErr}", r.fusedTickErr <= r.fusedTickHoldErr * 1.6)
    }

    @Test fun uncorrelatedNoiseSwitchesTheSensorsOff() {
        val junk: (Random, DoubleArray) -> DoubleArray = { r, _ -> doubleArrayOf(r.nextGaussian() * 2.0, r.nextGaussian() * 2.0) }
        val r = simulate(stopAndGo(), seconds = 60.0, warmupS = 25.0, imu = junk)
        println("noise only: trust %.2f, fused %.0f%%".format(r.dr.trust, r.fusedShare * 100))
        assertTrue("sensors mostly off: ${r.fusedShare}", r.fusedShare < 0.4)
        assertTrue("trust ${r.dr.trust}", r.dr.trust < 0.4)
    }

    @Test fun noisySensorOnASteadyRideDoesNotInventAcceleration() {
        // 1.5 m/s² of vibration noise on a ride at constant speed (rough cobbles)
        val r = simulate(Truth(6.0, { 0.0 }, { 0.0 }), seconds = 60.0, imu = sensor(0.0, 1.5))
        println("cobbles: speed RMS %.3f (hold %.3f), fused %.0f%%".format(r.speedErr, r.holdSpeedErr, r.fusedShare * 100))
        assertTrue("${r.speedErr}", r.speedErr < 0.25)
    }

    @Test fun disabledOrSensorlessIsConstantVelocity() {
        val dr = DeadReckoner()
        assertNull(dr.estimate(0))
        dr.onFix(1000, lat0, lon0, 6.0, 90.0)                     // east at 6 m/s
        val m = dr.estimate(2000)!!                               // one second later, no sensor samples
        assertFalse(m.fused)
        assertEquals(6.0, m.speedMps, 1e-9)
        assertEquals(90.0, m.courseDeg!!, 1e-9)
        assertEquals(6.0, m.eastM, 1e-6); assertEquals(0.0, m.northM, 1e-6)
        assertEquals(6.0, m.travelledM, 1e-6)
        // samples present but the feature off
        val off = DeadReckoner().also { it.enabled = false }
        off.onFix(1000, lat0, lon0, 6.0, 0.0)
        for (i in 1..50) off.onSample(1000L + i * 20, 0.0, 3.0, 0.0)
        val o = off.estimate(2000)!!
        assertFalse(o.fused)
        assertEquals(6.0, o.speedMps, 1e-9)
    }

    @Test fun extrapolationStopsAfterTheHorizon() {
        val dr = DeadReckoner()
        dr.onFix(0, lat0, lon0, 5.0, 0.0)
        val a = dr.estimate(3000)!!
        val b = dr.estimate(9000)!!
        assertEquals(15.0, a.northM, 1e-6)
        assertEquals("no running on for ever without a fix", a.northM, b.northM, 1e-6)
    }

    @Test fun standingStillIsNotMadeToMove() {
        val dr = DeadReckoner()
        dr.onFix(0, lat0, lon0, 0.0, 45.0)
        val rnd = Random(3)
        for (i in 1..50) dr.onSample(i * 20L, rnd.nextGaussian() * 0.3, rnd.nextGaussian() * 0.3, rnd.nextGaussian() * 0.2)
        val m = dr.estimate(1000)!!
        assertTrue("speed ${m.speedMps}", m.speedMps < 0.5)
        assertTrue("moved ${m.travelledM}", m.travelledM < 0.3)
        assertEquals("heading does not swing while standing", 45.0, m.courseDeg!!, 0.01)
    }

    @Test fun correctionsFadeInsteadOfJumping() {
        val dr = DeadReckoner()
        dr.onFix(0, lat0, lon0, 5.0, 0.0)
        val shown = dr.estimate(1000)!!                                       // 5 m north of the first fix
        // the next fix says we were 8 m further than predicted
        dr.onFix(1000, lat0 + 13.0 / mLat, lon0, 5.0, 0.0)
        val after = dr.estimate(1000)!!
        assertEquals("no visible jump at the moment of the fix", shown.lat, after.lat, 0.3 / mLat)
        val later = dr.estimate(1000 + 4000)!!
        val target = lat0 + (13.0 + 3.0 * 5.0) / mLat                       // hits the new track after 3 s horizon
        assertEquals("converges to the new track", target, later.lat, 0.2 / mLat)
        assertNotNull(later.courseDeg)
    }

    @Test fun largeRelocationIsShownAtOnce() {
        val dr = DeadReckoner()
        dr.onFix(0, lat0, lon0, 5.0, 0.0)
        dr.estimate(500)
        dr.onFix(500, lat0 + 0.01, lon0, 5.0, 0.0)                           // 1.1 km away: a real jump
        val m = dr.estimate(500)!!
        assertEquals(lat0 + 0.01, m.lat, 1e-7)
    }

    // ------------------------------------------------------------------------------------------ cars

    /**
     * A performance EV seen by a passenger: launches at ~8 m/s² to 27 m/s, cruises, brakes hard, and takes a bend.
     * Returns the profile as a Truth: accel(t) in m/s², yaw rate in rad/s.
     */
    private fun teslaRun() = Truth(0.0, { t ->
        when {
            t < 3.0 -> 0.0                       // waiting at the light
            t < 6.5 -> 8.0                       // launch: 28 m/s after 3.5 s
            t < 12.0 -> 0.0                      // cruise
            t < 14.0 -> -6.0                     // hard braking
            t < 20.0 -> 0.0
            t < 23.0 -> 4.0
            else -> 0.0
        }
    }, { t -> if (t in 16.0..19.0) -0.25 else 0.0 }, course0 = 30.0)

    /** Largest difference between consecutive 100 ms ticks of the estimate vs. the truth: how "steppy" the readout is. */
    private fun maxTickStep(truth: Truth, imu: (Random, DoubleArray) -> DoubleArray, enabled: Boolean = true, seconds: Double = 26.0): Pair<Double, Double> {
        val rnd = Random(11)
        val dr = DeadReckoner().also { it.enabled = enabled }
        var worstStep = 0.0; var worstErr = 0.0
        var prev: Double? = null
        var t = 0L
        var lastFixSpeed = 0.0
        val pending = ArrayList<LongArray>()
        while (t <= (seconds * 1000).toLong()) {
            if (t % 1000L == 0L) pending.add(longArrayOf(t, t + 250))
            val it = pending.iterator()
            while (it.hasNext()) {
                val f = it.next()
                if (f[1] <= t) {
                    val ts = f[0] / 1000.0
                    lastFixSpeed = max(0.0, truth.speed(ts) + rnd.nextGaussian() * 0.05)
                    dr.onFix(f[0], lat0 + truth.north(ts) / mLat, lon0 + truth.east(ts) / mLon, lastFixSpeed, ((truth.course(ts) % 360) + 360) % 360)
                    it.remove()
                }
            }
            if (t % 20L == 0L) { val w = imu(rnd, truth.worldAccel(t / 1000.0)); dr.onSample(t, w[0], w[1], -truth.yawRate(t / 1000.0) * -1.0 + rnd.nextGaussian() * 0.005) }
            if (t % 100L == 0L && t >= 6000L) {
                val m = dr.estimate(t)
                if (m != null) {
                    // what the HUD shows: the fused estimate, or the last Doppler speed when the sensors are off
                    val shown = if (m.fused) m.speedMps else lastFixSpeed
                    prev?.let { p -> worstStep = max(worstStep, abs((shown - p) - (truth.speed(t / 1000.0) - truth.speed((t - 100) / 1000.0)))) }
                    worstErr = max(worstErr, abs(shown - truth.speed(t / 1000.0)))
                    prev = shown
                }
            }
            t += 10
        }
        return Pair(worstStep, worstErr)
    }

    @Test fun hardAccelerationCountsUpSmoothly() {
        // the complaint: in a fast car the readout fell back to one jump per second
        val (step, err) = maxTickStep(teslaRun(), sensor(0.1, 0.3))
        val (hStep, hErr) = maxTickStep(teslaRun(), sensor(0.1, 0.3), enabled = false)
        println("tesla launch: worst 100 ms step error %.2f m/s (GPS only %.2f), worst speed error %.2f m/s (GPS only %.2f)".format(step, hStep, err, hErr))
        assertTrue("steps $step vs hold $hStep", step < 0.35 && step < hStep * 0.2)
        assertTrue("error $err vs hold $hErr", err < 1.0 && err < hErr * 0.35)
    }

    @Test fun carWithAMagneticallyDisturbedFrameStillCountsUpSmoothly() {
        // inside a car the rotation-vector yaw can be tens of degrees off; the alignment against GPS must recover it
        for (deg in intArrayOf(25, 40, 70, 120)) {
            val a = Math.toRadians(deg.toDouble())
            val rotated: (Random, DoubleArray) -> DoubleArray = { r, w ->
                doubleArrayOf(w[0] * cos(a) - w[1] * sin(a) + r.nextGaussian() * 0.3, w[0] * sin(a) + w[1] * cos(a) + r.nextGaussian() * 0.3)
            }
            val (step, err) = maxTickStep(teslaRun(), rotated)
            println("yaw error %3d°: worst step error %.2f m/s, worst speed error %.2f m/s".format(deg, step, err))
            assertTrue("yaw $deg°: step $step", step < 0.6)
            assertTrue("yaw $deg°: error $err", err < 1.6)
        }
    }

    @Test fun carWithAWrongAccelerometerScaleIsNotDistrusted() {
        // a hand-held phone reads 12 % low (tilt, damping): in a car that is 1 m/s² off at 8 m/s²; still fused
        val low: (Random, DoubleArray) -> DoubleArray = { r, w -> doubleArrayOf(w[0] * 0.88 + r.nextGaussian() * 0.3, w[1] * 0.88 + r.nextGaussian() * 0.3) }
        val r = simulate(teslaRun(), seconds = 26.0, warmupS = 6.0, imu = low)
        println("scale 0.88: trust %.2f, fused %.0f%%, speed RMS %.3f vs hold %.3f".format(r.dr.trust, r.fusedShare * 100, r.speedErr, r.holdSpeedErr))
        assertTrue("fused ${r.fusedShare}", r.fusedShare > 0.95)
        assertTrue("${r.speedErr} vs ${r.holdSpeedErr}", r.speedErr < r.holdSpeedErr * 0.4)
    }

    @Test fun accelerationBeyondOldLimitsIsIntegrated() {
        // 9 m/s² for one second: the old clamp (4 m/s², ±4 m/s) would have stopped at +4 m/s
        val dr = DeadReckoner()
        dr.onFix(0, lat0, lon0, 10.0, 0.0)
        for (i in 1..50) dr.onSample(i * 20L, 0.0, 9.0, 0.0)
        val m = dr.estimate(1000)!!
        assertTrue("speed ${m.speedMps}", abs(m.speedMps - 19.0) < 0.1)
        assertTrue("fused", m.fused)
        assertTrue("extrapolation acceleration ${m.accelMps2}", m.accelMps2 > 7.0)
    }
}

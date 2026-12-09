package org.opentrafficmap.receiver.hud

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/** The engine's snapshot between two 1 Hz fixes, with and without the motion sensors. */
class EngineFusionTest {

    private val lat0 = 52.0
    private val lon0 = 13.0

    /** A north-bound rider who accelerates at 0.8 m/s² from 4 m/s; returns RMS speed error and the share of fused snapshots. */
    private fun ride(fusion: Boolean, sensors: Boolean): Pair<Double, Double> {
        val eng = HudEngine(HudConfig(sensorFusion = fusion))
        var err = 0.0; var n = 0; var fused = 0
        var t = 0L
        while (t <= 30_000L) {
            val ts = t / 1000.0
            val v = 4.0 + 0.8 * ts
            val north = 4.0 * ts + 0.4 * ts * ts
            if (sensors && t % 20L == 0L) eng.onMotionSample(t, 0.0, 0.8, 0.0)
            if (t % 1000L == 0L) eng.onFix(RiderFix(lat0 + north / 111_320.0, lon0, v, 0.0, 4.0, t))
            if (t % 100L == 0L && ts >= 10.0) {
                val s = eng.snapshot(t)
                err += (s.speedMps - v) * (s.speedMps - v); n++
                if (s.fused) fused++
            }
            t += 10L
        }
        return Pair(sqrt(err / n), fused.toDouble() / n)
    }

    @Test fun snapshotSpeedFollowsTheSensorsBetweenFixes() {
        val gps = ride(fusion = true, sensors = false)
        val imu = ride(fusion = true, sensors = true)
        println("engine speed RMS: GPS only %.3f m/s, GPS+IMU %.3f m/s (fused %.0f%%)".format(gps.first, imu.first, imu.second * 100))
        assertFalse("no sensors, no fusion flag", gps.second > 0.0)
        assertTrue("fusion flag set while sensors run: ${imu.second}", imu.second > 0.9)
        assertTrue("${imu.first} vs ${gps.first}", imu.first < gps.first * 0.4)
    }

    @Test fun settingOffMeansPlainGps() {
        val off = ride(fusion = false, sensors = true)
        val gps = ride(fusion = true, sensors = false)
        assertTrue("switched off: no fused snapshots", off.second == 0.0)
        assertTrue("same as having no sensors: ${off.first} vs ${gps.first}", abs(off.first - gps.first) < 1e-9)
    }

    @Test fun distanceToTheStopLineCountsDownBetweenFixes() {
        // sanity for the geometry: the estimate's travelled distance is what the approach logic subtracts
        val dr = DeadReckoner()
        dr.onFix(0, lat0, lon0, 5.0, 0.0)
        for (i in 1..25) dr.onSample(i * 20L, 0.0, 0.0, 0.0)
        val m = dr.estimate(500)!!
        assertTrue(m.fused)
        assertTrue("${m.travelledM}", abs(m.travelledM - 2.5) < 0.05)
        assertTrue(abs(m.northM - 2.5) < 0.05 && abs(m.eastM) < 1e-6)
        assertTrue(abs((m.lat - lat0) * 111_320.0 - 2.5) < 0.05 && abs((m.lon - lon0) * 111_320.0 * cos(Math.toRadians(lat0))) < 1e-6)
    }
}

package org.opentrafficmap.receiver.hud.android

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

/**
 * Turns the phone's motion sensors into what [org.opentrafficmap.receiver.hud.DeadReckoner] needs, however the
 * phone is mounted: the horizontal acceleration in the world frame (east, north) and the yaw rate about the
 * vertical. Both are obtained by rotating the device-frame readings with the rotation-vector sensor, so a phone
 * on the handlebar, in a pocket or in a bag gives the same numbers. (A phone that moves around in a bag is
 * caught by the trust check against GPS, not here.)
 *
 * Needs a rotation-vector sensor and an accelerometer; the raw accelerometer is preferred because gravity
 * only affects the vertical world axis, so the horizontal components are the vehicle's acceleration. Samples are delivered at
 * about 50 Hz on a background thread, stamped on the wall clock (sensor events carry elapsed-realtime time).
 */
class MotionSensors(ctx: Context, private val sink: (tMs: Long, aEast: Double, aNorth: Double, yawRateUp: Double) -> Unit) : SensorEventListener {

    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    // The raw accelerometer rotated by the rotation vector equals what the linear-acceleration sensor reports, but
    // some vendors build that one with a low-pass gravity filter that eats a sustained acceleration (a car
    // pulling away for several seconds), so the raw sensor is preferred.
    private val accel: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val rotation: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    /** The phone has what is needed (the gyroscope only improves the heading through bends). */
    val available: Boolean get() = accel != null && rotation != null

    private var thread: HandlerThread? = null
    private val r = FloatArray(9)
    private var haveR = false
    private var yawUp = 0.0

    @Synchronized
    fun start(): Boolean {
        if (thread != null) return true
        if (!available) return false
        val t = HandlerThread("hud-motion").also { it.start() }
        val h = Handler(t.looper)
        haveR = false; yawUp = 0.0
        thread = t
        sm.registerListener(this, rotation, SensorManager.SENSOR_DELAY_GAME, h)
        gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, h) }
        sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_GAME, h)
        return true
    }

    @Synchronized
    fun stop() {
        val t = thread ?: return
        sm.unregisterListener(this)
        t.quitSafely()
        thread = null
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                // some devices report five values; the matrix needs the first four at most
                SensorManager.getRotationMatrixFromVector(r, if (e.values.size > 4) e.values.copyOf(4) else e.values)
                haveR = true
            }
            Sensor.TYPE_GYROSCOPE -> if (haveR) {
                // yaw rate about the world's vertical: third row of the rotation matrix times the device-frame rate
                yawUp = (r[6] * e.values[0] + r[7] * e.values[1] + r[8] * e.values[2]).toDouble()
            }
            Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_ACCELEROMETER -> if (haveR) {
                val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
                val aE = (r[0] * x + r[1] * y + r[2] * z).toDouble()
                val aN = (r[3] * x + r[4] * y + r[5] * z).toDouble()
                val ageMs = (SystemClock.elapsedRealtimeNanos() - e.timestamp) / 1_000_000L
                sink(System.currentTimeMillis() - ageMs.coerceIn(0L, 1000L), aE, aN, yawUp)
            }
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}

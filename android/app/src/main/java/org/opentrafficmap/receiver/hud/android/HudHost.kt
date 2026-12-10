package org.opentrafficmap.receiver.hud.android

import android.app.Activity
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.opentrafficmap.receiver.Frame
import org.opentrafficmap.receiver.hud.DemoAssets
import org.opentrafficmap.receiver.hud.DemoRide
import org.opentrafficmap.receiver.hud.HudConfig
import org.opentrafficmap.receiver.hud.HudEngine
import org.opentrafficmap.receiver.hud.HudSnapshot
import org.opentrafficmap.receiver.hud.HudTheme
import org.opentrafficmap.receiver.isNightUi
import org.opentrafficmap.receiver.hud.RiderFix
import java.io.File

/**
 * Glue between the app and the HUD: feeds the live [HudEngine] with GPS fixes and received frames (also
 * while the HUD is closed, so intersection maps are learned on the way), and while the HUD is open runs a
 * 10 Hz loop that turns the engine state into a snapshot for [HudView], fires the cues and looks after the
 * window (immersive mode, brightness, keep-awake) and the ambient-light theme.
 */
class HudHost(
    private val activity: Activity,
    private val view: HudView,
    private val callbacks: Callbacks,
) : HudView.Listener {

    /**
     * Where the map behind the HUD should look so that it lines up with the radar disc: centred on the rider,
     * turned to the heading the app believes (heading up, like the radar), scaled so that the disc's rim is
     * [rangeM] metres away. The disc is given in the HUD view's own pixels.
     */
    class MapHint(
        val lat: Double, val lon: Double, val bearingDeg: Double,
        val hud: View, val cx: Float, val cy: Float, val radiusPx: Float, val rangeM: Double,
    )

    interface Callbacks {
        fun onHudClosed()
        fun onHudSettings()
        /** Align the map with the radar ([hint]) or release it (null). Returns true while the map follows the hint. */
        fun onHudMapHint(hint: MapHint?): Boolean = false
    }

    private val ctx: Context = activity
    private val handler = Handler(Looper.getMainLooper())
    private val cues = HudCues(ctx)
    private val mapDir = File(ctx.filesDir, "hud_maps").apply { mkdirs() }

    val live = HudEngine(HudPrefs.load(ctx))
    private var demoEngine: HudEngine? = null
    private var demoRide: DemoRide? = null

    private var mapHintActive = false

    var visible = false; private set
    private var demo = false
    private var config: HudConfig = live.config
    private var savedBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    private var brightnessSaved = false

    /** Accelerometer + gyroscope + rotation vector, feeding the engine's dead reckoning while the live HUD is open. */
    private val motionSensors = MotionSensors(ctx) { t, e, n, w -> live.onMotionSample(t, e, n, w) }

    private val sensors = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val lightSensor: Sensor? = sensors.getDefaultSensor(Sensor.TYPE_LIGHT)
    private var lightRegistered = false
    private var sensorDark = true
    private val lightListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val lux = e.values[0]
            // hysteresis: dark below 25 lx, bright again above 80 lx
            if (sensorDark && lux > 80f) sensorDark = false
            else if (!sensorDark && lux < 25f) sensorDark = true
            updateAmbient()
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    init {
        view.listener = this
        // intersection geometry learned on earlier rides
        live.mapSink = { id, pdu -> try { File(mapDir, "$id.bin").writeBytes(pdu) } catch (_: Exception) {} }
        val now = System.currentTimeMillis()
        mapDir.listFiles()?.sortedByDescending { it.lastModified() }?.take(300)?.forEach { f ->
            try { live.loadCachedMap(f.readBytes(), now) } catch (_: Exception) {}
        }
    }

    // ----------------------------------------------------------------- inputs

    fun onFrames(frames: List<Frame>) {
        val now = System.currentTimeMillis()
        for (f in frames) live.onFrame(f, now)
    }

    fun onLocation(loc: Location) {
        // stamp the fix with when it was measured: it reaches us a few hundred ms later, and the motion sensors
        // have been running since, so the engine can re-integrate them from the true time of the fix
        val ageMs = (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000L
        live.onFix(
            RiderFix(
                lat = loc.latitude, lon = loc.longitude,
                speedMps = if (loc.hasSpeed()) loc.speed.toDouble() else null,
                courseDeg = if (loc.hasBearing()) loc.bearing.toDouble() else null,
                accuracyM = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 25.0,
                timeMs = System.currentTimeMillis() - (if (ageMs in 0L..2000L) ageMs else 0L),
                altitudeM = if (loc.hasAltitude()) loc.altitude else null,
            )
        )
        if (!visible || demo) live.drainEvents()
    }

    /** Settings changed (from the HUD settings screen): re-read and apply immediately. */
    fun reloadConfig() {
        config = HudPrefs.load(ctx)
        live.config = config
        demoEngine?.config = config
        if (visible) applyWindow()
    }

    // ---------------------------------------------------------------- lifecycle

    fun show(demoMode: Boolean) {
        demo = demoMode
        config = HudPrefs.load(ctx)
        live.config = config
        if (demoMode) {
            val eng = HudEngine(config)
            val assets = try {
                DemoAssets(
                    ctx.assets.open("demo/demo_map.bin").use { it.readBytes() },
                    DemoAssets.splitSpatBlob(ctx.assets.open("demo/demo_spat.bin").use { it.readBytes() }),
                )
            } catch (_: Exception) { null }
            if (assets == null) { demo = false } else {
                demoEngine = eng
                demoRide = DemoRide(eng, assets, System.currentTimeMillis(), DemoRide.Mode.MIXED)
            }
        } else { demoEngine = null; demoRide = null }

        visible = true
        view.demo = demo
        view.page = HudPrefs.lastPage(ctx)
        view.visibility = View.VISIBLE
        view.requestFocus()
        applyWindow()
        cues.prepare(config)
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    fun hide() {
        if (!visible) return
        visible = false
        handler.removeCallbacks(tick)
        releaseMapHint()
        view.visibility = View.GONE
        view.snapshot = null
        restoreWindow()
        demoEngine = null; demoRide = null
        callbacks.onHudClosed()
    }

    /** Activity paused: stop animating, keep the engine. */
    fun pause() {
        handler.removeCallbacks(tick)
        releaseMapHint()
        unregisterLight()
        motionSensors.stop()
    }

    fun resume() {
        if (visible) { applyWindow(); handler.removeCallbacks(tick); handler.post(tick) }
    }

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        unregisterLight()
        motionSensors.stop()
        cues.shutdown()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!visible) return
            val now = System.currentTimeMillis()
            val eng = if (demo) demoEngine ?: live else live
            if (demo) demoRide?.tick(now)
            val snap = eng.snapshot(now)
            view.snapshot = snap
            updateMapHint(snap)
            cues.handle(eng.drainEvents(), config)
            handler.postDelayed(this, 100L)
        }
    }

    /**
     * On the V2X page the map behind the HUD follows the radar: same centre, same heading, same scale. Only for
     * the live HUD with a fix (the demo rides in an imaginary place) and not mirrored (the map cannot be).
     */
    private fun updateMapHint(s: HudSnapshot) {
        val disc = view.radarDisc
        val lat = s.lat; val lon = s.lon
        val want = visible && !demo && config.radarMap && !config.mirror && view.page >= 2 && s.hasFix && lat != null && lon != null && disc != null
        if (!want) { releaseMapHint(); return }
        val ok = callbacks.onHudMapHint(MapHint(lat!!, lon!!, s.courseDeg ?: 0.0, view, disc!!.cx, disc.cy, disc.radius, disc.rangeM))
        mapHintActive = mapHintActive || ok
        view.mapBehind = ok
    }

    private fun releaseMapHint() {
        if (mapHintActive) { callbacks.onHudMapHint(null); mapHintActive = false }
        view.mapBehind = false
    }

    // ------------------------------------------------------------------ window

    private fun applyWindow() {
        val w = activity.window
        view.theme = config.theme
        view.mirror = config.mirror
        if (config.keepScreenOn) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val lp = w.attributes
        // remember the window's own brightness setting once, however often the HUD is re-applied
        if (!brightnessSaved) { savedBrightness = lp.screenBrightness; brightnessSaved = true }
        lp.screenBrightness = if (config.maxBrightness) 1f else savedBrightness
        w.attributes = lp
        val ctl = WindowCompat.getInsetsController(w, view)
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl.hide(WindowInsetsCompat.Type.systemBars())
        if (config.theme == HudTheme.AUTO) registerLight() else { unregisterLight(); sensorDark = true }
        updateAmbient()
        updateMotion()
    }

    /** Motion sensors run only while the live HUD is on screen and the setting is on (they cost some battery). */
    private fun updateMotion() {
        if (visible && !demo && config.sensorFusion) motionSensors.start() else motionSensors.stop()
    }

    /** Theme AUTO: dark whenever the app's UI is dark (forced or system); otherwise the ambient light decides. */
    private fun updateAmbient() { view.ambientDark = sensorDark || activity.isNightUi() }

    private fun restoreWindow() {
        val w = activity.window
        if (brightnessSaved) {
            val lp = w.attributes
            lp.screenBrightness = savedBrightness
            w.attributes = lp
            brightnessSaved = false
        }
        WindowCompat.getInsetsController(w, view).show(WindowInsetsCompat.Type.systemBars())
        unregisterLight()
        motionSensors.stop()
    }

    private fun registerLight() {
        if (lightRegistered || lightSensor == null) return
        lightRegistered = sensors.registerListener(lightListener, lightSensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    private fun unregisterLight() {
        if (!lightRegistered) return
        sensors.unregisterListener(lightListener)
        lightRegistered = false
    }

    // -------------------------------------------------------------- HudView.Listener

    override fun onHudClose() = hide()
    override fun onHudSettings() = callbacks.onHudSettings()
    override fun onHudPage(page: Int) = HudPrefs.setLastPage(ctx, page)
}

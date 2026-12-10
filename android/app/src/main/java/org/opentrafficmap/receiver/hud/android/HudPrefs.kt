package org.opentrafficmap.receiver.hud.android

import android.content.Context
import android.content.SharedPreferences
import org.opentrafficmap.receiver.hud.HudConfig
import org.opentrafficmap.receiver.hud.HudTheme
import org.opentrafficmap.receiver.hud.SpeedUnit

/** Persists [HudConfig] in the app's shared preferences file; every key starts with `hud_`. */
object HudPrefs {
    private const val FILE = "v2x2map"

    private fun p(ctx: Context): SharedPreferences = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(ctx: Context): HudConfig {
        val d = HudConfig()
        val s = p(ctx)
        fun kmhToMps(k: Float) = k / 3.6
        return HudConfig(
            unit = SpeedUnit.parse(s.getString("hud_unit", null)),
            gaugeMax = s.getFloat("hud_gauge_max", d.gaugeMax.toFloat()).toDouble(),
            theme = runCatching { HudTheme.valueOf(s.getString("hud_theme", d.theme.name)!!) }.getOrDefault(d.theme),
            mirror = s.getBoolean("hud_mirror", d.mirror),
            keepScreenOn = s.getBoolean("hud_keep_screen_on", d.keepScreenOn),
            maxBrightness = s.getBoolean("hud_max_brightness", d.maxBrightness),
            sceneHeadingUp = s.getBoolean("hud_scene_heading_up", d.sceneHeadingUp),
            showScene = s.getBoolean("hud_show_scene", d.showScene),
            showTimeline = s.getBoolean("hud_show_timeline", d.showTimeline),
            showCams = s.getBoolean("hud_show_cams", d.showCams),
            radarMap = s.getBoolean("hud_radar_map", d.radarMap),
            radarMapAlpha = s.getFloat("hud_radar_map_alpha", d.radarMapAlpha.toFloat()).toDouble().coerceIn(0.1, 0.7),
            historyMin = s.getInt("hud_history_min", d.historyMin).coerceIn(1, 30),
            sensorFusion = s.getBoolean("hud_sensor_fusion", d.sensorFusion),
            lookaheadM = s.getFloat("hud_lookahead_m", d.lookaheadM.toFloat()).toDouble().coerceIn(100.0, 600.0),
            preferBikeLanes = s.getBoolean("hud_prefer_bike", d.preferBikeLanes),
            spatMaxAgeS = s.getFloat("hud_spat_max_age", d.spatMaxAgeS.toFloat()).toDouble().coerceIn(2.0, 20.0),
            glosa = s.getBoolean("hud_glosa", d.glosa),
            vMinMps = kmhToMps(s.getFloat("hud_vmin_kmh", (d.vMinMps * 3.6).toFloat()).coerceIn(4f, 25f)),
            vMaxMps = kmhToMps(s.getFloat("hud_vmax_kmh", (d.vMaxMps * 3.6).toFloat()).coerceIn(10f, 45f)),
            marginStartS = s.getFloat("hud_margin_start", d.marginStartS.toFloat()).toDouble().coerceIn(0.0, 6.0),
            marginEndS = s.getFloat("hud_margin_end", d.marginEndS.toFloat()).toDouble().coerceIn(0.0, 8.0),
            comfortDecel = s.getFloat("hud_comfort_decel", d.comfortDecel.toFloat()).toDouble().coerceIn(0.8, 3.5),
            reactionS = s.getFloat("hud_reaction", d.reactionS.toFloat()).toDouble().coerceIn(0.0, 3.0),
            hazardRadiusM = s.getFloat("hud_hazard_radius", d.hazardRadiusM.toFloat()).toDouble().coerceIn(100.0, 2000.0),
            alertHaptics = s.getBoolean("hud_haptics", d.alertHaptics),
            alertTones = s.getBoolean("hud_tones", d.alertTones),
            alertSpeech = s.getBoolean("hud_speech", d.alertSpeech),
        ).let { c -> if (c.vMinMps >= c.vMaxMps) c.copy(vMinMps = c.vMaxMps * 0.5) else c }
    }

    fun save(ctx: Context, c: HudConfig) {
        p(ctx).edit()
            .putString("hud_unit", c.unit.name)
            .putFloat("hud_gauge_max", c.gaugeMax.toFloat())
            .putString("hud_theme", c.theme.name)
            .putBoolean("hud_mirror", c.mirror)
            .putBoolean("hud_keep_screen_on", c.keepScreenOn)
            .putBoolean("hud_max_brightness", c.maxBrightness)
            .putBoolean("hud_scene_heading_up", c.sceneHeadingUp)
            .putBoolean("hud_show_scene", c.showScene)
            .putBoolean("hud_show_timeline", c.showTimeline)
            .putBoolean("hud_show_cams", c.showCams)
            .putBoolean("hud_radar_map", c.radarMap)
            .putFloat("hud_radar_map_alpha", c.radarMapAlpha.toFloat())
            .putInt("hud_history_min", c.historyMin)
            .putBoolean("hud_sensor_fusion", c.sensorFusion)
            .putFloat("hud_lookahead_m", c.lookaheadM.toFloat())
            .putBoolean("hud_prefer_bike", c.preferBikeLanes)
            .putFloat("hud_spat_max_age", c.spatMaxAgeS.toFloat())
            .putBoolean("hud_glosa", c.glosa)
            .putFloat("hud_vmin_kmh", (c.vMinMps * 3.6).toFloat())
            .putFloat("hud_vmax_kmh", (c.vMaxMps * 3.6).toFloat())
            .putFloat("hud_margin_start", c.marginStartS.toFloat())
            .putFloat("hud_margin_end", c.marginEndS.toFloat())
            .putFloat("hud_comfort_decel", c.comfortDecel.toFloat())
            .putFloat("hud_reaction", c.reactionS.toFloat())
            .putFloat("hud_hazard_radius", c.hazardRadiusM.toFloat())
            .putBoolean("hud_haptics", c.alertHaptics)
            .putBoolean("hud_tones", c.alertTones)
            .putBoolean("hud_speech", c.alertSpeech)
            .apply()
    }

    inline fun update(ctx: Context, f: (HudConfig) -> HudConfig): HudConfig {
        val c = f(load(ctx))
        save(ctx, c)
        return c
    }

    fun reset(ctx: Context) {
        val e = p(ctx).edit()
        for (k in p(ctx).all.keys) if (k.startsWith("hud_")) e.remove(k)
        e.apply()
    }

    fun lastPage(ctx: Context): Int = p(ctx).getInt("hud_last_page", 0).coerceIn(0, 2)
    fun setLastPage(ctx: Context, page: Int) { p(ctx).edit().putInt("hud_last_page", page).apply() }
}

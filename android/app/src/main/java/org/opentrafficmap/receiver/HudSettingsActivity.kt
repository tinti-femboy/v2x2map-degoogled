package org.opentrafficmap.receiver

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import org.opentrafficmap.receiver.hud.AdviceKind
import org.opentrafficmap.receiver.hud.HudConfig
import org.opentrafficmap.receiver.hud.HudEvent
import org.opentrafficmap.receiver.hud.HudTheme
import org.opentrafficmap.receiver.hud.SpeedUnit
import org.opentrafficmap.receiver.hud.android.HudCues
import org.opentrafficmap.receiver.hud.android.HudPrefs
import java.io.File
import java.util.Locale

/**
 * Settings of the cycling HUD. The screen is assembled in code from a handful of row types (switch, choice,
 * slider, button) because there are many settings and they all follow the same pattern: read [HudConfig],
 * change one field, store it, tell the running HUD.
 */
class HudSettingsActivity : AppCompatActivity() {

    private val german get() = (resources.configuration.locales[0]?.language ?: "en") == "de"
    private fun tr(en: String, de: String) = if (german) de else en

    private lateinit var column: LinearLayout
    private var cues: HudCues? = null

    private fun cfg(): HudConfig = HudPrefs.load(this)
    private fun change(f: (HudConfig) -> HudConfig) { HudPrefs.update(this, f); SettingsBus.hudChanged() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = CoordinatorLayout(this)
        val bar = AppBarLayout(this)
        val toolbar = MaterialToolbar(this).apply {
            title = getString(R.string.hud_settings_title)
            setNavigationIcon(R.drawable.ic_back)
            setNavigationOnClickListener { finish() }
        }
        bar.addView(toolbar, AppBarLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, actionBarHeight()))
        root.addView(bar, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(this)
        column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(32)) }
        scroll.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val lp = CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        lp.behavior = com.google.android.material.appbar.AppBarLayout.ScrollingViewBehavior()
        root.addView(scroll, lp)
        setContentView(root)

        build()
    }

    override fun onDestroy() { super.onDestroy(); cues?.shutdown() }

    private fun build() {
        // ------------------------------------------------------------ display
        header(tr("Display", "Anzeige"))
        choice(tr("Speed unit", "Geschwindigkeitseinheit"),
            listOf("km/h" to SpeedUnit.KMH, "mph" to SpeedUnit.MPH, "m/s" to SpeedUnit.MS), { cfg().unit }) { v -> change { it.copy(unit = v) } }
        choice(tr("Gauge maximum", "Tacho-Maximum"),
            listOf(tr("Automatic", "Automatisch") to 0.0, "30" to 30.0, "40" to 40.0, "50" to 50.0, "60" to 60.0, "80" to 80.0), { cfg().gaugeMax }) { v -> change { it.copy(gaugeMax = v) } }
        hint(tr("Fixed maxima are in the unit chosen above. Automatic grows with your top speed.", "Feste Werte gelten in der oben gewählten Einheit. Automatisch passt sich der Höchstgeschwindigkeit an."))
        choice(tr("Theme", "Design"),
            listOf(tr("Automatic (dark mode, else ambient light)", "Automatisch (Dunkelmodus, sonst Umgebungslicht)") to HudTheme.AUTO, tr("Dark", "Dunkel") to HudTheme.DARK,
                tr("AMOLED black", "AMOLED-Schwarz") to HudTheme.AMOLED, tr("Light", "Hell") to HudTheme.LIGHT,
                tr("High contrast (sunlight)", "Hoher Kontrast (Sonne)") to HudTheme.CONTRAST), { cfg().theme }) { v -> change { it.copy(theme = v) } }
        switch(tr("Mirror image", "Spiegelbild"), tr("For a phone lying flat under the windshield or in a HUD reflector.", "Für ein Handy flach unter der Scheibe oder in einem HUD-Reflektor.")
            , { cfg().mirror }) { v -> change { it.copy(mirror = v) } }
        switch(tr("Keep screen on", "Bildschirm anlassen"), null, { cfg().keepScreenOn }) { v -> change { it.copy(keepScreenOn = v) } }
        switch(tr("Maximum brightness", "Maximale Helligkeit"), tr("Only while the HUD is open.", "Nur solange das HUD offen ist."), { cfg().maxBrightness }) { v -> change { it.copy(maxBrightness = v) } }
        slider(tr("History length", "Verlaufslänge"), 1f, 30f, 1f, { cfg().historyMin.toFloat() }, { "${it.toInt()} min" }) { v -> change { it.copy(historyMin = v.toInt()) } }

        header(tr("Panels", "Anzeigefelder"))
        switch(tr("Intersection view", "Kreuzungsansicht"), null, { cfg().showScene }) { v -> change { it.copy(showScene = v) } }
        switch(tr("Rotate view with heading", "Ansicht mit Fahrtrichtung drehen"), tr("Off: north is up.", "Aus: Norden oben."), { cfg().sceneHeadingUp }) { v -> change { it.copy(sceneHeadingUp = v) } }
        switch(tr("Signal timeline", "Signal-Zeitleiste"), tr("Programme of the next light with your arrival marked.", "Programm der nächsten Ampel mit deiner Ankunft."), { cfg().showTimeline }) { v -> change { it.copy(showTimeline = v) } }
        switch(tr("Show other road users (CAM)", "Andere Verkehrsteilnehmer zeigen (CAM)"), null, { cfg().showCams }) { v -> change { it.copy(showCams = v) } }
        switch(tr("Map behind the radar", "Karte hinter dem Radar"),
            tr("A faint map, turned to the heading the app believes, shows through the radar on the V2X page: if the streets on it do not line up with what you see ahead, the heading is wrong.",
                "Eine blasse Karte, gedreht auf den Kurs, den die App annimmt, scheint auf der V2X-Seite durch das Radar: Passen die Straßen nicht zu dem, was du vor dir siehst, stimmt der Kurs nicht."),
            { cfg().radarMap }) { v -> change { it.copy(radarMap = v) } }
        slider(tr("Map visibility", "Sichtbarkeit der Karte"), 10f, 70f, 5f, { (cfg().radarMapAlpha * 100).toFloat() }, { "${it.toInt()} %" }) { v -> change { it.copy(radarMapAlpha = v / 100.0) } }

        // ---------------------------------------------------------- gps & sensors
        header(tr("GPS & sensors", "GPS & Sensoren"))
        switch(tr("Fill GPS gaps with motion sensors", "GPS-Lücken mit Bewegungssensoren füllen"),
            tr("GPS reports once a second. The accelerometer and gyroscope fill the time in between: smoother speed, heading and position. They are checked against every fix and switch themselves off when they disagree, e.g. in a loose mount.",
                "GPS meldet nur einmal pro Sekunde. Beschleunigungssensor und Gyroskop füllen die Zeit dazwischen: ruhigere Geschwindigkeit, Fahrtrichtung und Position. Jeder GPS-Fix prüft sie, bei Abweichung (z. B. lose Halterung) schalten sie sich selbst ab."),
            { cfg().sensorFusion }) { v -> change { it.copy(sensorFusion = v) } }
        val sm = getSystemService(SENSOR_SERVICE) as android.hardware.SensorManager
        val hasSensors = sm.getDefaultSensor(android.hardware.Sensor.TYPE_ROTATION_VECTOR) != null &&
            (sm.getDefaultSensor(android.hardware.Sensor.TYPE_LINEAR_ACCELERATION) != null || sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) != null)
        hint(if (hasSensors) tr("This phone has the sensors needed. The status bar of the HUD shows GPS+IMU while they are in use.", "Dieses Handy hat die nötigen Sensoren. Die Statusleiste des HUD zeigt GPS+IMU, solange sie genutzt werden.")
            else tr("This phone lacks a rotation-vector sensor or an accelerometer, so only GPS is used.", "Diesem Handy fehlt ein Rotationsvektor-Sensor oder Beschleunigungssensor, es wird nur GPS genutzt."))

        // ------------------------------------------------------- intersections
        header(tr("Intersections & signals", "Kreuzungen & Signale"))
        slider(tr("Look-ahead distance", "Vorausschau"), 100f, 600f, 50f, { cfg().lookaheadM.toFloat() }, { "${it.toInt()} m" }) { v -> change { it.copy(lookaheadM = v.toDouble()) } }
        hint(tr("How far ahead an intersection is considered for your route.", "Wie weit voraus eine Kreuzung für deine Strecke berücksichtigt wird."))
        switch(tr("Prefer bike lanes", "Radspuren bevorzugen"), tr("When several lanes fit your position, pick the bike lane.", "Wenn mehrere Spuren passen, die Radspur wählen."), { cfg().preferBikeLanes }) { v -> change { it.copy(preferBikeLanes = v) } }
        slider(tr("Discard signal data older than", "Signaldaten verwerfen nach"), 2f, 20f, 1f, { cfg().spatMaxAgeS.toFloat() }, { "${it.toInt()} s" }) { v -> change { it.copy(spatMaxAgeS = v.toDouble()) } }
        hint(tr("Advice is paused when the last signal message is older than this.", "Die Empfehlung pausiert, wenn die letzte Signalnachricht älter ist."))

        // ---------------------------------------------------------------- glosa
        header(tr("Speed advice", "Geschwindigkeitsempfehlung"))
        switch(tr("Speed advice (green wave)", "Geschwindigkeitsempfehlung (Grüne Welle)"),
            tr("Recommends a speed that reaches the stop line during green.", "Empfiehlt eine Geschwindigkeit, mit der du bei Grün an der Haltelinie ankommst."), { cfg().glosa }) { v -> change { it.copy(glosa = v) } }
        slider(tr("Lowest speed worth riding", "Niedrigste empfohlene Geschwindigkeit"), 4f, 25f, 1f, { (cfg().vMinMps * 3.6).toFloat() }, { "${it.toInt()} km/h" }) { v ->
            change { c -> val lo = v / 3.6; c.copy(vMinMps = lo, vMaxMps = maxOf(c.vMaxMps, lo + 2.0)) } }
        slider(tr("Highest speed worth riding", "Höchste empfohlene Geschwindigkeit"), 10f, 45f, 1f, { (cfg().vMaxMps * 3.6).toFloat() }, { "${it.toInt()} km/h" }) { v ->
            change { c -> val hi = v / 3.6; c.copy(vMaxMps = hi, vMinMps = minOf(c.vMinMps, hi - 2.0)) } }
        slider(tr("Margin after green starts", "Reserve nach Grünbeginn"), 0f, 6f, 0.5f, { cfg().marginStartS.toFloat() }, { String.format(Locale.ROOT, "%.1f s", it) }) { v -> change { it.copy(marginStartS = v.toDouble()) } }
        slider(tr("Margin before green ends", "Reserve vor Grünende"), 0f, 8f, 0.5f, { cfg().marginEndS.toFloat() }, { String.format(Locale.ROOT, "%.1f s", it) }) { v -> change { it.copy(marginEndS = v.toDouble()) } }
        hint(tr("Larger margins mean fewer risky suggestions and a narrower speed band.", "Größere Reserven bedeuten weniger riskante Vorschläge und ein schmaleres Tempoband."))
        slider(tr("Comfortable braking", "Komfortables Bremsen"), 0.8f, 3.5f, 0.1f, { cfg().comfortDecel.toFloat() }, { String.format(Locale.ROOT, "%.1f m/s²", it) }) { v -> change { it.copy(comfortDecel = v.toDouble()) } }
        slider(tr("Reaction time", "Reaktionszeit"), 0f, 3f, 0.5f, { cfg().reactionS.toFloat() }, { String.format(Locale.ROOT, "%.1f s", it) }) { v -> change { it.copy(reactionS = v.toDouble()) } }
        hint(tr("Used to decide whether you can still stop for amber.", "Wird genutzt, um zu entscheiden, ob du bei Gelb noch anhalten kannst."))

        // --------------------------------------------------------------- alerts
        header(tr("Alerts", "Warnungen"))
        slider(tr("Hazard radius", "Gefahrenradius"), 100f, 2000f, 100f, { cfg().hazardRadiusM.toFloat() }, { "${it.toInt()} m" }) { v -> change { it.copy(hazardRadiusM = v.toDouble()) } }
        switch(tr("Vibration", "Vibration"), tr("Light change, speed advice, hazards.", "Ampelwechsel, Geschwindigkeitsempfehlung, Gefahren."), { cfg().alertHaptics }) { v -> change { it.copy(alertHaptics = v) } }
        switch(tr("Tones", "Töne"), null, { cfg().alertTones }) { v -> change { it.copy(alertTones = v) } }
        switch(tr("Spoken hints", "Sprachhinweise"), tr("Needs a text-to-speech engine on the phone.", "Benötigt eine Sprachausgabe auf dem Handy."), { cfg().alertSpeech }) { v -> change { it.copy(alertSpeech = v) } }
        button(tr("Test alerts", "Warnungen testen")) {
            if (cues == null) cues = HudCues(this)
            val c = cfg()
            cues?.prepare(c)
            column.postDelayed({ cues?.handle(listOf(HudEvent.AdviceChanged(AdviceKind.SPEED_UP, 6.0, 7.0)), c) }, 700)
        }

        // ----------------------------------------------------------------- demo
        header(tr("Demo & data", "Demo & Daten"))
        button(tr("Start demo ride", "Demo-Fahrt starten")) { SettingsBus.hudDemo(); finish() }
        hint(tr("A virtual rider on a virtual junction with real SPaT/MAP messages: shows every screen without hardware.", "Ein virtueller Radfahrer an einer virtuellen Kreuzung mit echten SPaT/MAP-Nachrichten: zeigt alle Ansichten ohne Hardware."))
        button(tr("Forget learned intersections", "Gelernte Kreuzungen vergessen")) {
            AlertDialog.Builder(this)
                .setMessage(tr("Delete the intersection maps stored from earlier rides?", "Die gespeicherten Kreuzungskarten früherer Fahrten löschen?"))
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    File(filesDir, "hud_maps").listFiles()?.forEach { it.delete() }
                    Toast.makeText(this, tr("Cleared. Applies after restarting the app.", "Gelöscht. Gilt nach einem Neustart der App."), Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        button(tr("Reset HUD settings", "HUD-Einstellungen zurücksetzen")) {
            AlertDialog.Builder(this)
                .setMessage(tr("Restore all HUD settings to their defaults?", "Alle HUD-Einstellungen auf Standard zurücksetzen?"))
                .setPositiveButton(android.R.string.ok) { _, _ -> HudPrefs.reset(this); SettingsBus.hudChanged(); recreate() }
                .setNegativeButton(android.R.string.cancel, null).show()
        }

        // ---------------------------------------------------------------- legend
        header(tr("How to read the HUD", "So liest du das HUD"))
        hint(tr("Ring: seconds left in the current phase of the light ahead.", "Ring: verbleibende Sekunden der aktuellen Phase der Ampel vor dir."))
        hint(tr("Phase ribbon: what the light does next. White marker = when you arrive at your current speed; green bracket = arrival times that catch a green.",
            "Phasenband: was die Ampel als Nächstes tut. Weiße Marke = deine Ankunft bei aktueller Geschwindigkeit; grüne Klammer = Ankunftszeiten, die ein Grün erwischen."))
        hint(tr("Speed dial: coloured band on the rim = recommended speed, red tick = speed limit, small blue pointer = advisory speed sent by the signal.",
            "Tacho: farbiges Band am Rand = empfohlene Geschwindigkeit, rote Marke = Tempolimit, kleiner blauer Zeiger = von der Ampel gesendete Richtgeschwindigkeit."))
        hint(tr("Intersection drawing: lanes are tinted with their live signal state, the dashed line is your path to the stop line and the chip its distance. Triangles are hazards, dots are other road users.",
            "Kreuzungsbild: Fahrstreifen sind mit dem aktuellen Signalzustand eingefärbt, die gestrichelte Linie ist dein Weg zur Haltelinie, der Chip die Entfernung. Dreiecke sind Gefahren, Punkte andere Verkehrsteilnehmer."))
        hint(tr("Analysis page: shaded bands in the speed chart are stops, dots mark stop-line crossings (green = on green, red = on red). In the time–space chart the dashed line projects your arrival.",
            "Analyse-Seite: Schattierte Bänder im Geschwindigkeitsdiagramm sind Halte, Punkte markieren Haltelinien-Überfahrten (grün = bei Grün, rot = bei Rot). Im Zeit-Weg-Diagramm zeigt die gestrichelte Linie deine voraussichtliche Ankunft."))
        hint(tr("Top bar: GPS accuracy (GPS+IMU when the motion sensors fill the gaps between fixes), age of the last signal message, V2X messages per second.",
            "Obere Leiste: GPS-Genauigkeit (GPS+IMU, wenn Bewegungssensoren die Lücken zwischen Fixes füllen), Alter der letzten Signalnachricht, V2X-Nachrichten pro Sekunde."))
        hint(tr("Swipe sideways or tap the dots to change page, tap the cross to leave, long-press for these settings.",
            "Seitlich wischen oder auf die Punkte tippen wechselt die Seite, das Kreuz schließt, langes Drücken öffnet diese Einstellungen."))
    }

    // ------------------------------------------------------------------- rows

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun actionBarHeight(): Int {
        val tv = TypedValue()
        return if (theme.resolveAttribute(android.R.attr.actionBarSize, tv, true)) TypedValue.complexToDimensionPixelSize(tv.data, resources.displayMetrics) else dp(56)
    }

    private fun header(text: String) {
        val tv = TextView(this, null, 0, R.style.Section_Header)
        tv.text = text
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(18); lp.bottomMargin = dp(6)
        column.addView(tv, lp)
    }

    private fun hint(text: String) {
        val tv = TextView(this, null, 0, R.style.Section_Hint)
        tv.text = text
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(2); lp.bottomMargin = dp(4)
        column.addView(tv, lp)
    }

    private fun switch(label: String, sub: String?, get: () -> Boolean, set: (Boolean) -> Unit) {
        val sw = MaterialSwitch(this).apply {
            text = label
            isChecked = get()
            setOnCheckedChangeListener { _, c -> set(c) }
        }
        column.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (sub != null) hint(sub)
    }

    private fun <T> choice(label: String, options: List<Pair<String, T>>, get: () -> T, set: (T) -> Unit) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val name = TextView(this).apply { text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f) }
        row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        fun label(): String = options.firstOrNull { it.second == get() }?.first ?: options.first().first
        btn.text = label()
        btn.setOnClickListener {
            val cur = options.indexOfFirst { it.second == get() }.coerceAtLeast(0)
            AlertDialog.Builder(this).setTitle(name.text)
                .setSingleChoiceItems(options.map { it.first }.toTypedArray(), cur) { d, i -> set(options[i].second); btn.text = label(); d.dismiss() }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        row.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.setPadding(0, dp(6), 0, dp(6))
        column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun slider(label: String, from: Float, to: Float, step: Float, get: () -> Float, fmt: (Float) -> String, set: (Float) -> Unit) {
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val name = TextView(this).apply { text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f) }
        val valueText = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); gravity = Gravity.END }
        head.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(valueText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        head.setPadding(0, dp(8), 0, 0)
        column.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val slider = Slider(this)
        slider.valueFrom = from
        slider.valueTo = to
        slider.stepSize = step
        // the stored value may sit between grid points (older versions, other units): snap it or Slider throws
        val snapped = from + Math.round((get().coerceIn(from, to) - from) / step) * step
        slider.value = snapped.coerceIn(from, to)
        valueText.text = fmt(slider.value)
        slider.addOnChangeListener { _, v, fromUser ->
            valueText.text = fmt(v)
            if (fromUser) set(v)
        }
        column.addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun button(text: String, onClick: () -> Unit) {
        val b = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { this.text = text; setOnClickListener { onClick() } }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(8)
        column.addView(b, lp)
    }
}

package org.opentrafficmap.receiver.hud.android

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import org.opentrafficmap.receiver.cits.SignalColor
import org.opentrafficmap.receiver.hud.AdviceKind
import org.opentrafficmap.receiver.hud.HudConfig
import org.opentrafficmap.receiver.hud.HudEvent
import org.opentrafficmap.receiver.hud.SpeedUnit
import org.opentrafficmap.receiver.hud.ui.HudText
import org.opentrafficmap.receiver.hud.ui.S
import java.util.Locale

/**
 * Eyes-free feedback for the rider: a vibration pattern, a short tone or a spoken phrase per event,
 * each switchable. Speech uses whatever text-to-speech engine the phone has (none is required).
 */
class HudCues(private val ctx: Context) {

    private val german = (ctx.resources.configuration.locales[0]?.language ?: "en") == "de"
    private val text = HudText.of(german)

    @Suppress("DEPRECATION")
    private val vibrator: Vibrator? = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    private var tone: ToneGenerator? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private fun ensureTone(): ToneGenerator? {
        if (tone == null) tone = try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70) } catch (_: RuntimeException) { null }
        return tone
    }

    private fun ensureTts() {
        if (tts != null) return
        tts = try {
            TextToSpeech(ctx.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val r = tts?.setLanguage(if (german) Locale.GERMAN else Locale.ENGLISH)
                    ttsReady = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                }
            }
        } catch (_: Exception) { null }
    }

    fun prepare(cfg: HudConfig) { if (cfg.alertSpeech) ensureTts() }

    fun handle(events: List<HudEvent>, cfg: HudConfig) {
        if (events.isEmpty()) return
        if (cfg.alertSpeech) ensureTts()
        for (e in events) when (e) {
            is HudEvent.LightChanged -> light(e.color, cfg)
            is HudEvent.AdviceChanged -> advice(e.kind, e.loMps, e.hiMps, cfg)
            is HudEvent.NewHazard -> hazard(e, cfg)
            is HudEvent.Crossed -> {}
        }
    }

    // --------------------------------------------------------------- mapping

    private fun light(color: SignalColor, cfg: HudConfig) {
        when {
            color.canPass && color != SignalColor.UNKNOWN -> { buzz(cfg, longArrayOf(0, 45)); beep(cfg, ToneGenerator.TONE_PROP_ACK, 120); say(cfg, text.t(S.SIG_GREEN)) }
            color == SignalColor.YELLOW -> { buzz(cfg, longArrayOf(0, 40, 70, 40)); beep(cfg, ToneGenerator.TONE_PROP_BEEP, 90); say(cfg, text.t(S.SIG_YELLOW)) }
            color.isRedFamily -> { buzz(cfg, longArrayOf(0, 220)); beep(cfg, ToneGenerator.TONE_PROP_NACK, 220); say(cfg, text.t(S.SIG_RED)) }
            else -> {}
        }
    }

    private fun advice(kind: AdviceKind, lo: Double, hi: Double, cfg: HudConfig) {
        val unit = cfg.unit
        fun band(): String {
            val a = Math.round(unit.fromMps(lo)).toInt(); val b = Math.round(unit.fromMps(hi)).toInt()
            return if (a >= b) "$a" else (if (german) "$a bis $b" else "$a to $b")
        }
        when (kind) {
            AdviceKind.SPEED_UP -> { buzz(cfg, longArrayOf(0, 35, 60, 35, 60, 35)); beep(cfg, ToneGenerator.TONE_PROP_PROMPT, 100); say(cfg, text.t(S.ADV_SPEED_UP) + " " + band()) }
            AdviceKind.SLOW_DOWN -> { buzz(cfg, longArrayOf(0, 180)); beep(cfg, ToneGenerator.TONE_PROP_BEEP2, 120); say(cfg, text.t(S.ADV_SLOW_DOWN) + " " + band()) }
            AdviceKind.HOLD -> { buzz(cfg, longArrayOf(0, 25)); say(cfg, text.t(S.ADV_HOLD)) }
            AdviceKind.STOP -> { buzz(cfg, longArrayOf(0, 120, 80, 120)); beep(cfg, ToneGenerator.TONE_PROP_NACK, 160); say(cfg, text.t(S.ADV_STOP_FAR)) }
            AdviceKind.CLEAR -> { buzz(cfg, longArrayOf(0, 40)); say(cfg, text.t(S.ADV_CLEAR)) }
            else -> {}
        }
    }

    private fun hazard(e: HudEvent.NewHazard, cfg: HudConfig) {
        buzz(cfg, longArrayOf(0, 150, 90, 150, 90, 150))
        beep(cfg, ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 300)
        val what = e.cause?.let { text.cause(it) } ?: text.t(S.AL_HAZARD)
        val dist = if (cfg.unit == SpeedUnit.MPH) "${Math.round(e.distM * 3.28084)} ft" else "${Math.round(e.distM)} m"
        say(cfg, "$what, $dist")
    }

    // ------------------------------------------------------------- primitives

    private fun buzz(cfg: HudConfig, pattern: LongArray) {
        if (!cfg.alertHaptics) return
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        try {
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, -1))
            else @Suppress("DEPRECATION") v.vibrate(pattern, -1)
        } catch (_: Exception) {}
    }

    private fun beep(cfg: HudConfig, type: Int, ms: Int) {
        if (!cfg.alertTones) return
        try { ensureTone()?.startTone(type, ms) } catch (_: Exception) {}
    }

    private fun say(cfg: HudConfig, s: String) {
        if (!cfg.alertSpeech || !ttsReady) return
        try { tts?.speak(s, TextToSpeech.QUEUE_FLUSH, null, "hud") } catch (_: Exception) {}
    }

    fun shutdown() {
        try { tone?.release() } catch (_: Exception) {}
        tone = null
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        tts = null; ttsReady = false
    }
}

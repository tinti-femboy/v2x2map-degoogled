package org.opentrafficmap.receiver.hud.ui

import android.graphics.Color
import org.opentrafficmap.receiver.cits.SignalColor
import org.opentrafficmap.receiver.hud.HudTheme

/** Colours of one HUD theme. All ARGB ints. */
class HudPalette(
    val dark: Boolean,
    val bg: Int,
    val panel: Int,
    val panel2: Int,
    val stroke: Int,
    val text: Int,
    val text2: Int,
    val text3: Int,
    val accent: Int,
    val info: Int,
    val good: Int,
    val warn: Int,
    val bad: Int,
    val sigGreen: Int,
    val sigYellow: Int,
    val sigRed: Int,
    val sigOff: Int,
    val track: Int,
) {
    /** Lamp colour for a signal state. */
    fun lamp(c: SignalColor?): Int = when (c) {
        SignalColor.GREEN, SignalColor.GREEN_PERMISSIVE -> sigGreen
        SignalColor.YELLOW, SignalColor.FLASH_YELLOW -> sigYellow
        SignalColor.RED, SignalColor.RED_AMBER, SignalColor.FLASH_RED -> sigRed
        else -> sigOff
    }

    companion object {
        val DARK = HudPalette(
            dark = true,
            bg = Color.rgb(9, 12, 17), panel = Color.rgb(20, 26, 35), panel2 = Color.rgb(28, 36, 48), stroke = Color.rgb(44, 55, 72),
            text = Color.rgb(236, 241, 247), text2 = Color.rgb(154, 168, 186), text3 = Color.rgb(100, 113, 132),
            accent = Color.rgb(53, 208, 255), info = Color.rgb(96, 140, 255),
            good = Color.rgb(61, 220, 132), warn = Color.rgb(255, 193, 59), bad = Color.rgb(255, 82, 82),
            sigGreen = Color.rgb(46, 230, 107), sigYellow = Color.rgb(255, 210, 31), sigRed = Color.rgb(255, 59, 59),
            sigOff = Color.rgb(74, 85, 101), track = Color.rgb(32, 41, 55),
        )
        val AMOLED = HudPalette(
            dark = true,
            bg = Color.BLACK, panel = Color.rgb(10, 12, 16), panel2 = Color.rgb(18, 22, 29), stroke = Color.rgb(36, 44, 58),
            text = Color.WHITE, text2 = Color.rgb(160, 172, 190), text3 = Color.rgb(98, 110, 128),
            accent = Color.rgb(53, 208, 255), info = Color.rgb(96, 140, 255),
            good = Color.rgb(61, 220, 132), warn = Color.rgb(255, 193, 59), bad = Color.rgb(255, 82, 82),
            sigGreen = Color.rgb(46, 230, 107), sigYellow = Color.rgb(255, 210, 31), sigRed = Color.rgb(255, 59, 59),
            sigOff = Color.rgb(64, 74, 90), track = Color.rgb(24, 30, 40),
        )
        val LIGHT = HudPalette(
            dark = false,
            bg = Color.rgb(241, 244, 249), panel = Color.rgb(255, 255, 255), panel2 = Color.rgb(232, 237, 245), stroke = Color.rgb(205, 213, 226),
            text = Color.rgb(14, 20, 30), text2 = Color.rgb(74, 88, 108), text3 = Color.rgb(125, 138, 157),
            accent = Color.rgb(0, 140, 190), info = Color.rgb(40, 90, 210),
            good = Color.rgb(16, 150, 80), warn = Color.rgb(200, 130, 0), bad = Color.rgb(210, 40, 40),
            sigGreen = Color.rgb(20, 170, 70), sigYellow = Color.rgb(235, 175, 0), sigRed = Color.rgb(220, 40, 40),
            sigOff = Color.rgb(160, 170, 185), track = Color.rgb(222, 228, 238),
        )
        /** Maximum contrast for direct sun: black, white, pure signal colours. */
        val CONTRAST = HudPalette(
            dark = true,
            bg = Color.BLACK, panel = Color.BLACK, panel2 = Color.rgb(30, 30, 30), stroke = Color.WHITE,
            text = Color.WHITE, text2 = Color.rgb(230, 230, 230), text3 = Color.rgb(180, 180, 180),
            accent = Color.rgb(0, 255, 255), info = Color.rgb(120, 170, 255),
            good = Color.rgb(0, 255, 100), warn = Color.rgb(255, 230, 0), bad = Color.rgb(255, 70, 70),
            sigGreen = Color.rgb(0, 255, 90), sigYellow = Color.rgb(255, 230, 0), sigRed = Color.rgb(255, 40, 40),
            sigOff = Color.rgb(110, 110, 110), track = Color.rgb(50, 50, 50),
        )

        /** [ambientDark] decides for [HudTheme.AUTO]. */
        fun of(theme: HudTheme, ambientDark: Boolean = true): HudPalette = when (theme) {
            HudTheme.DARK -> DARK
            HudTheme.LIGHT -> LIGHT
            HudTheme.AMOLED -> AMOLED
            HudTheme.CONTRAST -> CONTRAST
            HudTheme.AUTO -> if (ambientDark) DARK else LIGHT
        }
    }
}

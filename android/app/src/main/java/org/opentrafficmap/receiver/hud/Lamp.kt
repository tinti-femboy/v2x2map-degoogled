package org.opentrafficmap.receiver.hud

import org.opentrafficmap.receiver.cits.SignalColor

/**
 * What the lamp on the "next light" card shows: a colour and the seconds that belong to it.
 *
 * The advice talks about the light the rider will actually meet ("green in 63 s"), which is not always the
 * light that is lit right now (a green that closes in 7 s, long before the rider gets there). The lamp
 * follows the advice so colour, number and wording agree; [ahead] says the lamp is not the live light, so
 * the card can state the live one in words.
 */
class Lamp(
    val color: SignalColor,
    /** Seconds to the next change of this lamp (for red-family: to green). */
    val seconds: Double?,
    val known: Boolean,
    /** The lamp shows the light the rider will meet, which differs from the live signal head. */
    val ahead: Boolean,
) {
    companion object {
        /** The live signal head, with the time until its current phase ends. */
        fun live(fc: SignalForecast) = Lamp(fc.color, fc.remainingS, fc.current?.endS != null, false)
    }
}

/**
 * Lamp for an approach: the live light, unless the advice aims at a green that has not opened yet. Then
 * the lamp shows red with the time until that green, the same number the advice prints.
 */
fun lampFor(adv: Advice, fc: SignalForecast): Lamp {
    val live = fc.color
    val target: Double? = when (adv.kind) {
        AdviceKind.STOP, AdviceKind.WAIT -> adv.nextOpenS
        AdviceKind.HOLD, AdviceKind.SPEED_UP, AdviceKind.SLOW_DOWN -> adv.aimOpensS
        else -> null
    }
    if (target == null || target <= 0.0) return Lamp.live(fc)
    return if (live.isRedFamily) Lamp(live, target, true, false)
    else Lamp(SignalColor.RED, target, true, true)
}

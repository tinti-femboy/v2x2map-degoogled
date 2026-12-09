package org.opentrafficmap.receiver.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opentrafficmap.receiver.cits.SignalColor

/** The lamp on the "next light" card must tell the same story as the advice printed beside it. */
class LampTest {

    private fun phase(c: SignalColor, start: Double?, end: Double?) =
        Phase(if (c.canPass) 6 else 3, c, start, end, end, end, null)

    private fun fc(vararg p: Phase) = SignalForecast(1, p.toList(), 0.0, 0, true)

    private val cfg = HudConfig()

    @Test fun stopWithClosingGreenShowsTheGreenYouWillMeet() {
        // The reported case: green for 7 more seconds, 54 m away at 20 km/h, so that green is gone before we
        // arrive. The advice says STOP and "green in 70 s"; the lamp used to say "green, 7 s".
        val f = fc(phase(SignalColor.GREEN, null, 7.0), phase(SignalColor.RED, 7.0, 70.0), phase(SignalColor.GREEN, 70.0, 100.0))
        val adv = Glosa.advise(54.0, 20.0 / 3.6, f, cfg, null)
        assertEquals(AdviceKind.STOP, adv.kind)
        val lamp = lampFor(adv, f)
        assertEquals(SignalColor.RED, lamp.color)
        assertEquals(adv.nextOpenS!!, lamp.seconds!!, 1e-9)
        assertEquals(70.0, lamp.seconds!!, 1e-9)
        assertTrue("it is not the live head", lamp.ahead)
        assertTrue(lamp.known)
    }

    @Test fun standingAtRedUsesTheAdvicedCountdown() {
        val f = fc(phase(SignalColor.RED, null, 42.0), phase(SignalColor.GREEN, 42.0, 80.0))
        val adv = Glosa.advise(12.0, 0.0, f, cfg, null)
        assertEquals(AdviceKind.WAIT, adv.kind)
        val lamp = lampFor(adv, f)
        assertEquals(SignalColor.RED, lamp.color)
        assertEquals(adv.nextOpenS!!, lamp.seconds!!, 1e-9)
        assertFalse("a red head is already the live head", lamp.ahead)
    }

    @Test fun bandAimedAtTheNextGreenShowsTheCountdownToIt() {
        val f = fc(phase(SignalColor.RED, null, 30.0), phase(SignalColor.GREEN, 30.0, 60.0))
        val adv = Glosa.advise(150.0, 20.0 / 3.6, f, cfg, null)
        assertEquals(AdviceKind.SLOW_DOWN, adv.kind)
        assertEquals(30.0, adv.aimOpensS!!, 1e-9)
        val lamp = lampFor(adv, f)
        assertEquals(SignalColor.RED, lamp.color)
        assertEquals(30.0, lamp.seconds!!, 1e-9)
    }

    @Test fun bandAimedAtTheOpenGreenKeepsTheLiveLamp() {
        val f = fc(phase(SignalColor.GREEN, null, 40.0), phase(SignalColor.RED, 40.0, 90.0))
        val adv = Glosa.advise(100.0, 25.0 / 3.6, f, cfg, null)
        assertTrue(adv.hasBand)
        assertEquals(0.0, adv.aimOpensS!!, 1e-9)
        val lamp = lampFor(adv, f)
        assertEquals(SignalColor.GREEN, lamp.color)
        assertEquals(40.0, lamp.seconds!!, 1e-9)
        assertFalse(lamp.ahead)
    }

    @Test fun redAheadOfAGreenThatWillBeOpenWhenWeGetThere() {
        // Red for 20 s, then green for a long time: the live red is also the light that counts down to our green.
        val f = fc(phase(SignalColor.RED, null, 20.0), phase(SignalColor.GREEN, 20.0, 120.0))
        val adv = Glosa.advise(200.0, 25.0 / 3.6, f, cfg, null)
        val lamp = lampFor(adv, f)
        assertNotNull(lamp.seconds)
        if (adv.hasBand) assertEquals(adv.aimOpensS!!, lamp.seconds!!, 1e-9)
        assertTrue(lamp.color.isRedFamily)
    }

    @Test fun otherAdviceShowsTheLiveHead() {
        val f = fc(phase(SignalColor.YELLOW, null, 3.0), phase(SignalColor.RED, 3.0, 40.0))
        val adv = Glosa.advise(8.0, 6.0, f, cfg, null)
        val lamp = lampFor(adv, f)
        assertEquals(SignalColor.YELLOW, lamp.color)
        assertEquals(3.0, lamp.seconds!!, 1e-9)
        assertFalse(lamp.ahead)
        assertEquals(AdviceKind.NONE, Advice.NONE.kind)
        assertEquals(SignalColor.YELLOW, lampFor(Advice.NONE, f).color)
    }
}

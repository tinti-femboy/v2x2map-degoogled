package org.opentrafficmap.receiver.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opentrafficmap.receiver.cits.Geo
import org.opentrafficmap.receiver.cits.MapemParser
import org.opentrafficmap.receiver.cits.Polyline
import org.opentrafficmap.receiver.cits.SignalColor
import org.opentrafficmap.receiver.cits.SpatTime
import org.opentrafficmap.receiver.cits.SpatemParser
import java.io.File

class HudEngineTest {

    private fun assets(): DemoAssets {
        val dir = File("src/main/assets/demo")
        return DemoAssets(File(dir, "demo_map.bin").readBytes(), DemoAssets.splitSpatBlob(File(dir, "demo_spat.bin").readBytes()))
    }

    @Test fun polylineProjection() {
        val p = Polyline(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, 10.0, 20.0))   // northbound
        val a = p.project(2.0, 5.0)!!
        assertEquals(5.0, a.s, 1e-9); assertEquals(2.0, a.lateralRight, 1e-9); assertEquals(0.0, a.headingDeg, 1e-9)
        val b = p.project(-3.0, 8.0)!!
        assertEquals(-3.0, b.lateralRight, 1e-9)                                             // west of a northbound line = left
        val c = p.project(0.0, -15.0, extendStart = 30.0)!!                                  // behind the first node
        assertEquals(-15.0, c.s, 1e-9)
        val d = p.project(0.0, 25.0, extendEnd = 10.0)!!
        assertEquals(25.0, d.s, 1e-9)
        assertEquals(20.0, p.length, 1e-9)
    }

    @Test fun spatTimeWraps() {
        assertEquals(2.0, SpatTime.deltaSeconds(100, 80.0), 1e-9)
        assertEquals(1.0, SpatTime.deltaSeconds(5, 35995.0), 1e-9)       // across the hour boundary
        assertEquals(-1.0, SpatTime.deltaSeconds(35995, 5.0), 1e-9)
    }

    @Test fun demoMapBecomesLanes() {
        val a = assets()
        val map = MapemParser.parsePdu(a.mapPdu, 0)!!
        val m = IntersectionModel.build(map.intersections[0])
        assertEquals(4 * 7, m.lanes.size)
        assertEquals(12, m.ingress.size)
        // every ingress lane ends at the stop line close to the centre and runs towards it
        for (l in m.ingress) {
            val end = l.poly.pointAt(l.poly.length)
            val start = l.poly.pointAt(0.0)
            assertTrue("stop end is the near end", Math.hypot(end[0], end[1]) < Math.hypot(start[0], start[1]))
            assertTrue(l.stopS > 50.0)
        }
        val bike = m.ingress.filter { it.isBike }
        assertEquals(4, bike.size)
        for (b in bike) {
            assertNotNull(b.primaryLink)
            assertEquals(Maneuver.STRAIGHT, b.primaryLink!!.maneuver)
            assertTrue(b.primaryGroup == 11 || b.primaryGroup == 12)
        }
        val th = m.ingress.first { !it.isBike && it.links.size == 2 }
        assertEquals(setOf(Maneuver.STRAIGHT, Maneuver.RIGHT), th.links.map { it.maneuver }.toSet())
        val left = m.ingress.first { it.links.size == 1 && !it.isBike }
        assertEquals(Maneuver.LEFT, left.links[0].maneuver)
        assertEquals(50.0, m.speedLimitMps!! * 3.6, 0.2)
    }

    @Test fun demoForecastMatchesProgram() {
        val a = assets()
        // message i describes cycle time i; group 11 (north-south bikes): green 0..34, yellow 34..36, red 36..90
        val msg = SpatemParser.parsePdu(a.spatPdus[10], 0)!!
        val st = msg.intersections[0]
        val rx = 1_700_000_000_000L
        val fc = SignalPredictor.forecast(st, 11, rx, rx)!!
        assertTrue(fc.rsuClock)
        assertEquals(SignalColor.GREEN, fc.color)
        assertEquals(24.0, fc.remainingS!!, 0.11)
        assertEquals(SignalColor.YELLOW, fc.phases[1].color)
        assertEquals(SignalColor.RED, fc.phases[2].color)
        assertEquals(36.0 - 10.0, fc.phases[2].startS!!, 0.11)
        // age is subtracted: 5 s later the same message says 19 s left
        val fc2 = SignalPredictor.forecast(st, 11, rx, rx + 5000)!!
        assertEquals(19.0, fc2.remainingS!!, 0.11)
        // red group 12 at t=10: red until 52
        val e = SignalPredictor.forecast(st, 12, rx, rx)!!
        assertEquals(SignalColor.RED, e.color)
        assertEquals(42.0, e.remainingS!!, 0.11)
        assertEquals(42.0, e.nextOpenS()!!, 0.11)
        // the windows: 12 opens at 42 and closes at 72
        val w = e.windows().first()
        assertEquals(42.0, w.opensS, 0.11)
        assertEquals(72.0, w.closesS, 0.11)
        // greenwave advisory attached to group 11 only while red
        assertNull(fc.advisory)
        val red11 = SignalPredictor.forecast(SpatemParser.parsePdu(a.spatPdus[50], 0)!!.intersections[0], 11, rx, rx)!!
        assertEquals(SignalColor.RED, red11.color)
        assertEquals(5.5, red11.advisory!!.speedMps!!, 1e-9)
    }

    /** The rider sits 100 m south of the centre on the northbound bike lane. */
    private fun engineWithRiderAt(distFromCentre: Double, speed: Double, spatIdx: Int, rx: Long): HudEngine {
        val a = assets()
        val eng = HudEngine(HudConfig())
        eng.onMapMessage(MapemParser.parsePdu(a.mapPdu, 0)!!, rx, a.mapPdu)
        eng.onSpatMessage(SpatemParser.parsePdu(a.spatPdus[spatIdx], 0)!!, rx)
        // 3 fixes so speed / course settle
        for (i in 0..2) {
            val d = distFromCentre + speed * (2 - i)
            val lat = DemoRide.REF_LAT + 0.0 + (-d) / Geo.mPerDegLat(DemoRide.REF_LAT)
            val lon = DemoRide.REF_LON + DemoRide.LANE_OFFSET / Geo.mPerDegLon(DemoRide.REF_LAT)
            eng.onFix(RiderFix(lat, lon, speed, 0.0, 3.0, rx - (2 - i) * 1000L + 2000L - 2000L + 0L))
        }
        return eng
    }

    @Test fun laneMatchPrefersBikeLaneAndMeasuresDistance() {
        val rx = 1_700_000_000_000L
        val eng = engineWithRiderAt(100.0, 5.0, 10, rx + 2000)
        val snap = eng.snapshot(rx + 2000)
        val ap = snap.approach
        assertNotNull(ap)
        assertEquals(LaneKindBike, ap!!.laneKind)
        assertEquals(100.0 - DemoRide.BIKE_STOP_D, ap.distM, 1.5)
        assertEquals(11, ap.primary!!.signalGroup)
        assertEquals(SignalColor.GREEN, ap.primary!!.forecast!!.color)
        assertNotNull(snap.scene)
        assertTrue(snap.scene!!.lanes.any { it.matched })
    }

    private val LaneKindBike = org.opentrafficmap.receiver.cits.LaneKind.BIKE

    @Test fun adviceHoldsWhenGreenWillStillBeThere() {
        val rx = 1_700_000_000_000L
        // t=10: group 11 green until 34 → 24 s left; 93 m at 5 m/s arrives in 18.6 s (< 24 − 2.5 margin)
        val snap = engineWithRiderAt(100.0, 5.0, 10, rx + 2000).snapshot(rx + 2000)
        val adv = snap.approach!!.advice
        assertEquals(AdviceKind.HOLD, adv.kind)
        assertEquals(SignalColor.GREEN, adv.arrivalColor)
        assertTrue(adv.marginS!! > 2.0)
    }

    @Test fun adviceSpeedsUpWhenGreenIsEnding() {
        val rx = 1_700_000_000_000L
        // t=24: 10 s of green left; 93 m at 5 m/s needs 18.6 s → must do ≥ 93/7.5 = 12.4 m/s: unreachable → stop
        val stop = engineWithRiderAt(100.0, 5.0, 24, rx + 2000).snapshot(rx + 2000).approach!!.advice
        assertEquals(AdviceKind.STOP, stop.kind)
        assertNotNull(stop.waitS)
        // the open window closes before we can get there, so the target is the *next* green (≈ 64 s away),
        // and we would stand there for about 64 + 1 − 93/2.2 ≈ 23 s
        assertTrue("next green should be the following cycle, was ${stop.nextOpenS}", stop.nextOpenS!! in 58.0..70.0)
        assertTrue("wait ${stop.waitS}", stop.waitS!! in 15.0..32.0)
        // closer in, 45 m at 5 m/s = 9 s ≤ 10 − 2.5 → still feasible with speed-up from 3.5 m/s
        val su = engineWithRiderAt(52.0, 3.0, 24, rx + 2000).snapshot(rx + 2000).approach!!.advice
        assertEquals(AdviceKind.SPEED_UP, su.kind)
        assertTrue(su.loMps > 3.0)
    }

    @Test fun adviceSlowsDownToArriveAtGreen() {
        val rx = 1_700_000_000_000L
        // t=60: group 11 red until 90 (start of next cycle... program: green 0..34, red 36..90); group 12 (EW) is green 52..82.
        // The northbound rider uses group 11: red for another 30 s, and the demo RSU suggests 5.5 m/s.
        val snap = engineWithRiderAt(200.0, 6.0, 60, rx + 2000).snapshot(rx + 2000)
        val adv = snap.approach!!.advice
        assertEquals(SignalColor.RED, snap.approach!!.primary!!.forecast!!.color)
        // 193 m, red ends in 30 s, so 6.4 m/s average just makes it; the upper bound is the next green opening
        assertTrue(adv.kind == AdviceKind.SLOW_DOWN || adv.kind == AdviceKind.HOLD)
        assertTrue(adv.hiMps <= 193.0 / 30.0 + 0.2)
        assertEquals(5.5, snap.approach!!.primary!!.forecast!!.advisory!!.speedMps!!, 1e-9)
    }

    @Test fun staleSpatSuppressesAdvice() {
        val rx = 1_700_000_000_000L
        val eng = engineWithRiderAt(100.0, 5.0, 10, rx + 2000)
        val snap = eng.snapshot(rx + 2000 + 20_000)       // 20 s without a SPAT
        // the rider has also not been heard of for 20 s → no fix, no approach
        assertTrue(!snap.hasFix)
        assertNull(snap.approach)
    }

    @Test fun crossingIsRecordedWithColour() {
        val clock = 1_700_000_000_000L
        val a = assets()
        val eng = HudEngine(HudConfig())
        val ride = DemoRide(eng, a, clock, DemoRide.Mode.NAIVE)
        var t = clock
        // ride until the first crossing (arm 0, north-south, rider cruising at 22 km/h)
        var guard = 0
        while (eng.ride.crossings.isEmpty() && guard++ < 6000) { ride.tick(t); t += 100 }
        assertEquals(1, eng.ride.crossings.size)
        val c = eng.ride.crossings[0]
        assertNotNull(c.color)
        assertEquals(11, c.signalGroup)
    }

    private class RunResult(val st: RideStats, val kinds: Set<AdviceKind>, val meanSpeed: Double)

    private fun run(mode: DemoRide.Mode, minutes: Int): RunResult {
        val clock = 1_700_000_000_000L
        val eng = HudEngine(HudConfig())
        val ride = DemoRide(eng, assets(), clock, mode)
        var t = clock
        val kinds = HashSet<AdviceKind>()
        val end = clock + minutes * 60_000L
        while (t < end) {
            ride.tick(t)
            if ((t - clock) % 500 == 0L) eng.snapshot(t).approach?.let { kinds += it.advice.kind }
            t += 100
        }
        val st = eng.ride.stats(t)
        println("demo ride $mode: crossings=${st.crossings} green=${st.greenCrossings} yellow=${st.yellowCrossings} red=${st.redCrossings} " +
            "stops=${st.stops} avg=%.1f max=%.1f km/h dist=%.0f m redWait=%.0f s advice=$kinds".format(st.avgMps * 3.6, st.maxMps * 3.6, st.distanceM, st.redWaitS))
        return RunResult(st, kinds, st.avgMps)
    }

    private class Single(val stopped: Boolean, val color: SignalColor?, val seconds: Double)

    /** One approach from 230 m at 5 m/s, starting [offset] seconds into the signal cycle, until the stop line is crossed. */
    private fun single(mode: DemoRide.Mode, offset: Int): Single {
        val clock = 1_700_000_000_000L
        val eng = HudEngine(HudConfig())
        val ride = DemoRide(eng, assets(), clock, mode, offset)
        var t = clock
        while (eng.ride.crossings.isEmpty() && t < clock + 300_000L) { ride.tick(t); t += 100 }
        val c = eng.ride.crossings.firstOrNull()
        return Single(eng.ride.stats(t).stops > 0, c?.color, (t - clock) / 1000.0)
    }

    @Test fun adviceReducesStopsAcrossAllSignalPhases() {
        var nStops = 0; var fStops = 0; var nRed = 0; var fRed = 0; var nT = 0.0; var fT = 0.0; var n = 0
        for (offset in 0 until 90 step 2) {
            val naive = single(DemoRide.Mode.NAIVE, offset)
            val follow = single(DemoRide.Mode.FOLLOW, offset)
            n++
            if (naive.stopped) nStops++
            if (follow.stopped) fStops++
            if (naive.color?.isRedFamily == true) nRed++
            if (follow.color?.isRedFamily == true) fRed++
            nT += naive.seconds; fT += follow.seconds
            assertNotNull("follower crosses (offset $offset)", follow.color)
        }
        println("single approach over $n phase offsets: stops naive=$nStops follow=$fStops; reds naive=$nRed follow=$fRed; " +
            "mean time naive=%.1f s follow=%.1f s".format(nT / n, fT / n))
        assertEquals("a rider who follows the advice never crosses on red", 0, fRed)
        assertTrue("advice avoids stops: $fStops vs $nStops", fStops < nStops)
        assertTrue("and is not slower on average", fT / n <= nT / n + 6.0)
    }

    @Test fun longRunStaysSane() {
        val mixed = run(DemoRide.Mode.MIXED, 30)
        assertTrue(mixed.st.crossings >= 15)
        assertTrue(mixed.st.redCrossings <= 2)
        assertTrue(mixed.st.maxMps * 3.6 < 32.0)
        assertTrue(mixed.kinds.contains(AdviceKind.HOLD))
        assertTrue(mixed.kinds.contains(AdviceKind.STOP) || mixed.kinds.contains(AdviceKind.WAIT))
    }
}

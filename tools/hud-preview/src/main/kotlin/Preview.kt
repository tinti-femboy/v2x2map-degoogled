package preview

import android.graphics.Canvas
import org.opentrafficmap.receiver.Frame
import org.opentrafficmap.receiver.ItsG5Decoder.MsgType
import org.opentrafficmap.receiver.cits.Geo
import org.opentrafficmap.receiver.cits.MapemParser
import org.opentrafficmap.receiver.cits.SpatemParser
import org.opentrafficmap.receiver.hud.AdviceKind
import org.opentrafficmap.receiver.hud.DemoAssets
import org.opentrafficmap.receiver.hud.DemoRide
import org.opentrafficmap.receiver.hud.HudConfig
import org.opentrafficmap.receiver.hud.HudEngine
import org.opentrafficmap.receiver.hud.HudSnapshot
import org.opentrafficmap.receiver.hud.HudTheme
import org.opentrafficmap.receiver.hud.RiderFix
import org.opentrafficmap.receiver.hud.ui.HudPalette
import org.opentrafficmap.receiver.hud.ui.HudRenderer
import org.opentrafficmap.receiver.hud.ui.HudText
import org.opentrafficmap.receiver.hud.ui.UiState
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

private const val T0 = 1_700_000_000_000L

private fun assets(): DemoAssets {
    val dir = File("../../android/app/src/main/assets/demo")
    return DemoAssets(File(dir, "demo_map.bin").readBytes(), DemoAssets.splitSpatBlob(File(dir, "demo_spat.bin").readBytes()))
}

class Moment(val engine: HudEngine, val ride: DemoRide, val nowMs: Long) {
    fun snap(cfg: HudConfig? = null): HudSnapshot {
        if (cfg != null) engine.config = cfg
        return engine.snapshot(nowMs)
    }
}

/** Runs the demo rider until [pred] holds on the live snapshot (or [maxS] seconds pass). */
fun runUntil(mode: DemoRide.Mode, offset: Int, maxS: Int, cfg: HudConfig = HudConfig(), pred: (HudSnapshot) -> Boolean): Moment? {
    val eng = HudEngine(cfg)
    val ride = DemoRide(eng, assets(), T0, mode, offset)
    var t = T0
    while (t < T0 + maxS * 1000L) {
        ride.tick(t)
        if ((t - T0) % 200 == 0L && pred(eng.snapshot(t))) return Moment(eng, ride, t)
        t += 100
    }
    return null
}

fun runFor(mode: DemoRide.Mode, offset: Int, seconds: Int, cfg: HudConfig = HudConfig()): Moment {
    val eng = HudEngine(cfg)
    val ride = DemoRide(eng, assets(), T0, mode, offset)
    var t = T0
    while (t < T0 + seconds * 1000L) { ride.tick(t); t += 100 }
    return Moment(eng, ride, t)
}


/**
 * A rider on arm 0 of the demo junction that holds a constant [speedMps] (0 = parked) from [startD] metres before the
 * junction centre while the demo signal programme runs, shifted by [offsetS] seconds. Lets a scenario pick exactly the
 * moment of the signal cycle it wants to look at, which the self-braking [DemoRide] rider does not.
 */
fun cruise(speedMps: Double, startD: Double, offsetS: Int, seconds: Int, cfg: HudConfig = HudConfig()): Moment {
    val a = assets()
    val spat = a.spatPdus.map { SpatemParser.parsePdu(it, 0) }
    val map = MapemParser.parsePdu(a.mapPdu, 0)
    val eng = HudEngine(cfg)
    var seq = 0L
    val ref = DemoRide.REF_LAT to DemoRide.REF_LON
    fun frame(now: Long, type: MsgType, sp: org.opentrafficmap.receiver.cits.SpatMessage? = null, mp: org.opentrafficmap.receiver.cits.MapMessage? = null, pdu: ByteArray? = null) =
        Frame(seq++, now / 1000, (now % 1000) * 1000, ByteArray(0), null, type, 9001L, 15, ref, null, null, secured = true, spat = sp, mapMsg = mp, mapPdu = pdu)
    eng.onFrame(frame(T0, MsgType.MAPEM, mp = map, pdu = a.mapPdu), T0)
    var d = startD
    for (k in 0..seconds) {
        val now = T0 + k * 1000L
        spat[(k + offsetS) % spat.size]?.let { eng.onFrame(frame(now, MsgType.SPATEM, sp = it), now) }
        val x = DemoRide.LANE_OFFSET
        val y = -d
        eng.onFix(RiderFix(DemoRide.REF_LAT + y / Geo.mPerDegLat(DemoRide.REF_LAT), DemoRide.REF_LON + x / Geo.mPerDegLon(DemoRide.REF_LAT),
            speedMps, 0.0, 3.0, now))
        d -= speedMps
    }
    return Moment(eng, DemoRide(eng, a, T0), T0 + seconds * 1000L)
}

/** First moment (over cycle offsets, speeds) at which a constant-speed rider is [distM] from the junction centre and [pred] holds. */
fun findCruise(speeds: List<Double>, startD: Double, endD: Double, pred: (HudSnapshot) -> Boolean): Moment? {
    for (v in speeds) for (off in 0 until 90 step 3) {
        val secs = if (v < 0.1) 12 else ((startD - endD) / v).toInt()
        val m = cruise(v, startD, off, secs)
        if (pred(m.engine.snapshot(m.nowMs))) return m
    }
    return null
}

/** Set from the command line: `<outdir> [scenario] [THEME] [de]`. */
var previewTheme = HudTheme.DARK
var previewGerman = false

/** Returns whether the frame contains something that moves, i.e. whether the Android view would keep redrawing. */
fun render(file: File, snap: HudSnapshot?, page: Int, w: Int, h: Int, density: Float, theme: HudTheme = previewTheme, demo: Boolean = true, german: Boolean = previewGerman, animMs: Long = -1L, mapBehind: Boolean = false, wallMs: Long = -1L): Boolean {
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    val c = Canvas(img)
    if (mapBehind) fakeMap(c, w, h, snap?.courseDeg ?: 0.0)
    val r = HudRenderer(density, HudText.of(german))
    r.draw(c, w.toFloat(), h.toFloat(), snap, UiState(page, demo, HudPalette.of(theme), animMs, wallMs, mapBehind))
    c.dispose()
    ImageIO.write(img, "png", file)
    println("wrote $file")
    return r.animating
}

/**
 * Stands in for the MapLibre map that lies behind the HUD on a phone: a street grid turned to the heading, drawn
 * before the HUD. Where the HUD does not paint (the cut-out radar disc) it stays visible, through the veil.
 */
fun fakeMap(c: Canvas, w: Int, h: Int, headingDeg: Double) {
    val p = android.graphics.Paint()
    p.color = 0xFF2B3A33.toInt(); c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    c.save()
    c.rotate((-headingDeg).toFloat(), w / 2f, h / 2f)
    val roadPaint = android.graphics.Paint().also { it.style = android.graphics.Paint.Style.STROKE }
    var x = -w * 1.0f
    while (x < w * 2f) {
        val major = ((x / 90f).toInt() % 3 == 0)
        roadPaint.color = if (major) 0xFFE8D9A0.toInt() else 0xFFB9C4CC.toInt(); roadPaint.strokeWidth = if (major) 10f else 5f
        c.drawLine(x, -h * 1.0f, x + 40f, h * 2f, roadPaint); x += 90f
    }
    var y = -h * 1.0f
    while (y < h * 2f) {
        roadPaint.color = 0xFFB9C4CC.toInt(); roadPaint.strokeWidth = 5f
        c.drawLine(-w * 1.0f, y, w * 2f, y + 30f, roadPaint); y += 110f
    }
    p.color = 0xFF5C7A9E.toInt(); c.drawRect(w * 0.55f, h * 0.62f, w * 0.85f, h * 0.7f, p)   // a pond
    c.restore()
}

fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val out = File(args.getOrNull(0) ?: "build/previews").also { it.mkdirs() }
    val only = args.getOrNull(1)?.takeIf { it != "all" }
    args.getOrNull(2)?.let { n -> previewTheme = HudTheme.valueOf(n.uppercase()) }
    previewGerman = args.getOrNull(3) == "de"
    fun want(n: String) = only == null || only == n
    if (only == "dump") {
        val a = assets()
        val rx = T0
        for (idx in listOf(0, 10, 24, 40, 60, 80)) {
            val st = org.opentrafficmap.receiver.cits.SpatemParser.parsePdu(a.spatPdus[idx], 0)!!
            val fc = org.opentrafficmap.receiver.hud.SignalPredictor.forecast(st.intersections.first(), 11, rx, rx)!!
            println("idx=$idx group 11: " + fc.phases.joinToString(" | ") { "${it.color} start=${it.startS} end=${it.endS} [${it.endMinS},${it.endMaxS}]" })
            println("   windows=" + fc.windows().joinToString { "(${it.opensS}..${it.closesS} ${it.color})" })
        }
        return
    }
    val density = 2.75f
    val pw = 1080; val ph = 2200

    fun hold(name: String, mode: DemoRide.Mode, offset: Int, maxS: Int, pred: (HudSnapshot) -> Boolean) {
        if (!want(name)) return
        val m = runUntil(mode, offset, maxS, pred = pred)
        if (m == null) { println("scenario $name not reached"); return }
        val s = m.snap()
        render(File(out, "ride-$name.png"), s, 0, pw, ph, density)
        render(File(out, "ride-$name-land.png"), s, 0, ph, pw, density)
    }
    hold("hold", DemoRide.Mode.FOLLOW, 0, 160) { it.approach?.advice?.kind == AdviceKind.HOLD && it.approach.distM < 120 }
    fun found(name: String, m: Moment?, page: Int = 0) {
        if (!want(name)) return
        if (m == null) { println("scenario $name not reached"); return }
        val snap = m.engine.snapshot(m.nowMs)
        render(File(out, "ride-$name.png"), snap, page, pw, ph, density)
        render(File(out, "ride-$name-land.png"), snap, page, ph, pw, density)
    }
    // constant-speed riders at a chosen point of the signal programme
    if (want("slow")) found("slow", findCruise(listOf(6.1, 7.0, 5.0), 230.0, 110.0) { it.approach?.advice?.kind == AdviceKind.SLOW_DOWN })
    if (want("speedup")) found("speedup", findCruise(listOf(5.0, 6.1, 4.0), 230.0, 110.0) { it.approach?.advice?.kind == AdviceKind.SPEED_UP })
    hold("stop", DemoRide.Mode.NAIVE, 0, 160) { it.approach?.advice?.kind == AdviceKind.STOP && it.approach.distM < 70 }
    hold("wait", DemoRide.Mode.NAIVE, 0, 200) { it.approach?.advice?.kind == AdviceKind.WAIT }
    // a queued rider (parked 14 m before the line) while the light is green, and one at the line while it is red
    if (want("go")) found("go", findCruise(listOf(0.0), 22.0, 22.0) { it.approach?.advice?.kind == AdviceKind.GO })
    if (want("line")) found("line", findCruise(listOf(0.0), 8.5, 8.5) { it.approach?.advice?.kind == AdviceKind.NONE && it.approach.primary?.forecast?.color?.isRedFamily == true })
    // analysis + V2X pages after a few minutes of riding (mixed advice-following and naive laps)
    if (want("pages")) {
        val m = runFor(DemoRide.Mode.MIXED, 0, 300)
        val s = m.engine.snapshot(m.nowMs)
        for (page in 1..2) {
            render(File(out, "page$page.png"), s, page, pw, ph, density)
            render(File(out, "page$page-land.png"), s, page, ph, pw, density)
        }
    }
    if (want("approach")) {
        // analysis page while an approach is active
        val m = runUntil(DemoRide.Mode.MIXED, 0, 400) { it.approach != null && it.approach.distM in 40.0..60.0 && it.ride.crossings >= 2 }
        if (m != null) {
            val s = m.snap()
            render(File(out, "page1-approach.png"), s, 1, pw, ph, density)
            render(File(out, "page2-approach.png"), s, 2, pw, ph, density)
        } else println("approach scenario not reached")
    }
    // the V2X page with the map behind the radar (the map is a stand-in here), the same without it, and German
    if (want("radar")) {
        val m = runFor(DemoRide.Mode.MIXED, 0, 300)
        val s = m.engine.snapshot(m.nowMs)
        for (map in listOf(false, true)) {
            val tag = if (map) "map" else "plain"
            render(File(out, "radar-$tag.png"), s, 2, pw, ph, density, mapBehind = map, animMs = 1000L)
            render(File(out, "radar-$tag-land.png"), s, 2, ph, pw, density, mapBehind = map, animMs = 1000L)
        }
        render(File(out, "radar-map-de.png"), s, 2, pw, ph, density, german = true, mapBehind = true, animMs = 1000L)
    }
    if (want("idle")) {
        val eng = HudEngine(HudConfig())
        render(File(out, "ride-idle.png"), eng.snapshot(T0), 0, pw, ph, density)
    }
    // The searching pulse and the radar sweep run off the display's frame clock (animMs), not the snapshot's 10 Hz clock.
    if (want("anim")) {
        val idle = HudEngine(HudConfig()).snapshot(T0)
        fun px(f: File) = ImageIO.read(f)
        var prev: BufferedImage? = null
        for (t in listOf(0L, 400L, 800L, 1200L, 1600L)) {
            val f = File(out, "anim-idle-$t.png")
            val moving = render(f, idle, 0, pw, ph, density, animMs = t)
            check(moving) { "idle scene must request per-frame redraws" }
            val img = px(f)
            prev?.let { p -> check(!sameImage(p, img)) { "idle pulse did not move between frames (t=$t)" } }
            prev = img
        }
        // the same snapshot clock, different frame clocks -> different pictures (the pulse is not tied to the 10 Hz tick)
        check(render(File(out, "anim-radar.png"), idle, 2, pw, ph, density, animMs = 1000L)) { "radar page must request per-frame redraws" }
        // a quiet page (analysis charts) must not keep the display busy
        check(!render(File(out, "anim-analysis.png"), idle, 1, pw, ph, density, animMs = 1000L)) { "analysis page must not animate" }
        val m = findCruise(listOf(0.0), 22.0, 22.0) { it.approach?.advice?.kind == AdviceKind.GO }
        if (m != null) check(!render(File(out, "anim-approach.png"), m.snap(), 0, pw, ph, density, animMs = 1000L)) { "an approach scene is static and must not animate" }
        else println("approach for the static check not reached")
        println("anim: OK")
    }
}

private fun sameImage(a: BufferedImage, b: BufferedImage): Boolean {
    if (a.width != b.width || a.height != b.height) return false
    for (y in 0 until a.height) for (x in 0 until a.width) if (a.getRGB(x, y) != b.getRGB(x, y)) return false
    return true
}

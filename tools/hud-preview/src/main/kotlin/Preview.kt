package preview

import android.graphics.Canvas
import org.opentrafficmap.receiver.hud.AdviceKind
import org.opentrafficmap.receiver.hud.DemoAssets
import org.opentrafficmap.receiver.hud.DemoRide
import org.opentrafficmap.receiver.hud.HudConfig
import org.opentrafficmap.receiver.hud.HudEngine
import org.opentrafficmap.receiver.hud.HudSnapshot
import org.opentrafficmap.receiver.hud.HudTheme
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

fun render(file: File, snap: HudSnapshot?, page: Int, w: Int, h: Int, density: Float, theme: HudTheme = HudTheme.DARK, demo: Boolean = true, german: Boolean = false) {
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    val c = Canvas(img)
    val r = HudRenderer(density, HudText.of(german))
    r.draw(c, w.toFloat(), h.toFloat(), snap, UiState(page, demo, HudPalette.of(theme)))
    c.dispose()
    ImageIO.write(img, "png", file)
    println("wrote $file")
}

fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val out = File(args.getOrNull(0) ?: "build/previews").also { it.mkdirs() }
    val only = args.getOrNull(1)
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
    hold("slow", DemoRide.Mode.FOLLOW, 0, 160) { it.approach?.advice?.kind == AdviceKind.SLOW_DOWN && it.approach.distM < 150 }
    hold("speedup", DemoRide.Mode.FOLLOW, 0, 160) { it.approach?.advice?.kind == AdviceKind.SPEED_UP && it.approach.distM < 150 }
    hold("stop", DemoRide.Mode.NAIVE, 0, 160) { it.approach?.advice?.kind == AdviceKind.STOP && it.approach.distM < 70 }
    hold("wait", DemoRide.Mode.NAIVE, 0, 200) { it.approach?.advice?.kind == AdviceKind.WAIT }
    hold("go", DemoRide.Mode.NAIVE, 0, 240) { it.approach?.advice?.kind == AdviceKind.GO }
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
    if (want("idle")) {
        val eng = HudEngine(HudConfig())
        render(File(out, "ride-idle.png"), eng.snapshot(T0), 0, pw, ph, density)
    }
}

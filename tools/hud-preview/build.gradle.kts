// Renders the cycling HUD to PNG on a plain JVM, without a phone or emulator.
//
// The HUD sources under android/app/src/main/java/.../hud and .../cits are compiled unchanged against a small
// Graphics2D-backed stand-in for android.graphics (src/main/kotlin/android/graphics). Android-only classes
// (hud/android, activities) are left out.
//
//   gradle -p tools/hud-preview run --args="/some/output/dir"

plugins {
    kotlin("jvm") version "1.9.22"
    application
}

val appSrc = rootDir.resolve("../../android/app/src/main/java/org/opentrafficmap/receiver")

val collectHudSources by tasks.registering(Sync::class) {
    from(appSrc) {
        include("hud/*.kt", "hud/ui/**/*.kt", "cits/*.kt")
        include("Frame.kt", "ItsG5Decoder.kt", "SpatTemParser.kt", "DenmParser.kt")
        into("org/opentrafficmap/receiver")
    }
    into(layout.buildDirectory.dir("collected-sources"))
}

kotlin {
    sourceSets["main"].kotlin.srcDir(collectHudSources)
}

application {
    mainClass.set("preview.PreviewKt")
    applicationDefaultJvmArgs = listOf("-Djava.awt.headless=true")
}

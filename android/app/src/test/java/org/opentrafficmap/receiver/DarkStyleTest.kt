package org.opentrafficmap.receiver

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DarkStyleTest {

    private fun c(s: String) = DarkStyle.parseColor(s)!!
    private fun lightness(s: String) = DarkStyle.toHsl(c(s)).l
    private fun dark(s: String, role: DarkStyle.Role) = DarkStyle.recolor(c(s), role)
    private fun darkL(s: String, role: DarkStyle.Role) = DarkStyle.toHsl(dark(s, role)).l

    private fun style(vararg layers: String, extra: String = "") =
        """{"version":8,"sources":{},"layers":[${layers.joinToString(",")}]$extra}"""

    private fun layer(id: String, type: String, paint: String) = """{"id":"$id","type":"$type","paint":$paint}"""

    private fun darkened(json: String, base: String? = null): JSONObject = JSONObject(DarkStyle.darken(json, base)!!)

    private fun paint(style: JSONObject, layerId: String): JSONObject {
        val layers = style.getJSONArray("layers")
        for (i in 0 until layers.length()) if (layers.getJSONObject(i).getString("id") == layerId) return layers.getJSONObject(i).getJSONObject("paint")
        error("no layer $layerId")
    }

    // ------------------------------------------------------------------ colour syntax

    @Test fun parsesCssColours() {
        assertEquals(1.0, c("#fff").r, 1e-9)
        assertEquals(1.0, c("#FFFFFF").g, 1e-9)
        assertEquals(0.5, c("#ffffff80").a, 0.01)
        assertEquals(0.0, c("#0000").a, 1e-9)
        assertEquals(1.0, c("rgb(255, 0, 0)").r, 1e-9)
        assertEquals(0.5, c("rgba(0, 0, 0, 0.5)").a, 1e-9)
        assertEquals(0.3, c("rgba(0,0,0,.3)").a, 1e-9)
        assertEquals(0.5, c("rgb(50%, 0%, 0%)").r, 1e-9)
        val green = c("hsl(120, 100%, 50%)")
        assertEquals(0.0, green.r, 1e-9); assertEquals(1.0, green.g, 1e-9)
        assertEquals(1.0, c("white").b, 1e-9)
        assertEquals(0.0, c("transparent").a, 1e-9)
    }

    @Test fun nonColoursAreNotColours() {
        for (s in listOf("", "{name}", "#12", "#ggg", "notacolour", "rgb(10,20)", "rgb(a,b,c)", "hsl(1)", "forest", "kind"))
            assertNull("'$s' is not a colour", DarkStyle.parseColor(s))
    }

    @Test fun hslRoundTrips() {
        for (s in listOf("#f2efe9", "#a5c8e8", "#f4a460", "#9e8fb5", "#000000", "#ffffff", "#808080")) {
            val back = DarkStyle.fromHsl(DarkStyle.toHsl(c(s)).h, DarkStyle.toHsl(c(s)).s, DarkStyle.toHsl(c(s)).l, 1.0)
            assertEquals(DarkStyle.format(c(s)), DarkStyle.format(back))
        }
    }

    @Test fun formatKeepsAlphaCompact() {
        assertEquals("rgba(255,0,0,1)", DarkStyle.format(c("#f00")))
        assertEquals("rgba(0,0,0,0.5)", DarkStyle.format(c("rgba(0,0,0,0.5)")))
        assertEquals("rgba(0,0,0,0)", DarkStyle.format(c("transparent")))
    }

    // ------------------------------------------------------------------ what each role turns into

    @Test fun landBecomesNearBlackAndAlphaSurvives() {
        assertTrue(darkL("#f2efe9", DarkStyle.Role.SURFACE) < 0.12)
        assertEquals(0.4, dark("rgba(255,255,255,0.4)", DarkStyle.Role.SURFACE).a, 1e-9)
    }

    @Test fun waterStaysBlueAndGreenStaysGreen() {
        val water = dark("#a5c8e8", DarkStyle.Role.SURFACE)
        assertTrue(water.b > water.r && water.b > water.g * 0.9)
        val park = dark("#cfe5b8", DarkStyle.Role.SURFACE)
        assertTrue(park.g > park.r && park.g > park.b)
    }

    @Test fun buildingsComeOutLighterThanLand() {
        // by day a building is darker than the land around it; the dark map keeps them apart the other way round
        assertTrue(darkL("#d9d3c8", DarkStyle.Role.SURFACE) > darkL("#f2efe9", DarkStyle.Role.SURFACE) + 0.03)
    }

    @Test fun roadsStayLighterThanLandAndKeepTheirHierarchy() {
        val land = darkL("#f2efe9", DarkStyle.Role.SURFACE)
        val minor = darkL("#ffffff", DarkStyle.Role.LINE)
        val casing = darkL("#c9c3b8", DarkStyle.Role.LINE)
        val major = dark("#f4a460", DarkStyle.Role.LINE)
        assertTrue("roads must be lighter than land", minor > land + 0.15)
        assertTrue("fill lighter than its casing", minor > casing)
        assertTrue("major roads keep their hue", major.r > major.b * 2)
        assertTrue(DarkStyle.toHsl(major).s > DarkStyle.toHsl(dark("#ffffff", DarkStyle.Role.LINE)).s + 0.3)
    }

    @Test fun textIsLightAndHaloIsDark() {
        assertTrue(darkL("#333333", DarkStyle.Role.TEXT) > 0.7)
        assertTrue(darkL("#000000", DarkStyle.Role.TEXT) > 0.85)
        assertTrue(darkL("#5d60be", DarkStyle.Role.TEXT) > 0.5)            // coloured labels stay readable
        assertTrue(darkL("#ffffff", DarkStyle.Role.HALO) < 0.1)
        assertEquals(0.8, dark("rgba(255,255,255,0.8)", DarkStyle.Role.HALO).a, 1e-9)
    }

    @Test fun everyRoleStaysInItsBand() {
        var i = 0
        while (i <= 255) {
            val hex = "#%02x%02x%02x".format(i, 255 - i, (i * 7) % 256)
            assertTrue(darkL(hex, DarkStyle.Role.SURFACE) in 0.04..0.61)
            assertTrue(darkL(hex, DarkStyle.Role.LINE) in 0.11..0.35)
            assertTrue(darkL(hex, DarkStyle.Role.TEXT) in 0.49..0.93)
            assertTrue(darkL(hex, DarkStyle.Role.HALO) in 0.04..0.31)
            i += 5
        }
    }

    // ------------------------------------------------------------------ whole styles

    @Test fun builtinStyleBecomesDark() {
        val original = File("src/main/assets/style_builtin.json").readText()
        val out = darkened(original)
        assertEquals(8, out.getInt("version"))
        assertEquals(JSONObject(original).getJSONObject("sources").toString(), out.getJSONObject("sources").toString())
        val before = JSONObject(original).getJSONArray("layers")
        val after = out.getJSONArray("layers")
        assertEquals(before.length(), after.length())
        for (i in 0 until before.length()) assertEquals(before.getJSONObject(i).getString("id"), after.getJSONObject(i).getString("id"))

        val text = out.toString()
        assertFalse("hex colours left over: " + Regex("#[0-9a-fA-F]{3,8}").find(text)?.value, Regex("\"#[0-9a-fA-F]{3,8}\"").containsMatchIn(text))
        val colours = Regex("rgba\\((\\d+),(\\d+),(\\d+),[0-9.]+\\)").findAll(text).map { DarkStyle.toHsl(c(it.value)).l }.toList()
        assertTrue(colours.size >= 12)
        assertTrue("a light colour survived: ${colours.max()}", colours.all { it < 0.4 })
    }

    @Test fun aDarkStyleIsLeftAlone() {
        val original = File("src/main/assets/style_builtin.json").readText()
        val once = DarkStyle.darken(original)!!
        assertNull("darkening twice would lighten it again", DarkStyle.darken(once))
        assertNull(DarkStyle.darken(style(layer("bg", "background", """{"background-color":"#111418"}"""), layer("w", "fill", """{"fill-color":"#0b1d2c"}"""))))
    }

    @Test fun nonStylesAreRefused() {
        assertNull(DarkStyle.darken("not json"))
        assertNull(DarkStyle.darken("{}"))
        assertNull(DarkStyle.darken("""{"version":8,"layers":[]}"""))
        assertNull("nothing to recolour", DarkStyle.darken(style(layer("l", "symbol", "{}"))))
    }

    @Test fun nameOrUrlCanAnnounceADarkStyle() {
        assertTrue(DarkStyle.looksDark("Dark Matter", null))
        assertTrue(DarkStyle.looksDark(null, "https://x/styles/night-mode/style.json"))
        assertFalse(DarkStyle.looksDark("OSM Bright", "https://x/styles/osm-bright/style.json"))
    }

    // ------------------------------------------------------------------ expressions

    @Test fun interpolateStepAndCaseRewriteOnlyTheirOutputs() {
        val st = darkened(style(
            layer("a", "fill", """{"fill-color":["interpolate",["linear"],["zoom"],5,"#ffffff",10,"#eeeeee"]}"""),
            layer("b", "fill", """{"fill-color":["step",["zoom"],"#ffffff",8,"#dddddd"]}"""),
            layer("c", "fill", """{"fill-color":["case",["==",["get","kind"],"white"],"#ffffff",["has","x"],"#cccccc","#aaaaaa"]}"""),
        ))
        val a = paint(st, "a").getJSONArray("fill-color")
        assertEquals("interpolate", a.getString(0)); assertEquals(5, a.getInt(3)); assertEquals(10, a.getInt(5))
        assertTrue(a.getString(4).startsWith("rgba(")); assertTrue(a.getString(6).startsWith("rgba("))
        val b = paint(st, "b").getJSONArray("fill-color")
        assertTrue(b.getString(2).startsWith("rgba(")); assertEquals(8, b.getInt(3)); assertTrue(b.getString(4).startsWith("rgba("))
        val cc = paint(st, "c").getJSONArray("fill-color")
        assertEquals("white", cc.getJSONArray(1).getString(2))             // a property value, not a colour
        assertTrue(cc.getString(2).startsWith("rgba(")); assertTrue(cc.getString(4).startsWith("rgba(")); assertTrue(cc.getString(5).startsWith("rgba("))
    }

    @Test fun matchLabelsAreNotRecoloured() {
        val st = darkened(style(layer("m", "fill",
            """{"fill-color":["match",["get","kind"],"white","#ffffff",["red","blue"],"#cfe5b8","#f2efe9"]}""")))
        val m = paint(st, "m").getJSONArray("fill-color")
        assertEquals("white", m.getString(2))
        assertEquals("red", m.getJSONArray(4).getString(0))
        assertTrue(m.getString(3).startsWith("rgba(")); assertTrue(m.getString(5).startsWith("rgba(")); assertTrue(m.getString(6).startsWith("rgba("))
    }

    @Test fun nestedExpressionsAndFallbacks() {
        val st = darkened(style(layer("n", "fill",
            """{"fill-color":["coalesce",["get","colour"],["interpolate",["linear"],["zoom"],1,"#ffffff",2,["match",["get","k"],"a","#f0f0f0","#e0e0e0"]]]}""")))
        val n = paint(st, "n").getJSONArray("fill-color")
        assertEquals("get", n.getJSONArray(1).getString(0))                  // data-driven colour left as it is
        val interp = n.getJSONArray(2)
        assertTrue(interp.getString(4).startsWith("rgba("))
        assertTrue(interp.getJSONArray(6).getString(3).startsWith("rgba("))
        assertEquals("a", interp.getJSONArray(6).getString(2))
    }

    @Test fun rgbFunctionsBecomeColourStrings() {
        val st = darkened(style(
            layer("r", "fill", """{"fill-color":["rgb",255,255,255]}"""),
            layer("s", "fill", """{"fill-color":["rgba",242,239,233,0.5]}"""),
            layer("t", "fill", """{"fill-color":["rgb",["get","r"],0,0]}"""),
        ))
        assertTrue(paint(st, "r").getString("fill-color").startsWith("rgba("))
        assertTrue(paint(st, "s").getString("fill-color").endsWith(",0.5)"))
        assertEquals("rgb", paint(st, "t").getJSONArray("fill-color").getString(0))
    }

    @Test fun legacyFunctionsAreRecoloured() {
        val st = darkened(style(
            layer("z", "fill", """{"fill-color":{"base":1.2,"stops":[[5,"#ffffff"],[10,"#eeeeee"]]}}"""),
            layer("p", "fill", """{"fill-color":{"property":"kind","type":"categorical","stops":[["park","#cfe5b8"]],"default":"#f2efe9"}}"""),
        ))
        val z = paint(st, "z").getJSONObject("fill-color")
        assertEquals(1.2, z.getDouble("base"), 1e-9)
        assertEquals(5, z.getJSONArray("stops").getJSONArray(0).getInt(0))
        assertTrue(z.getJSONArray("stops").getJSONArray(1).getString(1).startsWith("rgba("))
        val p = paint(st, "p").getJSONObject("fill-color")
        assertEquals("park", p.getJSONArray("stops").getJSONArray(0).getString(0))
        assertTrue(p.getString("default").startsWith("rgba("))
    }

    @Test fun roleFollowsThePaintProperty() {
        val st = darkened(style(
            layer("bg", "background", """{"background-color":"#f2efe9"}"""),
            layer("road", "line", """{"line-color":"#ffffff"}"""),
            layer("label", "symbol", """{"text-color":"#333333","text-halo-color":"#ffffff","icon-color":"#222222"}"""),
            layer("dot", "circle", """{"circle-color":"#ff0000","circle-stroke-color":"#ffffff"}"""),
            layer("ext", "fill-extrusion", """{"fill-extrusion-color":"#dddddd"}"""),
        ))
        fun l(layerId: String, prop: String) = DarkStyle.toHsl(c(paint(st, layerId).getString(prop))).l
        assertTrue(l("bg", "background-color") < 0.12)
        assertTrue(l("road", "line-color") in 0.25..0.4)
        assertTrue(l("label", "text-color") > 0.7)
        assertTrue(l("label", "text-halo-color") < 0.1)
        assertTrue(l("label", "icon-color") > 0.7)
        // a dot stays vivid (a red one must not turn into dark maroon) and gets a dark outline
        assertTrue(l("dot", "circle-color") >= 0.5)
        assertTrue(DarkStyle.toHsl(c(paint(st, "dot").getString("circle-color"))).s > 0.6)
        assertTrue(l("dot", "circle-stroke-color") < 0.1)
        assertTrue(l("ext", "fill-extrusion-color") < 0.25)
    }

    @Test fun untouchedPropertiesStayUntouched() {
        val st = darkened(style(
            layer("w", "line", """{"line-color":"#ffffff","line-width":["interpolate",["linear"],["zoom"],13,1.5,18,14],"line-dasharray":[3,2],"line-opacity":0.7}"""),
            layer("bg", "background", """{"background-color":"#f2efe9"}"""),
        ))
        val w = paint(st, "w")
        assertEquals("[3,2]", w.getJSONArray("line-dasharray").toString())
        assertEquals(0.7, w.getDouble("line-opacity"), 1e-9)
        assertEquals("[\"interpolate\",[\"linear\"],[\"zoom\"],13,1.5,18,14]", w.getJSONArray("line-width").toString())
    }

    // ------------------------------------------------------------------ raster, patterns, URLs

    @Test fun rasterTilesAreDimmed() {
        val st = darkened(style(
            layer("bg", "background", """{"background-color":"#f2efe9"}"""),
            """{"id":"sat","type":"raster","source":"s"}""",
            layer("sat2", "raster", """{"raster-brightness-max":0.9}"""),
            layer("sat3", "raster", """{"raster-brightness-max":0.3}"""),
        ))
        assertEquals(0.6, paint(st, "sat").getDouble("raster-brightness-max"), 1e-9)
        assertEquals(0.6, paint(st, "sat2").getDouble("raster-brightness-max"), 1e-9)
        assertEquals(0.3, paint(st, "sat3").getDouble("raster-brightness-max"), 1e-9)
    }

    @Test fun patternFillsFade() {
        val st = darkened(style(
            layer("bg", "background", """{"background-color":"#f2efe9"}"""),
            layer("wood", "fill", """{"fill-pattern":"wood"}"""),
            layer("grass", "fill", """{"fill-pattern":"grass","fill-opacity":0.5}"""),
        ))
        assertEquals(0.3, paint(st, "wood").getDouble("fill-opacity"), 1e-9)
        assertEquals(0.15, paint(st, "grass").getDouble("fill-opacity"), 1e-9)
    }

    @Test fun relativeUrlsAreMadeAbsolute() {
        val json = """{"version":8,"sprite":"/styles/x/sprite","glyphs":"../fonts/{fontstack}/{range}.pbf",
            "sources":{"a":{"type":"vector","url":"data/p.json"},
                       "b":{"type":"vector","tiles":["/t/{z}/{x}/{y}.pbf","https://o/{z}.pbf"]},
                       "c":{"type":"geojson","data":{"type":"FeatureCollection","features":[]}}},
            "layers":[{"id":"bg","type":"background","paint":{"background-color":"#f2efe9"}}]}"""
        val st = darkened(json, "https://h.example/styles/x/style.json")
        assertEquals("https://h.example/styles/x/sprite", st.getString("sprite"))
        assertEquals("https://h.example/styles/fonts/{fontstack}/{range}.pbf", st.getString("glyphs"))
        val src = st.getJSONObject("sources")
        assertEquals("https://h.example/styles/x/data/p.json", src.getJSONObject("a").getString("url"))
        assertEquals("https://h.example/t/{z}/{x}/{y}.pbf", src.getJSONObject("b").getJSONArray("tiles").getString(0))
        assertEquals("https://o/{z}.pbf", src.getJSONObject("b").getJSONArray("tiles").getString(1))
        assertEquals("FeatureCollection", src.getJSONObject("c").getJSONObject("data").getString("type"))
    }

    @Test fun spriteArraysAndSchemesSurvive() {
        val json = """{"version":8,"sprite":[{"id":"default","url":"sprites/a"},{"id":"b","url":"https://o/b"}],"glyphs":"local://glyphs/{fontstack}/{range}.pbf",
            "sources":{},"layers":[{"id":"bg","type":"background","paint":{"background-color":"#f2efe9"}}]}"""
        val st = darkened(json, "https://h.example/s/style.json")
        val sprite = st.getJSONArray("sprite")
        assertEquals("https://h.example/s/sprites/a", sprite.getJSONObject(0).getString("url"))
        assertEquals("https://o/b", sprite.getJSONObject(1).getString("url"))
        assertEquals("local://glyphs/{fontstack}/{range}.pbf", st.getString("glyphs"))
    }

    @Test fun layersWithoutPaintAndOddValuesAreSafe() {
        val st = darkened("""{"version":8,"layers":[
            {"id":"bg","type":"background","paint":{"background-color":"#f2efe9"}},
            {"id":"nopaint","type":"line"},
            {"id":"nullval","type":"fill","paint":{"fill-color":null}},
            {"id":"num","type":"fill","paint":{"fill-color":5}},
            {"id":"tok","type":"fill","paint":{"fill-color":"{colour}"}}]}""")
        assertEquals(5, st.getJSONArray("layers").length())
        assertEquals(5, paint(st, "num").getInt("fill-color"))
        assertEquals("{colour}", paint(st, "tok").getString("fill-color"))
    }

    @Test fun layerCountAndOrderArePreserved() {
        val ids = (1..40).map { "l$it" }
        val st = darkened(style(*ids.map { layer(it, "fill", """{"fill-color":"#e${it.length}e${it.length}e0"}""") }.toTypedArray()))
        val arr: JSONArray = st.getJSONArray("layers")
        assertEquals(ids, (0 until arr.length()).map { arr.getJSONObject(it).getString("id") })
        assertNotNull(arr)
    }
}

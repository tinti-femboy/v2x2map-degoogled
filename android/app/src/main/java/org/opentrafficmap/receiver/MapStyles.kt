package org.opentrafficmap.receiver

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Base-map styles served by the TileServer GL instance. The list comes from
 * TileServer GL's own `/styles.json`, so new styles show up without an app update.
 */
object MapStyles {
    const val SERVER = "https://basemap.netzkarte.app"

    /** Bundled style over the server's PMTiles TileJSON; used when no styles are served. */
    val BUILTIN = Style("OpenStreetMap (built-in)", "asset://style_builtin.json")

    data class Style(val name: String, val url: String)

    /** Blocking; call off the main thread. Returns an empty list on any failure. */
    fun fetch(): List<Style> = try {
        val c = URL("$SERVER/styles.json").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "V2X2MAP-Android")
        val arr = c.inputStream.use { JSONArray(it.readBytes().decodeToString()) }
        (0 until arr.length()).mapNotNull { i ->
            val o  = arr.getJSONObject(i)
            val id = o.optString("id")
            if (id.isEmpty()) null
            else Style(o.optString("name", id), o.optString("url").ifEmpty { "$SERVER/styles/$id/style.json" })
        }
    } catch (_: Exception) { emptyList() }

    /**
     * The style document behind [url]: the bundled asset, or the server's copy, which is kept on disk so the
     * dark map still works offline. Blocking; call off the main thread. Null when neither is available.
     */
    fun loadJson(ctx: Context, url: String): String? {
        if (url.startsWith("asset://")) return try {
            ctx.assets.open(url.removePrefix("asset://")).use { it.readBytes().decodeToString() }
        } catch (_: Exception) { null }

        val cache = File(File(ctx.filesDir, "styles").apply { mkdirs() }, Integer.toHexString(url.hashCode()) + ".json")
        val fresh = try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 8000
            c.setRequestProperty("User-Agent", "V2X2MAP-Android")
            if (c.responseCode !in 200..299) null
            else c.inputStream.use { it.readBytes().decodeToString() }
        } catch (_: Exception) { null }
        // Only a real style replaces the cached copy (a captive portal or proxy error page must not).
        if (fresh != null && isStyle(fresh)) {
            try { cache.writeText(fresh) } catch (_: Exception) {}
            return fresh
        }
        return try { cache.readText().takeIf(::isStyle) } catch (_: Exception) { null }
    }

    private fun isStyle(json: String): Boolean = try { JSONObject(json).has("layers") } catch (_: Exception) { false }

    /**
     * The dark version of the style at [url], for a dark UI. Null when the style cannot be loaded, is dark
     * already or has nothing to recolour: the caller then loads [url] unchanged.
     */
    fun darkJson(ctx: Context, url: String): String? = loadJson(ctx, url)?.let { DarkStyle.darken(it, url) }

    /** Prefer a general-purpose light style as first-run default. */
    fun pickDefault(styles: List<Style>): Style =
        styles.firstOrNull { s -> listOf("bright", "basic", "osm", "standard", "liberty").any { s.url.contains(it, true) } }
            ?: styles.firstOrNull() ?: BUILTIN
}

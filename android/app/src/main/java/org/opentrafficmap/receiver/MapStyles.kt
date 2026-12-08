package org.opentrafficmap.receiver

import org.json.JSONArray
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

    /** Prefer a general-purpose light style as first-run default. */
    fun pickDefault(styles: List<Style>): Style =
        styles.firstOrNull { s -> listOf("bright", "basic", "osm", "standard", "liberty").any { s.url.contains(it, true) } }
            ?: styles.firstOrNull() ?: BUILTIN
}

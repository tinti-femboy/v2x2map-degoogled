package org.opentrafficmap.receiver.cits

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.opentrafficmap.receiver.ItsG5Decoder
import java.util.Random
import java.util.zip.GZIPInputStream
import kotlin.math.roundToInt

/**
 * Differential test: every vector was produced by `tools/cits-vectors/gen_vectors.py`, which
 * encodes random but valid messages with an independent UPER implementation from the official
 * ISO TS 19091 ASN.1. The expected decode comes from the dict that was encoded.
 */
class CitsVectorsTest {

    private val doc: JSONObject by lazy {
        val stream = javaClass.getResourceAsStream("/cits/vectors.json.gz") ?: error("vectors.json.gz missing")
        GZIPInputStream(stream).use { JSONObject(String(it.readBytes())) }
    }

    private fun vectors(kind: String): List<JSONObject> {
        val arr = doc.getJSONArray("vectors")
        return (0 until arr.length()).map { arr.getJSONObject(it) }.filter { it.getString("kind") == kind }
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // ------------------------------------------------------------- SPAT

    private fun AdvisorySpeed.json() = JSONObject().apply {
        put("type", type); putOpt("speed", speedDmps); putOpt("conf", confidence)
        putOpt("dist", distanceM); putOpt("class", classId)
    }

    private fun MovementEvent.json() = JSONObject().apply {
        put("state", state); putOpt("start", startTime); putOpt("min", minEndTime); putOpt("max", maxEndTime)
        putOpt("likely", likelyTime); putOpt("conf", confidence); putOpt("next", nextTime)
        put("speeds", JSONArray(speeds.map { it.json() }))
    }

    private fun IntersectionState.json() = JSONObject().apply {
        putOpt("name", name); putOpt("region", region); put("id", id); put("revision", revision)
        put("status", status); putOpt("moy", moy); putOpt("ts", timeStampMs)
        put("enabled", JSONArray(enabledLanes))
        put("states", JSONArray(states.map { s ->
            JSONObject().apply {
                put("sg", s.signalGroup); putOpt("name", s.name)
                put("events", JSONArray(s.events.map { it.json() }))
            }
        }))
    }

    private fun SpatMessage.json() = JSONObject().apply {
        putOpt("ts", timeStampMoy); putOpt("name", name)
        put("intersections", JSONArray(intersections.map { it.json() }))
    }

    @Test
    fun spatVectorsDecodeExactly() {
        val list = vectors("spat")
        assertTrue(list.size > 100)
        for ((i, v) in list.withIndex()) {
            val msg = SpatemParser.parsePdu(hex(v.getString("pdu")))
            assertNotNull("spat vector $i did not decode", msg)
            assertEquals(v.getLong("station"), msg!!.itsStationId)
            assertEquals(v.getInt("version"), msg.protocolVersion)
            val want = v.getJSONObject("expected")
            val got = msg.json()
            if (!want.similar(got)) fail("spat vector $i differs\nwant: $want\n got: $got")
        }
    }

    // -------------------------------------------------------------- MAP

    private fun LaneNode.json() = JSONObject().apply {
        put("x", xCm); put("y", yCm)
        if (localAttrs.isNotEmpty()) put("attrs", JSONArray(localAttrs))
        putOpt("dw", dWidthCm)
    }

    private fun MapLane.json() = JSONObject().apply {
        put("id", id); putOpt("name", name); putOpt("inApp", ingressApproach); putOpt("outApp", egressApproach)
        put("dir", direction); put("shared", sharedWith); put("kind", kind.name)
        put("typeBits", typeBits); put("typeWidth", typeBitsWidth); putOpt("maneuvers", maneuvers)
        put("nodes", JSONArray(nodes.map { it.json() }))
        put("connections", JSONArray(connections.map { c ->
            JSONObject().apply {
                put("lane", c.laneId); putOpt("maneuvers", c.maneuvers)
                putOpt("remoteRegion", c.remoteRegion); putOpt("remoteId", c.remoteId)
                putOpt("sg", c.signalGroup); putOpt("userClass", c.userClass); putOpt("cid", c.connectionId)
            }
        }))
        put("overlays", JSONArray(overlays)); putOpt("computedFrom", computedFrom)
        put("speedLimits", JSONArray(speedLimits.map { JSONObject().put("type", it.type).put("speed", it.speedUnits) }))
    }

    private fun IntersectionGeometry.json() = JSONObject().apply {
        putOpt("name", name); putOpt("region", region); put("id", id); put("revision", revision)
        put("lat7", (refLat * 1e7).roundToInt()); put("lon7", (refLon * 1e7).roundToInt())
        putOpt("elev", refElevDm); putOpt("laneWidth", laneWidthCm)
        put("speedLimits", JSONArray(speedLimits.map { JSONObject().put("type", it.type).put("speed", it.speedUnits) }))
        put("lanes", JSONArray(lanes.map { it.json() }))
    }

    private fun MapMessage.json() = JSONObject().apply {
        put("revision", revision); putOpt("ts", timeStampMoy)
        put("intersections", JSONArray(intersections.map { it.json() }))
    }

    /** Computed lanes are rounded slightly differently on the two sides; compare nodes with +-1 cm. */
    private fun relaxComputed(want: JSONObject, got: JSONObject) {
        val wi = want.getJSONArray("intersections"); val gi = got.getJSONArray("intersections")
        for (a in 0 until wi.length()) {
            val wl = wi.getJSONObject(a).getJSONArray("lanes"); val gl = gi.getJSONObject(a).getJSONArray("lanes")
            for (b in 0 until wl.length()) {
                val w = wl.getJSONObject(b)
                if (!w.has("computedFrom")) continue
                val g = gl.getJSONObject(b)
                val wn = w.getJSONArray("nodes"); val gn = g.getJSONArray("nodes")
                assertEquals(wn.length(), gn.length())
                for (k in 0 until wn.length()) {
                    for (axis in listOf("x", "y")) {
                        val d = Math.abs(wn.getJSONObject(k).getInt(axis) - gn.getJSONObject(k).getInt(axis))
                        assertTrue("computed lane node off by $d cm", d <= 1)
                    }
                }
                w.remove("nodes"); g.remove("nodes")
            }
        }
    }

    @Test
    fun mapVectorsDecodeExactly() {
        val list = vectors("map").filter { !it.has("demo") }
        assertTrue(list.size > 100)
        for ((i, v) in list.withIndex()) {
            val msg = MapemParser.parsePdu(hex(v.getString("pdu")))
            assertNotNull("map vector $i did not decode", msg)
            assertEquals(v.getLong("station"), msg!!.itsStationId)
            val want = v.getJSONObject("expected")
            val got = msg.json()
            relaxComputed(want, got)
            if (!want.similar(got)) fail("map vector $i differs\nwant: $want\n got: $got")
        }
    }

    // ------------------------------------------------------------ robustness

    @Test
    fun truncatedMapKeepsDecodedLanes() {
        val full = vectors("map").filter { !it.has("demo") }.map { MapemParser.parsePdu(hex(it.getString("pdu")))!! }
        val list = vectors("map").filter { !it.has("demo") }
        var partials = 0
        for ((i, v) in list.withIndex()) {
            val bytes = hex(v.getString("pdu"))
            val fullLanes = full[i].intersections.first().lanes
            for (cut in intArrayOf(bytes.size * 3 / 4, bytes.size / 2, bytes.size / 3)) {
                val part = MapemParser.parsePdu(bytes.copyOf(cut)) ?: continue
                val first = part.intersections.firstOrNull() ?: continue
                partials++
                // lanes decoded before the cut must be identical to those of the full message
                for ((k, lane) in first.lanes.withIndex()) {
                    if (k < fullLanes.size && !first.truncated) continue
                    if (k < fullLanes.size) assertEquals("vector $i cut $cut lane $k", fullLanes[k], lane)
                }
            }
        }
        assertTrue("expected some partial decodes", partials > 20)
    }

    @Test
    fun garbageNeverThrows() {
        val rnd = Random(7)
        repeat(20000) {
            val b = ByteArray(rnd.nextInt(300) + 7).also { rnd.nextBytes(it) }
            b[0] = 2; b[1] = if (rnd.nextBoolean()) 4 else 5
            SpatemParser.parsePdu(b); MapemParser.parsePdu(b)
        }
        // mutate valid messages too
        val valid = vectors("map").take(50).map { hex(it.getString("pdu")) } + vectors("spat").take(50).map { hex(it.getString("pdu")) }
        for (v in valid) repeat(100) {
            val b = v.copyOf()
            repeat(1 + rnd.nextInt(4)) { b[6 + rnd.nextInt(b.size - 6)] = rnd.nextInt(256).toByte() }
            SpatemParser.parsePdu(b); MapemParser.parsePdu(b)
        }
    }

    // ---------------------------------------------------------- frame level

    @Test
    fun framesDecodeThroughGnLayer() {
        val frames = doc.getJSONArray("frames")
        assertTrue(frames.length() >= 4)
        for (i in 0 until frames.length()) {
            val f = frames.getJSONObject(i)
            val d = ItsG5Decoder.decodeFull(hex(f.getString("frame")))
            val label = "${f.getString("kind")} secured=${f.getBoolean("secured")}"
            when (f.getString("kind")) {
                "frame-spat" -> {
                    assertEquals(label, ItsG5Decoder.MsgType.SPATEM, d.msgType)
                    assertNotNull("$label: spat", d.spat)
                    assertNotNull("$label: phase", d.spatPhase)
                    assertEquals(f.getBoolean("secured"), d.secured)
                    assertEquals(SpatemParser.parsePdu(hex(f.getString("pdu")))!!.json().toString(), d.spat!!.json().toString())
                }
                else -> {
                    assertEquals(label, ItsG5Decoder.MsgType.MAPEM, d.msgType)
                    assertNotNull("$label: map", d.map)
                    assertEquals(28, d.map!!.intersections.first().lanes.size)
                }
            }
            assertNotNull(label, d.latLon)
            assertEquals(f.getInt("lat7") / 1e7, d.latLon!!.first, 1e-6)
            assertNull(d.denmCause)
        }
    }
}

#!/usr/bin/env python3
"""
Ground-truth test vectors for the Kotlin SPATEM / MAPEM decoders.

The messages are encoded with `asn1tools` (an independent UPER implementation) from the
official ISO TS 19091 / ETSI TS 103 301 ASN.1 modules, so a passing Kotlin test means the
hand-written decoder agrees with the standard, not just with its author.

The ASN.1 files are NOT vendored in this repository. Fetch them with:

    pip download asn1tools --no-deps --no-binary :all: -d /tmp/a1 && tar xzf /tmp/a1/asn1tools-*.tar.gz -C /tmp/a1
    python3 -m venv /tmp/a1/venv && /tmp/a1/venv/bin/pip install asn1tools
    /tmp/a1/venv/bin/python tools/cits-vectors/gen_vectors.py /tmp/a1/asn1tools-*/tests/files

Outputs
    android/app/src/test/resources/cits/vectors.json.gz random + hand-made vectors with expected decode
    android/app/src/main/assets/demo/demo_map.bin      demo intersection (MAPEM facility PDU)
    android/app/src/main/assets/demo/demo_spat.bin     one signal cycle of SPATEMs, [u16 len][pdu]...
"""
import json
import math
import os
import random
import struct
import sys

import asn1tools

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT_VECTORS = os.path.join(ROOT, "android/app/src/test/resources/cits/vectors.json.gz")
OUT_ASSETS = os.path.join(ROOT, "android/app/src/main/assets/demo")


def compile_spec(files_dir):
    files = [
        f"{files_dir}/etsi/mapem_2_1_1.asn",
        f"{files_dir}/cen/dsrc.asn",
        f"{files_dir}/cen/electronic_registration_identification_vehicle_data_module.asn",
        f"{files_dir}/etsi/its_container_1_2_1.asn",
    ]
    return asn1tools.compile_files(files, "uper")


SPEC = None


def enum_names(type_name):
    t = SPEC.types[type_name].type
    return [t.root_index_to_data[i] for i in sorted(t.root_index_to_data)]


def bits_value(rng, n):
    """Random BIT STRING of n bits -> (asn1tools value, integer value MSB-first)."""
    v = rng.getrandbits(n)
    nbytes = (n + 7) // 8
    return (((v << (nbytes * 8 - n)).to_bytes(nbytes, "big")), n), v


def bits_from_int(v, n):
    nbytes = (n + 7) // 8
    return ((v << (nbytes * 8 - n)).to_bytes(nbytes, "big"), n)


def rnd_name(rng):
    return "".join(chr(rng.randint(0x20, 0x7E)) for _ in range(rng.randint(1, 24)))


def rnd_regional(rng):
    return {"regionId": rng.randint(0, 255),
            "regExtValue": bytes(rng.randrange(256) for _ in range(rng.randint(0, 6)))}


def tm(v):
    return None if v == 36001 else v


def put(d, k, v):
    if v is not None:
        d[k] = v


# ---------------------------------------------------------------------------- SPAT

PHASES = None
SPEEDCONF = None
ADVTYPE = None


def spat_event(rng):
    ev = {"eventState": rng.choice(PHASES)}
    ex = {"state": PHASES.index(ev["eventState"])}
    if rng.random() < 0.8:
        t = {"minEndTime": rng.randint(0, 36001)}
        put(ex, "min", tm(t["minEndTime"]))
        for key, exk in (("startTime", "start"), ("maxEndTime", "max"), ("likelyTime", "likely"), ("nextTime", "next")):
            if rng.random() < 0.5:
                t[key] = rng.randint(0, 36001)
                put(ex, exk, tm(t[key]))
        if rng.random() < 0.5:
            t["confidence"] = rng.randint(0, 15)
            ex["conf"] = t["confidence"]
        ev["timing"] = t
    speeds_ex = []
    if rng.random() < 0.3:
        speeds = []
        for _ in range(rng.randint(1, 3)):
            s = {"type": rng.choice(ADVTYPE)}
            e = {"type": ADVTYPE.index(s["type"])}
            if rng.random() < 0.7:
                s["speed"] = rng.randint(0, 500); e["speed"] = s["speed"]
            if rng.random() < 0.5:
                s["confidence"] = rng.choice(SPEEDCONF); e["conf"] = SPEEDCONF.index(s["confidence"])
            if rng.random() < 0.5:
                s["distance"] = rng.randint(0, 10000); e["dist"] = s["distance"]
            if rng.random() < 0.3:
                s["class"] = rng.randint(0, 255); e["class"] = s["class"]
            if rng.random() < 0.1:
                s["regional"] = [rnd_regional(rng) for _ in range(rng.randint(1, 2))]
            speeds.append(s); speeds_ex.append(e)
        ev["speeds"] = speeds
    ex["speeds"] = speeds_ex
    if rng.random() < 0.05:
        ev["regional"] = [rnd_regional(rng)]
    return ev, ex


def maneuver_assist(rng):
    out = []
    for _ in range(rng.randint(1, 3)):
        m = {"connectionID": rng.randint(0, 255)}
        if rng.random() < 0.5: m["queueLength"] = rng.randint(0, 10000)
        if rng.random() < 0.5: m["availableStorageLength"] = rng.randint(0, 10000)
        if rng.random() < 0.5: m["waitOnStop"] = rng.random() < 0.5
        if rng.random() < 0.5: m["pedBicycleDetect"] = rng.random() < 0.5
        if rng.random() < 0.1: m["regional"] = [rnd_regional(rng)]
        out.append(m)
    return out


def ref_id(rng):
    d = {"id": rng.randint(0, 65535)}
    if rng.random() < 0.6:
        d["region"] = rng.randint(0, 65535)
    return d, {"region": d.get("region"), "id": d["id"]}


def spat_intersection(rng):
    d = {}
    ex = {}
    if rng.random() < 0.4:
        d["name"] = rnd_name(rng); ex["name"] = d["name"]
    rid, rex = ref_id(rng)
    d["id"] = rid; put(ex, "region", rex["region"]); ex["id"] = rex["id"]
    d["revision"] = rng.randint(0, 127); ex["revision"] = d["revision"]
    sv, si = bits_value(rng, 16)
    d["status"] = sv; ex["status"] = si
    if rng.random() < 0.8:
        d["moy"] = rng.randint(0, 527040); ex["moy"] = d["moy"]
    if rng.random() < 0.8:
        d["timeStamp"] = rng.randint(0, 65535)
        if d["timeStamp"] != 65535:
            ex["ts"] = d["timeStamp"]
    if rng.random() < 0.3:
        d["enabledLanes"] = [rng.randint(0, 255) for _ in range(rng.randint(1, 16))]
        ex["enabled"] = list(d["enabledLanes"])
    else:
        ex["enabled"] = []
    states = []; sex = []
    for _ in range(rng.randint(1, 14)):
        ms = {"signalGroup": rng.randint(0, 255)}
        mx = {"sg": ms["signalGroup"]}
        if rng.random() < 0.15:
            ms["movementName"] = rnd_name(rng); mx["name"] = ms["movementName"]
        evs = []; evx = []
        for _ in range(rng.randint(1, 5)):
            e, x = spat_event(rng)
            evs.append(e); evx.append(x)
        ms["state-time-speed"] = evs
        mx["events"] = evx
        if rng.random() < 0.1:
            ms["maneuverAssistList"] = maneuver_assist(rng)
        if rng.random() < 0.05:
            ms["regional"] = [rnd_regional(rng)]
        states.append(ms); sex.append(mx)
    d["states"] = states; ex["states"] = sex
    if rng.random() < 0.15:
        d["maneuverAssistList"] = maneuver_assist(rng)
    if rng.random() < 0.05:
        d["regional"] = [rnd_regional(rng)]
    return d, ex


def spat_message(rng):
    d = {}
    ex = {}
    if rng.random() < 0.5:
        d["timeStamp"] = rng.randint(0, 527040); ex["ts"] = d["timeStamp"]
    if rng.random() < 0.3:
        d["name"] = rnd_name(rng); ex["name"] = d["name"]
    ints = []; iex = []
    for _ in range(rng.choice([1, 1, 1, 2, 3])):
        i, x = spat_intersection(rng)
        ints.append(i); iex.append(x)
    d["intersections"] = ints; ex["intersections"] = iex
    if rng.random() < 0.05:
        d["regional"] = [rnd_regional(rng)]
    return d, ex


def its_header(msg_id, station, version=2):
    return struct.pack(">BBI", version, msg_id, station)


def encode_spat(spat, station, version=2):
    return its_header(4, station, version) + SPEC.encode("SPAT", spat)


def encode_map(mapdata, station, version=2):
    full = SPEC.encode("MAPEM", {"header": {"protocolVersion": version, "messageID": 5, "stationID": station},
                                 "map": mapdata})
    # cross-check: header ++ MapData encoding is byte-identical
    assert full == its_header(5, station, version) + SPEC.encode("MapData", mapdata)
    return full


# ----------------------------------------------------------------------------- MAP

NODEATTR = None
SEGATTR = None
SPEEDLIMIT_TYPES = None
LAYERTYPES = None

LANE_KINDS = ["vehicle", "crosswalk", "bikeLane", "sidewalk", "median", "striping", "trackedVehicle", "parking"]
KIND_NAMES = ["VEHICLE", "CROSSWALK", "BIKE", "SIDEWALK", "MEDIAN", "STRIPING", "TRACKED", "PARKING"]


def speed_limit_list(rng):
    lst = []; ex = []
    for _ in range(rng.randint(1, 3)):
        t = rng.choice(SPEEDLIMIT_TYPES)
        s = rng.randint(0, 8191)
        lst.append({"type": t, "speed": s}); ex.append({"type": SPEEDLIMIT_TYPES.index(t), "speed": s})
    return lst, ex


def node_attributes(rng):
    a = {}; ex = {}
    if rng.random() < 0.5:
        l = [rng.choice(NODEATTR) for _ in range(rng.randint(1, 3))]
        a["localNode"] = l; ex["attrs"] = [NODEATTR.index(x) for x in l]
    if rng.random() < 0.3:
        a["disabled"] = [rng.choice(SEGATTR) for _ in range(rng.randint(1, 3))]
    if rng.random() < 0.3:
        a["enabled"] = [rng.choice(SEGATTR) for _ in range(rng.randint(1, 3))]
    if rng.random() < 0.3:
        data = []
        for _ in range(rng.randint(1, 3)):
            c = rng.choice(["pathEndPointAngle", "laneCrownPointCenter", "laneCrownPointLeft",
                            "laneCrownPointRight", "laneAngle", "speedLimits", "regional"])
            if c == "pathEndPointAngle": data.append((c, rng.randint(-150, 150)))
            elif c.startswith("laneCrown"): data.append((c, rng.randint(-128, 127)))
            elif c == "laneAngle": data.append((c, rng.randint(-180, 180)))
            elif c == "speedLimits": data.append((c, speed_limit_list(rng)[0]))
            else: data.append((c, [rnd_regional(rng)]))
        a["data"] = data
    if rng.random() < 0.3:
        a["dWidth"] = rng.randint(-512, 511); ex["dw"] = a["dWidth"]
    if rng.random() < 0.2:
        a["dElevation"] = rng.randint(-512, 511)
    if rng.random() < 0.05:
        a["regional"] = [rnd_regional(rng)]
    return a, ex


def node_delta(rng, kind):
    """returns (choice tuple, dx, dy) for the requested NodeOffsetPointXY alternative."""
    lim = {"node-XY1": 511, "node-XY2": 1023, "node-XY3": 2047, "node-XY4": 4095, "node-XY5": 8191, "node-XY6": 32767}[kind]
    x = rng.randint(-lim - 1, lim); y = rng.randint(-lim - 1, lim)
    return (kind, {"x": x, "y": y}), x, y


def build_lane(rng, lane_id, existing, ref_lat, ref_lon, geo):
    lane = {"laneID": lane_id}
    ex = {"id": lane_id}
    if rng.random() < 0.2:
        lane["name"] = rnd_name(rng); ex["name"] = lane["name"]
    if rng.random() < 0.6:
        lane["ingressApproach"] = rng.randint(0, 15); ex["inApp"] = lane["ingressApproach"]
    if rng.random() < 0.6:
        lane["egressApproach"] = rng.randint(0, 15); ex["outApp"] = lane["egressApproach"]

    direction = rng.choice([0b10, 0b01, 0b11, 0b00])
    sv, si = bits_value(rng, 10)
    k = rng.randrange(8)
    if k == 0:
        tb, ti = bits_value(rng, 8); width = 8
    else:
        tb, ti = bits_value(rng, 16); width = 16
    attrs = {"directionalUse": bits_from_int(direction, 2), "sharedWith": sv, "laneType": (LANE_KINDS[k], tb)}
    if rng.random() < 0.03:
        attrs["regional"] = rnd_regional(rng)
    lane["laneAttributes"] = attrs
    ex.update({"dir": direction, "shared": si, "kind": KIND_NAMES[k], "typeBits": ti, "typeWidth": width})

    if rng.random() < 0.5:
        mv, mi = bits_value(rng, 12)
        lane["maneuvers"] = mv; ex["maneuvers"] = mi

    computed_ok = [e for e in existing if e.get("nodes_raw")]
    if computed_ok and rng.random() < 0.08:
        ref = rng.choice(computed_ok)
        small = rng.random() < 0.5
        lim = 2047 if small else 32767
        dx = rng.randint(-lim, lim); dy = rng.randint(-lim, lim)
        comp = {"referenceLaneId": ref["id"],
                "offsetXaxis": ("small" if small else "large", dx),
                "offsetYaxis": ("small" if small else "large", dy)}
        rot = sx = sy = None
        if rng.random() < 0.5:
            rot = rng.randint(0, 28800); comp["rotateXY"] = rot
        if rng.random() < 0.3:
            sx = rng.randint(-2048, 2047); comp["scaleXaxis"] = sx
        if rng.random() < 0.3:
            sy = rng.randint(-2048, 2047); comp["scaleYaxis"] = sy
        lane["nodeList"] = ("computed", comp)
        ex["computedFrom"] = ref["id"]
        # expected nodes of a resolved computed lane
        o = ref["nodes_raw"][0]
        ang = (rot or 0) * 0.0125 * math.pi / 180.0
        fx = 1.0 + (sx or 0) * 0.0005; fy = 1.0 + (sy or 0) * 0.0005
        c, s = math.cos(ang), math.sin(ang)
        nodes = []
        for (nx, ny, na, ndw) in ref["nodes_raw"]:
            px = (nx - o[0]) * fx; py = (ny - o[1]) * fy
            nodes.append({"x": math.floor(o[0] + px * c - py * s + dx + 0.5),
                          "y": math.floor(o[1] + px * s + py * c + dy + 0.5)})
            if na: nodes[-1]["attrs"] = na
            if ndw is not None: nodes[-1]["dw"] = ndw
        ex["nodes"] = nodes
        raw = None
    else:
        n = rng.randint(2, 14)
        nodes_in = []; nodes_ex = []; raw = []
        x = y = 0
        lane_limits = []
        for _ in range(n):
            kind = rng.choice(["node-XY1", "node-XY2", "node-XY3", "node-XY4", "node-XY5", "node-XY6", "node-XY1",
                               "node-XY2", "node-LatLon"] if geo else ["node-XY1", "node-XY2", "node-XY3",
                                                                      "node-XY4", "node-XY5", "node-XY6"])
            nd = {}
            nx = {}
            if kind == "node-LatLon":
                lat = ref_lat + rng.randint(-2000, 2000)
                lon = ref_lon + rng.randint(-2000, 2000)
                nd["delta"] = ("node-LatLon", {"lon": lon, "lat": lat})
                x = round_half_up((lon - ref_lon) / 1e7 * geo["mlon"] * 100.0)
                y = round_half_up((lat - ref_lat) / 1e7 * geo["mlat"] * 100.0)
            else:
                d, dx_, dy_ = node_delta(rng, kind)
                nd["delta"] = d
                x += dx_; y += dy_
            nx["x"] = x; nx["y"] = y
            if rng.random() < 0.25:
                a, aex = node_attributes(rng)
                nd["attributes"] = a
                nx.update(aex)
            nodes_in.append(nd); nodes_ex.append(nx)
            raw.append((x, y, nx.get("attrs"), nx.get("dw")))
        lane["nodeList"] = ("nodes", nodes_in)
        ex["nodes"] = nodes_ex
    if rng.random() < 0.5:
        conns = []; cex = []
        for _ in range(rng.randint(1, 4)):
            c = {"connectingLane": {"lane": rng.randint(0, 255)}}
            cx = {"lane": c["connectingLane"]["lane"]}
            if rng.random() < 0.6:
                mv, mi = bits_value(rng, 12)
                c["connectingLane"]["maneuver"] = mv; cx["maneuvers"] = mi
            if rng.random() < 0.2:
                rid, rex = ref_id(rng)
                c["remoteIntersection"] = rid
                put(cx, "remoteRegion", rex["region"]); cx["remoteId"] = rex["id"]
            if rng.random() < 0.8:
                c["signalGroup"] = rng.randint(0, 255); cx["sg"] = c["signalGroup"]
            if rng.random() < 0.2:
                c["userClass"] = rng.randint(0, 255); cx["userClass"] = c["userClass"]
            if rng.random() < 0.5:
                c["connectionID"] = rng.randint(0, 255); cx["cid"] = c["connectionID"]
            conns.append(c); cex.append(cx)
        lane["connectsTo"] = conns
        ex["connections"] = cex
    else:
        ex["connections"] = []
    if rng.random() < 0.1:
        lane["overlays"] = [rng.randint(0, 255) for _ in range(rng.randint(1, 5))]
        ex["overlays"] = list(lane["overlays"])
    else:
        ex["overlays"] = []
    if rng.random() < 0.05:
        lane["regional"] = [rnd_regional(rng)]
    return lane, ex, raw


def round_half_up(v):
    return int(math.floor(v + 0.5))


def geo_for(lat, lon):
    phi = lat * math.pi / 180.0
    return {"mlat": 111132.92 - 559.82 * math.cos(2 * phi) + 1.175 * math.cos(4 * phi),
            "mlon": 111412.84 * math.cos(phi) - 93.5 * math.cos(3 * phi) + 0.118 * math.cos(5 * phi)}


def map_intersection(rng):
    d = {}
    ex = {}
    if rng.random() < 0.4:
        d["name"] = rnd_name(rng); ex["name"] = d["name"]
    rid, rex = ref_id(rng)
    d["id"] = rid; put(ex, "region", rex["region"]); ex["id"] = rex["id"]
    d["revision"] = rng.randint(0, 127); ex["revision"] = d["revision"]
    lat = rng.randint(-800000000, 800000000)
    lon = rng.randint(-1790000000, 1790000000)
    rp = {"lat": lat, "long": lon}
    if rng.random() < 0.5:
        rp["elevation"] = rng.randint(-4096, 61439); ex["elev"] = rp["elevation"]
    if rng.random() < 0.05:
        rp["regional"] = [rnd_regional(rng)]
    d["refPoint"] = rp
    ex["lat7"] = lat; ex["lon7"] = lon
    geo = geo_for(lat / 1e7, lon / 1e7)
    if rng.random() < 0.6:
        d["laneWidth"] = rng.randint(0, 32767); ex["laneWidth"] = d["laneWidth"]
    ex["speedLimits"] = []
    if rng.random() < 0.4:
        sl, slx = speed_limit_list(rng)
        d["speedLimits"] = sl; ex["speedLimits"] = slx
    ids = rng.sample(range(0, 256), rng.randint(1, 16))
    lanes = []; lex = []; ctx = []
    for lid in ids:
        l, x, raw = build_lane(rng, lid, ctx, lat, lon, geo)
        lanes.append(l); lex.append(x)
        ctx.append({"id": lid, "nodes_raw": raw})
    d["laneSet"] = lanes
    # node-level speed limits are reported through the lane's `speedLimits`; compute expected
    for l, x in zip(lanes, lex):
        lims = []
        if l["nodeList"][0] == "nodes":
            for nd in l["nodeList"][1]:
                for item in nd.get("attributes", {}).get("data", []):
                    if item[0] == "speedLimits":
                        for s in item[1]:
                            lims.append({"type": SPEEDLIMIT_TYPES.index(s["type"]), "speed": s["speed"]})
        x["speedLimits"] = lims
    ex["lanes"] = lex
    if rng.random() < 0.1:
        d["preemptPriorityData"] = [{"zone": rnd_regional(rng)} for _ in range(rng.randint(1, 3))]
    if rng.random() < 0.05:
        d["regional"] = [rnd_regional(rng)]
    return d, ex


def map_message(rng):
    d = {"msgIssueRevision": rng.randint(0, 127)}
    ex = {"revision": d["msgIssueRevision"]}
    if rng.random() < 0.5:
        d["timeStamp"] = rng.randint(0, 527040); ex["ts"] = d["timeStamp"]
    if rng.random() < 0.3:
        d["layerType"] = rng.choice(LAYERTYPES)
    if rng.random() < 0.3:
        d["layerID"] = rng.randint(0, 100)
    ints = []; iex = []
    for _ in range(rng.choice([1, 1, 1, 2])):
        i, x = map_intersection(rng)
        ints.append(i); iex.append(x)
    d["intersections"] = ints; ex["intersections"] = iex
    if rng.random() < 0.05:
        d["dataParameters"] = {"processMethod": "x"}
    return d, ex


# -------------------------------------------------------------- frame wrapping (802.11 + GN + BTP)

def coer_len(n):
    if n < 128: return bytes([n])
    if n < 256: return bytes([0x81, n])
    return bytes([0x82, n >> 8, n & 0xFF])


def wrap_frame(pdu, port, lat7, lon7, secured=False, station_type=15, seq=0):
    mac = bytes([0x08, 0x00, 0, 0]) + b"\xff" * 6 + bytes([2, 0, 0, 0, 0, seq & 0xFF]) + bytes([2, 0, 0, 0, 0, 1]) + b"\x00\x00"
    assert len(mac) == 24
    llc = bytes([0xAA, 0xAA, 0x03, 0, 0, 0, 0x89, 0x47])
    plen = 4 + len(pdu)
    common = bytes([0x20, 0x50, 0x80, 0x00]) + struct.pack(">H", plen) + bytes([1, 0])
    gnaddr = bytes([(station_type << 2) & 0xFF, 0, 2, 0, 0, 0, 0, seq & 0xFF])
    lpv = gnaddr + struct.pack(">IiiHH", 1000, lat7, lon7, 0, 0xFFFF) + b"\x00" * 4
    assert len(lpv) == 28
    btp = struct.pack(">HH", port, 0)
    inner = common + lpv + btp + pdu
    if secured:
        env = bytes([0x03, 0x81, 0x00, 0x40, 0x03, 0x80]) + coer_len(len(inner))
        basic = bytes([0x12, 0x00, 0x1A, 0x01])
        return mac + llc + basic + env + inner + b"\x80" + b"\x11" * 70
    basic = bytes([0x11, 0x00, 0x1A, 0x01])
    return mac + llc + basic + inner


# ----------------------------------------------------------------- the demo intersection

DEMO_LAT7 = 510000000
DEMO_LON7 = 100000000
CYCLE = 90

# signal groups: (name, kind) ; program entries: (state, start, end) within the 90 s cycle
PH_RED, PH_PRE, PH_GREEN, PH_YELLOW = "stop-And-Remain", "pre-Movement", "protected-Movement-Allowed", "protected-clearance"


def program():
    """Fixed-time plan. Returns {sg: [(state, start, end)...]} with segments tiling 0..90."""
    def seg(*parts):
        out = []; t = 0
        for st, dur in parts:
            out.append((st, t, t + dur)); t += dur
        assert t == CYCLE, t
        return out
    return {
        1:  seg((PH_GREEN, 32), (PH_YELLOW, 3), (PH_RED, 53), (PH_PRE, 2)),
        5:  seg((PH_GREEN, 32), (PH_YELLOW, 3), (PH_RED, 53), (PH_PRE, 2)),
        11: seg((PH_GREEN, 34), (PH_YELLOW, 2), (PH_RED, 54)),
        21: seg((PH_GREEN, 20), (PH_RED, 70)),
        2:  seg((PH_RED, 38), (PH_GREEN, 10), (PH_YELLOW, 3), (PH_RED, 39)),
        3:  seg((PH_RED, 50), (PH_PRE, 2), (PH_GREEN, 28), (PH_YELLOW, 3), (PH_RED, 7)),
        6:  seg((PH_RED, 50), (PH_PRE, 2), (PH_GREEN, 28), (PH_YELLOW, 3), (PH_RED, 7)),
        12: seg((PH_RED, 52), (PH_GREEN, 30), (PH_YELLOW, 2), (PH_RED, 6)),
        22: seg((PH_RED, 52), (PH_GREEN, 20), (PH_RED, 18)),
    }


def demo_spat(t, plan, base_moy, station):
    """SPAT for cycle time t (0..89): each group = current event + next two."""
    clock_tenths = None
    moy = base_moy + t // 60
    ts_ms = (t % 60) * 1000
    hour_tenths = (moy % 60) * 600 + ts_ms // 100
    states = []
    for sg, segs in plan.items():
        # locate current segment
        idx = next(i for i, (_, a, b) in enumerate(segs) if a <= t < b)
        events = []
        for k in range(3):
            st, a, b = segs[(idx + k) % len(segs)]
            # absolute start/end relative to now (seconds), unrolling the cycle
            wrap = CYCLE if (idx + k) >= len(segs) else 0
            a_abs = a + wrap; b_abs = b + wrap
            end_rel = b_abs - t
            start_rel = a_abs - t
            mark = lambda rel: int(round(hour_tenths + rel * 10)) % 36000
            # traffic-dependent groups get an uncertainty window around the end of a green
            unc_lo = unc_hi = 0
            if st == PH_GREEN and sg in (1, 5, 3, 6):
                unc_lo, unc_hi = 3, 4
            timing = {"minEndTime": mark(max(end_rel - unc_lo, 0.0)), "likelyTime": mark(end_rel)}
            if unc_hi:
                timing["maxEndTime"] = mark(end_rel + unc_hi)
            if k > 0:
                timing["startTime"] = mark(start_rel)
            ev = {"eventState": st, "timing": timing}
            if k == 0 and sg == 11 and st == PH_RED:
                # the RSU suggests a speed that arrives at green (GLOSA), distance = 200 m
                ev["speeds"] = [{"type": "greenwave", "speed": 55, "distance": 200}]
            events.append(ev)
        states.append({"signalGroup": sg, "state-time-speed": events})
    status = bits_from_int(1 << (15 - 5), 16)   # fixedTimeOperation
    return {"timeStamp": moy,
            "intersections": [{"name": "Demo", "id": {"region": 4242, "id": 1}, "revision": 1,
                               "status": status, "moy": moy, "timeStamp": ts_ms, "states": states}]}


def demo_lane(lane_id, name, in_app, out_app, direction, shared, kind, type_bits, width, maneuvers,
              nodes_cm, conns, stopline=False):
    """nodes_cm: absolute (x, y) in cm; encoded as the smallest offset type that fits."""
    nodes = []
    px = py = 0
    for i, (x, y) in enumerate(nodes_cm):
        dx, dy = x - px, y - py
        px, py = x, y
        for kindname, lim in (("node-XY1", 511), ("node-XY2", 1023), ("node-XY3", 2047), ("node-XY4", 4095),
                              ("node-XY5", 8191), ("node-XY6", 32767)):
            if -lim - 1 <= dx <= lim and -lim - 1 <= dy <= lim:
                break
        else:
            raise ValueError("offset too large")
        n = {"delta": (kindname, {"x": dx, "y": dy})}
        attrs = {}
        if i == 0 and stopline:
            attrs["localNode"] = ["stopLine"]
        if i == 0:
            attrs["dWidth"] = 0
        if attrs:
            n["attributes"] = attrs
        nodes.append(n)
    lane = {
        "laneID": lane_id, "name": name,
        "laneAttributes": {"directionalUse": bits_from_int(direction, 2),
                           "sharedWith": bits_from_int(shared, 10),
                           "laneType": (kind, bits_from_int(type_bits, width))},
        "nodeList": ("nodes", nodes),
    }
    if in_app is not None: lane["ingressApproach"] = in_app
    if out_app is not None: lane["egressApproach"] = out_app
    if maneuvers is not None: lane["maneuvers"] = bits_from_int(maneuvers, 12)
    if conns: lane["connectsTo"] = conns
    return lane


def maneuver_bits(*names):
    order = ["straight", "left", "right", "uturn", "leftOnRed", "rightOnRed", "laneChange", "noStop",
             "yield", "goWithHalt", "caution", "reserved"]
    v = 0
    for n in names:
        v |= 1 << (11 - order.index(n))
    return v


def demo_intersection():
    """Four-arm junction with 2 vehicle lanes + 1 bike lane per approach and zebra crossings."""
    SHARE_MOTOR = 1 << (9 - 3)
    SHARE_CYCLE = 1 << (9 - 7)
    SHARE_PED = 1 << (9 - 6)
    ING, EGR = 0b10, 0b01
    arms = {  # arm index -> fwd unit vector (direction of travel toward the centre); S, W, N, E
        0: (0, 1), 1: (1, 0), 2: (0, -1), 3: (-1, 0)}
    lanes = []
    ids = {}
    nxt = [1]

    def lid(key):
        if key not in ids:
            ids[key] = nxt[0]; nxt[0] += 1
        return ids[key]

    def pos(arm, d, w):
        fx, fy = arms[arm]
        rx, ry = fy, -fx
        return (int(round((-d * fx + w * rx) * 100)), int(round((-d * fy + w * ry) * 100)))

    # signal groups per arm axis: arm 0/2 = north-south main road, 1/3 = east-west
    sg = {"ns": {"thru": 1, "left": 2, "right": 5, "bike": 11, "ped": 21},
          "ew": {"thru": 3, "left": 4, "right": 6, "bike": 12, "ped": 22}}

    def axis(arm): return "ns" if arm in (0, 2) else "ew"

    # build lanes arm by arm; connections need ids of target egress lanes, so assign ids first
    for arm in range(4):
        for key in ("inL", "inT", "inB", "outA", "outB", "outBike", "xw"):
            lid((arm, key))
    for arm in range(4):
        right_arm = (arm + 1) % 4          # turning right from arm `arm` heads into this arm's egress
        left_arm = (arm + 3) % 4
        opp_arm = (arm + 2) % 4
        ax = axis(arm)
        g = sg[ax]
        far = [0, 25, 60]
        # ingress, left-turn lane (w = 1.75) and through/right lane (w = 5.25)
        for key, w, stop_d in (("inL", 1.75, 9.0), ("inT", 5.25, 9.0)):
            nodes = [pos(arm, stop_d, w), pos(arm, stop_d + 22, w), pos(arm, stop_d + 62, w)]
            if key == "inL":
                conns = [{"connectingLane": {"lane": lid((left_arm, "outA")),
                                             "maneuver": bits_from_int(maneuver_bits("left"), 12)},
                          "signalGroup": g["left"], "connectionID": 1}]
                man = maneuver_bits("left")
            else:
                conns = [{"connectingLane": {"lane": lid((opp_arm, "outA")),
                                             "maneuver": bits_from_int(maneuver_bits("straight"), 12)},
                          "signalGroup": g["thru"], "connectionID": 2},
                         {"connectingLane": {"lane": lid((right_arm, "outA")),
                                             "maneuver": bits_from_int(maneuver_bits("right"), 12)},
                          "signalGroup": g["right"], "connectionID": 3}]
                man = maneuver_bits("straight", "right")
            lanes.append(demo_lane(lid((arm, key)), f"A{arm}-{key}", arm, None, ING, SHARE_MOTOR, "vehicle",
                                   0, 8, man, nodes, conns, stopline=True))
        # ingress bike lane w = 7.9
        nodes = [pos(arm, 7.0, 7.9), pos(arm, 30.0, 7.9), pos(arm, 70.0, 7.9)]
        conns = [{"connectingLane": {"lane": lid((opp_arm, "outBike")),
                                     "maneuver": bits_from_int(maneuver_bits("straight"), 12)},
                  "signalGroup": g["bike"], "connectionID": 4},
                 {"connectingLane": {"lane": lid((right_arm, "outBike")),
                                     "maneuver": bits_from_int(maneuver_bits("right"), 12)},
                  "signalGroup": g["bike"], "connectionID": 5}]
        lanes.append(demo_lane(lid((arm, "inB")), f"A{arm}-bike", arm, None, ING, SHARE_CYCLE, "bikeLane",
                               0, 16, maneuver_bits("straight", "right"), nodes, conns, stopline=True))
        # egress vehicle lanes (w = -1.75 and -5.25) and egress bike lane (w = -7.9)
        for key, w in (("outA", -1.75), ("outB", -5.25)):
            nodes = [pos(arm, 9.0, w), pos(arm, 30.0, w), pos(arm, 70.0, w)]
            lanes.append(demo_lane(lid((arm, key)), f"A{arm}-{key}", None, arm, EGR, SHARE_MOTOR, "vehicle",
                                   0, 8, None, nodes, None))
        nodes = [pos(arm, 7.0, -7.9), pos(arm, 40.0, -7.9), pos(arm, 70.0, -7.9)]
        lanes.append(demo_lane(lid((arm, "outBike")), f"A{arm}-outbike", None, arm, EGR, SHARE_CYCLE, "bikeLane",
                               0, 16, None, nodes, None))
        # zebra crossing over this arm at d = 4.5 (both directions)
        nodes = [pos(arm, 4.5, -9.5), pos(arm, 4.5, 9.5)]
        lanes.append(demo_lane(lid((arm, "xw")), f"A{arm}-xwalk", arm, arm, ING | EGR, SHARE_PED, "crosswalk",
                               0b0100000000000000, 16, None, nodes,
                               [{"connectingLane": {"lane": lid((arm, "xw"))}, "signalGroup": g["ped"]}]))
    return {
        "name": "V2X2MAP Demo", "id": {"region": 4242, "id": 1}, "revision": 1,
        "refPoint": {"lat": DEMO_LAT7, "long": DEMO_LON7, "elevation": 3000},
        "laneWidth": 350,
        "speedLimits": [{"type": "vehicleMaxSpeed", "speed": 694}],     # 13.88 m/s = 50 km/h
        "laneSet": sorted(lanes, key=lambda l: l["laneID"]),
    }, ids


# ------------------------------------------------------------------------------------- main

def main():
    global SPEC, PHASES, SPEEDCONF, ADVTYPE, NODEATTR, SEGATTR, SPEEDLIMIT_TYPES, LAYERTYPES
    if len(sys.argv) != 2:
        print(__doc__); sys.exit(2)
    SPEC = compile_spec(sys.argv[1])
    PHASES = enum_names("MovementPhaseState")
    # `SpeedConfidence` exists in both the ETSI container and the DSRC module, so asn1tools hides it.
    SPEEDCONF = ["unavailable", "prec100ms", "prec10ms", "prec5ms", "prec1ms", "prec0-1ms", "prec0-05ms", "prec0-01ms"]
    ADVTYPE = enum_names("AdvisorySpeedType")
    NODEATTR = enum_names("NodeAttributeXY")
    SEGATTR = enum_names("SegmentAttributeXY")
    SPEEDLIMIT_TYPES = enum_names("SpeedLimitType")
    LAYERTYPES = enum_names("LayerType")
    assert len(PHASES) == 10 and len(NODEATTR) == 12 and len(SEGATTR) == 38 and len(SPEEDLIMIT_TYPES) == 13

    rng = random.Random(20260209)
    vectors = []

    for i in range(200):
        spat, ex = spat_message(rng)
        station = rng.getrandbits(32)
        version = rng.choice([1, 2, 2, 2])
        pdu = encode_spat(spat, station, version)
        vectors.append({"kind": "spat", "pdu": pdu.hex(), "station": station, "version": version, "expected": ex})

    for i in range(150):
        mp, ex = map_message(rng)
        station = rng.getrandbits(32)
        pdu = encode_map(mp, station)
        vectors.append({"kind": "map", "pdu": pdu.hex(), "station": station, "version": 2, "expected": ex})

    # the demo intersection and one SPAT cycle
    inter, ids = demo_intersection()
    demo_map = {"msgIssueRevision": 1, "timeStamp": 100 * 1440 + 10 * 60, "intersections": [inter]}
    demo_map_pdu = encode_map(demo_map, 4242)
    os.makedirs(OUT_ASSETS, exist_ok=True)
    with open(os.path.join(OUT_ASSETS, "demo_map.bin"), "wb") as f:
        f.write(demo_map_pdu)
    plan = program()
    base_moy = 100 * 1440 + 10 * 60 + 17          # 17 minutes past the hour
    blob = bytearray()
    for t in range(CYCLE):
        pdu = encode_spat(demo_spat(t, plan, base_moy, 4242), 4242)
        blob += struct.pack(">H", len(pdu)) + pdu
    with open(os.path.join(OUT_ASSETS, "demo_spat.bin"), "wb") as f:
        f.write(blob)
    print("demo map:", len(demo_map_pdu), "bytes;", len(inter["laneSet"]), "lanes; spat cycle:", len(blob), "bytes")
    json.dump({"ids": {f"{k[0]}:{k[1]}": v for k, v in ids.items()}}, open(os.path.join(OUT_ASSETS, "..", "..", "..", "test", "resources", "cits", "demo_ids.json"), "w"))
    vectors.append({"kind": "map", "pdu": demo_map_pdu.hex(), "station": 4242, "version": 2, "demo": True})

    # full frames (802.11 + GN + BTP) for the integration test
    frames = []
    spat_demo_pdu = encode_spat(demo_spat(10, plan, base_moy, 4242), 4242)
    for secured in (False, True):
        frames.append({"kind": "frame-spat", "secured": secured, "port": 2004, "lat7": DEMO_LAT7, "lon7": DEMO_LON7,
                       "frame": wrap_frame(spat_demo_pdu, 2004, DEMO_LAT7, DEMO_LON7, secured).hex(),
                       "pdu": spat_demo_pdu.hex()})
        frames.append({"kind": "frame-map", "secured": secured, "port": 2003, "lat7": DEMO_LAT7, "lon7": DEMO_LON7,
                       "frame": wrap_frame(demo_map_pdu, 2003, DEMO_LAT7, DEMO_LON7, secured).hex(),
                       "pdu": demo_map_pdu.hex()})

    os.makedirs(os.path.dirname(OUT_VECTORS), exist_ok=True)
    import gzip
    with gzip.GzipFile(OUT_VECTORS, "wb", mtime=0) as f:      # mtime=0: reproducible output
        f.write(json.dumps({"vectors": vectors, "frames": frames}, separators=(",", ":")).encode())
    print("vectors:", len(vectors), "->", OUT_VECTORS, os.path.getsize(OUT_VECTORS) // 1024, "KiB")


if __name__ == "__main__":
    main()

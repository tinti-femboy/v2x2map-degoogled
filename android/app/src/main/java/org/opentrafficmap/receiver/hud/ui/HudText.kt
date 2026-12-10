package org.opentrafficmap.receiver.hud.ui

/**
 * Every word the HUD draws, in English and German. Kept in code (not resources) so the drawing code can
 * be rendered on a plain JVM; pick the language with [HudText.of].
 */
enum class S(val en: String, val de: String) {
    PAGE_RIDE("RIDE", "FAHRT"),
    PAGE_ANALYSIS("ANALYSIS", "ANALYSE"),
    PAGE_V2X("V2X", "V2X"),

    ADV_HOLD("HOLD", "HALTEN"),
    ADV_SPEED_UP("SPEED UP", "SCHNELLER"),
    ADV_SLOW_DOWN("EASE OFF", "LANGSAMER"),
    ADV_STOP("STOP", "ANHALTEN"),
    ADV_STOP_FAR("RED AHEAD", "ROT VORAUS"),
    ADV_WAIT("WAIT", "WARTEN"),
    ADV_GO("GO", "LOS"),
    ADV_CLEAR("KEEP GOING", "DURCHFAHREN"),
    ADV_NONE("NO SIGNAL AHEAD", "KEINE AMPEL VORAUS"),
    ADV_NO_TIMING("SIGNAL – NO TIMING", "AMPEL – KEINE ZEITEN"),
    ADV_STALE("SIGNAL DATA STALE", "AMPELDATEN VERALTET"),

    ON_ARRIVAL_GREEN("green on arrival", "Grün bei Ankunft"),
    ON_ARRIVAL_YELLOW("amber on arrival", "Gelb bei Ankunft"),
    ON_ARRIVAL_RED("red on arrival", "Rot bei Ankunft"),
    ON_ARRIVAL_UNKNOWN("outside forecast", "außerhalb der Prognose"),
    MARGIN("margin", "Reserve"),
    WAIT_ABOUT("standing ~", "Wartezeit ~"),
    NEXT_GREEN_IN("green in", "Grün in"),
    RED_IN("red in", "Rot in"),
    AMBER_IN("amber in", "Gelb in"),
    ENDS_IN("ends in", "endet in"),
    ETA("ETA", "Ankunft"),
    TO_STOP_LINE("to stop line", "bis Haltelinie"),
    RSU_ADVISORY("RSU", "RSU"),
    LIMIT("limit", "Limit"),

    SIG_GREEN("GREEN", "GRÜN"),
    SIG_GREEN_PERMISSIVE("GREEN (yield)", "GRÜN (Vorrang beachten)"),
    SIG_YELLOW("AMBER", "GELB"),
    SIG_RED("RED", "ROT"),
    SIG_RED_AMBER("GET READY", "GLEICH GRÜN"),
    SIG_FLASH_RED("FLASHING RED", "ROT BLINKT"),
    SIG_FLASH_YELLOW("FLASHING AMBER", "GELB BLINKT"),
    SIG_DARK("SIGNAL OFF", "AMPEL AUS"),
    SIG_UNKNOWN("NO DATA", "KEINE DATEN"),
    GROUP("group", "Gruppe"),
    CLOCK_RSU("RSU clock", "RSU-Uhr"),
    CLOCK_PHONE("phone clock", "Handy-Uhr"),
    AGE("age", "Alter"),
    LANE("lane", "Spur"),
    LANE_BIKE("bike lane", "Radspur"),
    LANE_VEHICLE("lane", "Fahrspur"),
    MANEUVERS_INHERITED("signals of neighbouring lane", "Signale der Nachbarspur"),

    IDLE_TITLE("Looking for intersections", "Suche nach Kreuzungen"),
    IDLE_NEAREST("nearest", "nächste"),
    IDLE_NO_GPS("waiting for GPS", "warte auf GPS"),
    IDLE_NO_MAP("no MAP heard yet – is the receiver connected?", "noch keine MAP – Empfänger verbunden?"),
    IDLE_SPAT_LIVE("SPAT live", "SPAT aktiv"),
    IDLE_MAP_ONLY("MAP only", "nur MAP"),

    STATS_DISTANCE("DISTANCE", "STRECKE"),
    STATS_MOVING("MOVING", "BEWEGT"),
    STATS_AVG("AVG", "Ø"),
    STATS_MAX("MAX", "MAX"),
    STATS_STOPS("STOPS", "HALTE"),
    STATS_GREEN("ON GREEN", "BEI GRÜN"),
    STATS_RED_WAIT("RED WAIT", "ROT-WARTEN"),
    STATS_CLIMB("CLIMB", "ANSTIEG"),
    STATS_TIME("TIME", "ZEIT"),

    CH_SPEED("SPEED", "GESCHWINDIGKEIT"),
    CH_TIMESPACE("TIME–SPACE", "ZEIT–WEG"),
    CH_ACCEL("ACCELERATION", "BESCHLEUNIGUNG"),
    CH_CROSSINGS("STOP-LINE CROSSINGS", "HALTELINIEN-PASSAGEN"),
    CH_NO_CROSSINGS("none yet", "noch keine"),
    CH_NO_APPROACH("ride towards a signalised intersection", "auf eine Ampel zufahren"),
    CH_MSGS("MESSAGES PER SECOND", "NACHRICHTEN PRO SEKUNDE"),
    CH_RADAR("RADAR", "RADAR"),
    HEADING("HDG", "KURS"),
    HEADING_UNKNOWN("no heading yet", "noch kein Kurs"),
    MAP_CREDIT("© OpenStreetMap", "© OpenStreetMap"),
    CH_ALERTS("ALERTS", "WARNUNGEN"),
    CH_NO_ALERTS("all quiet", "alles ruhig"),
    CH_AVG("avg", "Ø"),
    CH_NOW("now", "jetzt"),
    CH_STOPPED("stopped", "Halt"),

    NET_STATIONS("stations", "Stationen"),
    NET_RSUS("RSUs", "RSUs"),
    NET_SIGNED("signed", "signiert"),
    NET_RATE("msg/s", "Msg/s"),
    NET_MODELS("intersections", "Kreuzungen"),
    NET_NEAREST_RSU("nearest RSU", "nächste RSU"),

    AL_HAZARD("Hazard", "Gefahr"),
    AL_SIGNAL_FLASH("Signal in flash mode – treat as unsignalised", "Ampel blinkt – wie ungeregelt behandeln"),
    AL_SIGNAL_FAILURE("Signal failure", "Ampelstörung"),
    AL_SIGNAL_OFF("Signal switched off", "Ampel ausgeschaltet"),
    AL_NO_SPAT("Intersection map known, no signal data", "Kreuzung bekannt, keine Ampeldaten"),
    AL_GPS_POOR("GPS accuracy poor", "GPS-Genauigkeit schlecht"),
    AL_GPS_LOST("GPS fix lost", "GPS-Fix verloren"),
    AL_DATA_STALE("Signal data is old – advice paused", "Ampeldaten alt – Empfehlung pausiert"),

    AHEAD("ahead", "voraus"),
    BEHIND("behind", "hinten"),
    LEFT("left", "links"),
    RIGHT("right", "rechts"),
    DEMO("DEMO", "DEMO"),
    CLOSE("close", "schließen"),
    KMH_PER_S("km/h per s", "km/h pro s"),
    SECONDS_SHORT("s", "s"),
    MIN_SHORT("min", "min"),
    CAUSE("cause", "Ursache"),
    ;
}

interface HudText {
    fun t(k: S): String

    /** Language of the texts (for things formatted rather than looked up, such as compass points). */
    val german: Boolean get() = false

    /** Short description of a DENM cause for the alerts list. */
    fun cause(c: org.opentrafficmap.receiver.DenmParser.Cause): String

    companion object {
        private val EN_CAUSES = mapOf(
            1 to "Traffic condition", 2 to "Accident", 3 to "Road works", 6 to "Adverse road condition",
            9 to "Hazardous surface", 10 to "Obstacle on road", 11 to "Animal on road", 12 to "Person on road",
            14 to "Wrong-way driver", 15 to "Rescue work", 17 to "Extreme weather", 18 to "Poor visibility",
            19 to "Heavy rain / snow", 26 to "Slow vehicle", 27 to "End of queue", 91 to "Vehicle breakdown",
            92 to "Post-crash", 93 to "Person in trouble", 94 to "Stationary vehicle", 95 to "Emergency vehicle",
            96 to "Dangerous curve", 97 to "Collision risk", 98 to "Signal violation", 99 to "Dangerous situation",
        )

        fun of(german: Boolean): HudText = object : HudText {
            override val german: Boolean get() = german
            override fun t(k: S): String = if (german) k.de else k.en
            override fun cause(c: org.opentrafficmap.receiver.DenmParser.Cause): String =
                if (german) c.label() + c.sublabel().let { sub -> if (sub.isNotEmpty() && !sub.startsWith("/")) " $sub" else "" }
                else EN_CAUSES[c.causeCode] ?: "Code ${c.causeCode}"
        }
    }
}

package org.opentrafficmap.receiver.cits

/** Thrown for truncated or inconsistent UPER data. Parsers catch it and return `null`/partial results. */
class UperException(message: String) : Exception(message)

/**
 * Bit reader for ITU-T X.691 *unaligned* PER (UPER), the encoding ETSI uses for
 * every C-ITS facility message. Only the pieces needed by SPATEM/MAPEM exist here.
 *
 * Conventions used by the callers:
 *  * a constrained whole number is stored as `value - lowerBound` in the minimum
 *    number of bits for the range (also for ranges above 64k, unlike aligned PER);
 *  * a SEQUENCE has an optional extension bit, then one presence bit per
 *    OPTIONAL/DEFAULT root component, in declaration order;
 *  * when the extension bit was 1, [skipExtensionAdditions] must be called after
 *    the root components so the next field is read from the right position.
 */
class UperReader(private val data: ByteArray, startByte: Int = 0, endByte: Int = data.size) {

    var pos: Int = startByte * 8
        private set
    private val limit: Int = minOf(endByte, data.size) * 8

    val bitsLeft: Int get() = limit - pos

    fun bit(): Int {
        if (pos >= limit) throw UperException("end of data at bit $pos")
        val v = (data[pos ushr 3].toInt() ushr (7 - (pos and 7))) and 1
        pos++
        return v
    }

    fun flag(): Boolean = bit() == 1

    /** Unsigned bit field of [n] bits (0..63). */
    fun bits(n: Int): Long {
        if (n < 0 || n > 63) throw UperException("bad field width $n")
        if (pos + n > limit) throw UperException("end of data at bit $pos (need $n)")
        var v = 0L
        for (i in 0 until n) v = (v shl 1) or bit().toLong()
        return v
    }

    fun int(n: Int): Int = bits(n).toInt()

    fun skip(n: Int) {
        if (n < 0 || pos + n > limit) throw UperException("cannot skip $n bits at $pos")
        pos += n
    }

    /** INTEGER (lo..hi) -> value. */
    fun constrained(lo: Long, hi: Long): Long {
        val range = hi - lo + 1
        if (range <= 1) return lo
        val nbits = 64 - java.lang.Long.numberOfLeadingZeros(range - 1)
        val v = bits(nbits)
        if (v > range - 1) throw UperException("value $v out of range $lo..$hi")
        return lo + v
    }

    fun constrainedInt(lo: Int, hi: Int): Int = constrained(lo.toLong(), hi.toLong()).toInt()

    /** Unconstrained length determinant (X.691 11.9.3.5-8); fragmentation is not supported. */
    fun lengthDeterminant(): Int {
        if (bit() == 0) return int(7)
        if (bit() == 0) return int(14)
        throw UperException("fragmented length")
    }

    /** "Normally small" non-negative whole number (used for extension indices). */
    fun normallySmall(): Int {
        if (bit() == 0) return int(6)
        // semi-constrained: length + octets
        val len = lengthDeterminant()
        if (len > 4) throw UperException("huge normally-small value")
        return bits(len * 8).toInt()
    }

    /** Skip an open type: length determinant followed by that many octets. */
    fun skipOpenType() {
        val len = lengthDeterminant()
        skip(len * 8)
    }

    /**
     * Call after the root components of a SEQUENCE whose extension bit was set:
     * consumes the addition-presence bitmap and each present addition (open type).
     */
    fun skipExtensionAdditions() {
        val n = if (bit() == 0) int(6) + 1 else throw UperException("too many extension additions")
        val present = BooleanArray(n) { bit() == 1 }
        for (p in present) if (p) skipOpenType()
    }

    /** IA5String (SIZE(lo..hi)) with the default 7-bit character width. */
    fun ia5String(lo: Int, hi: Int): String {
        val n = constrainedInt(lo, hi)
        val sb = StringBuilder(n)
        repeat(n) { sb.append(int(7).toChar()) }
        return sb.toString()
    }

    /**
     * ENUMERATED with [rootCount] root values. If [extensible], a leading bit says
     * whether the value lies in the extension (returned as `-1`: "unknown").
     */
    fun enumerated(rootCount: Int, extensible: Boolean): Int {
        if (extensible && bit() == 1) { normallySmall(); return -1 }
        return constrainedInt(0, rootCount - 1)
    }

    /** `SEQUENCE (SIZE(1..4)) OF RegionalExtension`: region id + open type each. */
    fun skipRegionalList() {
        val n = constrainedInt(1, 4)
        repeat(n) { skipRegionalExtension() }
    }

    /** One `RegionalExtension`: RegionId (0..255) followed by an open type. */
    fun skipRegionalExtension() {
        skip(8)
        skipOpenType()
    }
}

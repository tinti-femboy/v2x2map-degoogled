package android.graphics

/** JVM stand-in for `android.graphics.Color` (the stub android.jar returns zeros). Test sources only. */
class Color {
    companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
        const val TRANSPARENT = 0
        const val RED = 0xFFFF0000.toInt()
        const val GREEN = 0xFF00FF00.toInt()
        const val BLUE = 0xFF0000FF.toInt()
        const val YELLOW = 0xFFFFFF00.toInt()
        const val GRAY = 0xFF888888.toInt()

        @JvmStatic fun argb(a: Int, r: Int, g: Int, b: Int): Int =
            ((a and 255) shl 24) or ((r and 255) shl 16) or ((g and 255) shl 8) or (b and 255)
        @JvmStatic fun rgb(r: Int, g: Int, b: Int): Int = argb(255, r, g, b)
        @JvmStatic fun alpha(c: Int): Int = c ushr 24
        @JvmStatic fun red(c: Int): Int = (c shr 16) and 255
        @JvmStatic fun green(c: Int): Int = (c shr 8) and 255
        @JvmStatic fun blue(c: Int): Int = c and 255
        @JvmStatic fun parseColor(s: String): Int {
            val h = s.removePrefix("#")
            val v = h.toLong(16)
            return if (h.length == 6) (0xFF000000L or v).toInt() else v.toInt()
        }
    }
}

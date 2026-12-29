package dev.unidroid.library

import kotlin.math.abs
import kotlin.math.pow

/** The one flat colour a game's title card is painted in, taken from its own picture, and what can be read on it. */
class Field(val ground: Int, val over: Int, val quiet: Int) {
    companion object {
        /** What the colour comes from: a hue (0..360) and how much colour there is (0..1). */
        class Tone(val hue: Float, val colour: Float)

        /** The hue that covers most of a picture, counting strong colours more than pale ones. */
        fun tone(argb: IntArray): Tone {
            val sum = FloatArray(24); val x = FloatArray(24); val all = argb.size.coerceAtLeast(1); var strong = 0f
            for (c in argb) {
                val r = ((c shr 16) and 255) / 255f; val g = ((c shr 8) and 255) / 255f; val b = (c and 255) / 255f
                val hi = maxOf(r, g, b); val lo = minOf(r, g, b); val d = hi - lo; if (hi < 0.08f || d < 0.04f) continue
                val h = (when (hi) { r -> (g - b) / d % 6; g -> (b - r) / d + 2; else -> (r - g) / d + 4 } * 60 + 360) % 360
                val w = d / hi * d.pow(0.5f); val i = (h / 15).toInt().coerceIn(0, 23); sum[i] += w; x[i] += w * h; strong += w
            }
            var best = 0; var top = -1f
            for (i in 0 until 24) { val s = sum[i] + 0.5f * (sum[(i + 1) % 24] + sum[(i + 23) % 24]); if (s > top) { top = s; best = i } }
            return if (sum[best] <= 0f) Tone(210f, 0f) else Tone(x[best] / sum[best], (strong / all * 3.2f).coerceIn(0f, 1f))
        }

        /** A game without a picture gets one of these by its name, always the same. */
        fun toneOf(name: String) = Tone(floatArrayOf(8f, 45f, 150f, 200f, 265f, 325f)[abs(name.hashCode() % 6)], 0.9f)

        /**
         * By day a light, clear field for yellow to cyan and a deep one for red, blue and violet: where each looks like itself.
         * At night always the deep one, so that the card doesn't light up a dark room.
         */
        fun of(t: Tone, night: Boolean): Field {
            val bright = !night && t.hue in 38f..198f
            val s = if (t.colour < 0.06f) 0.10f else (0.45f + 0.5f * t.colour).coerceAtMost(0.88f)
            val ground = withLight(t.hue, s, if (bright) 0.52f else if (night) 0.055f else 0.095f)
            val over = if (bright) withLight(t.hue, 0.6f, 0.006f) else withLight(t.hue, 0.25f, 0.95f)
            var share = 0.72f; while (share < 1f && contrast(mix(ground, over, share), ground) < 4.7f) share += 0.04f
            return Field(ground, over, mix(ground, over, share.coerceAtMost(1f)))
        }
        /** Unidroid's own. */
        fun own(night: Boolean) = if (night) Field(0xFFE3B20C.toInt(), 0xFF1C1703.toInt(), 0xFF3B3108.toInt()) else Field(0xFFFFCB1F.toInt(), 0xFF1C1703.toInt(), 0xFF4A3E0C.toInt())

        fun mix(a: Int, b: Int, share: Float): Int {
            fun ch(s: Int) = Math.round(((a shr s) and 255) * (1 - share) + ((b shr s) and 255) * share)
            return (255 shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0) }
        fun light(c: Int): Float { fun l(s: Int): Double { val v = ((c shr s) and 255) / 255.0; return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) }; return (0.2126 * l(16) + 0.7152 * l(8) + 0.0722 * l(0)).toFloat() }
        fun contrast(a: Int, b: Int): Float { val x = light(a) + 0.05f; val y = light(b) + 0.05f; return if (x > y) x / y else y / x }
        private fun withLight(h: Float, s: Float, target: Float): Int { var lo = 0f; var hi = 1f; repeat(16) { val m = (lo + hi) / 2; if (light(hsl(h, s, m)) < target) lo = m else hi = m }; return hsl(h, s, (lo + hi) / 2) }
        fun hsl(h: Float, s: Float, l: Float): Int {
            val c = (1 - abs(2 * l - 1)) * s; val x = c * (1 - abs(h / 60 % 2 - 1)); val m = l - c / 2
            val (r, g, b) = when ((h / 60).toInt() % 6) { 0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x); 3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x) }
            fun v(f: Float) = Math.round((f + m) * 255).coerceIn(0, 255)
            return (255 shl 24) or (v(r) shl 16) or (v(g) shl 8) or v(b)
        }
    }
}

package dev.unidroid.hybrid

import kotlin.math.abs

/**
 * In Direct3D a picture's first line is its top, in OpenGL its bottom. Unity hides that where its camera matrices are
 * involved: on a PC it turns them over while drawing into a texture, here it doesn't. A program that places its corners
 * without them (full-screen effects, copies from one picture to the next, tables of colours) instead has the turn compiled
 * in: "a point further up is further down in the texture". On OpenGL that would draw everything upside down. The same goes
 * for programs that look up what is already on the screen behind an object.
 *
 * Whether a program does so can't be seen from its text in any simple way, so it is tried out: the vertex program runs
 * here for three points, with every matrix doing nothing and every other value 1.
 */
object UpsideDown {
    /** [picture]: the whole picture has to be turned over; [lookups]: outputs (number of their TEXCOORD) with a position on the screen that has to be. */
    class Verdict(val picture: Boolean, val lookups: List<Int>)
    private val fine = Verdict(false, emptyList())

    /** [constants]: the values in each slot, by their number; [matrix]: whether one belongs to a matrix. */
    fun check(program: ByteArray, constants: (slot: Int, index: Int) -> Int, matrix: (slot: Int, index: Int) -> Boolean): Verdict = try {
        val p = Program(program); var cameras = false
        val place = p.outputs.first { it.name == "SV_Position" || it.system == 1 }
        // the corners of a full-screen triangle or square: by number, or as places with the texture position along
        fun corners(along: Boolean) = listOf(0f to 0f, 1f to 0f, 0f to 1f).mapIndexed { n, at -> p.run({ slot, i -> if (matrix(slot, i)) cameras = true; constants(slot, i) }) { name, _, c ->
            val v = if (c == 0) at.first else at.second
            when (name) {
                "SV_VertexID" -> n
                "POSITION" -> (if (c < 2) v else if (c == 2) 0f else 1f).toRawBits()
                "TEXCOORD" -> if (along && c < 2) v.toRawBits() else 0
                "SV_InstanceID", "BLENDINDICES" -> 0
                else -> 1f.toRawBits()
            }
        } }
        val still = corners(false)
        if (cameras) judge(p, place, still, true) else judge(p, place, corners(true), false)
    } catch (e: Exception) { fine }

    private fun judge(p: Program, place: Signature, all: List<Array<IntArray>>, cameras: Boolean): Verdict {
        fun at(v: Int, s: Signature, c: Int) = Float.fromBits(all[v][s.register][c])
        val x = FloatArray(3) { at(it, place, 0) / at(it, place, 3) }; val y = FloatArray(3) { at(it, place, 1) / at(it, place, 3) }
        val area = (x[1] - x[0]) * (y[2] - y[0]) - (x[2] - x[0]) * (y[1] - y[0])
        if (!area.isFinite() || abs(area) < 1e-6f) return fine
        /** How much a value changes across the screen: to the right, and upwards. */
        fun slope(s: Signature, c: Int): Pair<Float, Float> {
            val a = at(1, s, c) - at(0, s, c); val b = at(2, s, c) - at(0, s, c)
            return (a * (y[2] - y[0]) - b * (y[1] - y[0])) / area to (b * (x[1] - x[0]) - a * (x[2] - x[0])) / area
        }
        val others = p.outputs.filter { it !== place && it.name == "TEXCOORD" }
        if (!cameras) {
            for (s in others) for (c in 0..3) if (s.mask shr c and 1 != 0) {
                val (right, up) = slope(s, c)
                if (abs(up) > 1e-4f && abs(right) < 1e-4f) return Verdict(up < 0, emptyList())
            }
            return fine
        }
        return Verdict(false, others.filter { s -> s.mask and 11 == 11 && slope(s, 0).let { (r, u) -> near(r, .5f) && near(u, 0f) } && slope(s, 1).let { (r, u) -> near(r, 0f) && near(u, -.5f) } &&
            (0..2).all { near(at(it, s, 3), at(it, place, 3)) && near(at(it, s, 0), (at(it, place, 0) + at(it, place, 3)) / 2) } }.map { it.index })
    }
    private fun near(a: Float, b: Float) = abs(a - b) < 1e-3f

    private class Signature(val name: String, val index: Int, val system: Int, val register: Int, val mask: Int)

    /** Direct3D's shader bytecode, as much of it as such programs use. Texture lookups give 0. */
    private class Program(private val b: ByteArray) {
        private fun i(at: Int) = (b[at].toInt() and 255) or (b[at + 1].toInt() and 255 shl 8) or (b[at + 2].toInt() and 255 shl 16) or (b[at + 3].toInt() shl 24)
        private val chunks = List(i(28)) { i(32 + 4 * it) }.associateBy { String(b, it, 4, Charsets.ISO_8859_1) }
        private fun signature(vararg names: Pair<String, Int>): List<Signature> {
            val (name, extra) = names.first { it.first in chunks }; val start = chunks.getValue(name) + 8; val size = 24 + (if (extra > 0) 4 else 0) + (if (extra > 1) 4 else 0)
            return List(i(start)) { val e = start + 8 + it * size + (if (extra > 0) 4 else 0); val n = start + i(e); Signature(String(b, n, (n until b.size).first { k -> b[k] == 0.toByte() } - n, Charsets.ISO_8859_1).let { s -> if (s.startsWith("SV_", true)) SYSTEM[s.lowercase()] ?: s else s.uppercase() }, i(e + 4), i(e + 8), i(e + 16), i(e + 20) and 15) }
        }
        val inputs = signature("ISGN" to 0, "ISG1" to 2); val outputs = signature("OSGN" to 0, "OSG5" to 1, "OSG1" to 2)
        private val code: IntArray = (chunks["SHEX"] ?: chunks.getValue("SHDR")).let { c -> IntArray(i(c + 12)) { k -> i(c + 8 + 4 * k) } }

        private inner class Operand(val type: Int, val kind: Int, val bits: Int, val index: Int, val sub: Int, val relative: Operand?, val value: IntArray?, val change: Int) {
            /** Which of the four values goes to place [c]. */
            fun from(c: Int) = when (kind) { 1 -> bits shr 2 * c and 3; 2 -> bits and 3; else -> c }
        }
        private var pos = 0
        private fun operand(): Operand {
            val t = code[pos++]; var change = 0; var more = t < 0
            while (more) { val e = code[pos++]; if (e and 63 == 1) change = e shr 6 and 255; more = e < 0 }
            val type = t shr 12 and 255; val count = t and 3
            if (type == 4) { val v = if (count == 1) code[pos++].let { intArrayOf(it, it, it, it) } else IntArray(4) { code[pos++] }; return Operand(type, 1, 0xE4, 0, 0, null, v, change) }
            check(type != 5) { "doubles" }
            var relative: Operand? = null; val at = IntArray(3)
            for (d in 0 until (t shr 20 and 3)) when (t shr 22 + 3 * d and 7) { 0 -> at[d] = code[pos++]; 2 -> relative = operand(); 3 -> { at[d] = code[pos++]; relative = operand() }; else -> error("index") }
            val kind = if (count == 2) t shr 2 and 3 else 2
            return Operand(type, kind, if (count == 2) t shr 4 and 255 else 0, if (t shr 20 and 3 == 2) at[1] else at[0], at[0], relative, null, change)
        }

        fun run(constant: (Int, Int) -> Int, input: (String, Int, Int) -> Int): Array<IntArray> {
            val temps = Array(256) { IntArray(4) }; val out = Array(40) { IntArray(4) }; val arrays = HashMap<Int, Array<IntArray>>(); var table = IntArray(0)
            fun get(o: Operand): IntArray {
                val r = o.index + (o.relative?.let { get(it)[0] } ?: 0)
                val v = IntArray(4) { c -> val f = o.from(c)
                    when (o.type) {
                        0 -> temps[r][f]; 2 -> out[r][f]; 3 -> arrays[o.sub]?.getOrNull(r)?.get(f) ?: 0; 4 -> o.value!![f]
                        1 -> inputs.firstOrNull { it.register == r && it.mask shr f and 1 != 0 }?.let { s -> input(s.name, s.index, f - Integer.numberOfTrailingZeros(s.mask)) } ?: 0
                        8 -> constant(o.sub, r * 4 + f); 9 -> table.getOrElse(r * 4 + f) { 0 }; else -> 0
                    } }
                return v
            }
            pos = 2; val open = ArrayDeque<Boolean>()       // for each "if" around: whether this branch runs
            var steps = 0
            while (pos < code.size) {
                val at = pos; val t = code[pos++]; val op = t and 2047
                check(steps++ < 4000) { "too long" }
                if (op == 53) { val n = code[pos]; if (t ushr 11 == 3) table = code.copyOfRange(at + 2, at + n); pos = at + n; continue }
                val next = at + (t shr 24 and 127); var more = t < 0; while (more) more = code[pos++] < 0
                if (op in 88..106 || op in 143..162 || op == 58) { if (op == 105) arrays[code[at + 1]] = Array(code[at + 2]) { IntArray(4) }; pos = next; continue }
                val runs = open.all { it }
                when (op) {
                    31 -> { open.addLast(if (runs) (get(operand())[0] != 0) == (t shr 18 and 1 == 1) else false); pos = next; continue }
                    18 -> { val was = open.removeLast(); open.addLast(!was); pos = next; continue }
                    21 -> { open.removeLast(); pos = next; continue }
                }
                if (!runs) { pos = next; continue }
                if (op == 62) break
                check(op !in setOf(2, 3, 4, 5, 6, 7, 8, 10, 22, 23, 44, 48, 63, 76)) { "loops" }
                val l = ArrayList<Operand>(); while (pos < next) l += operand(); pos = next
                fun put(o: Operand, v: (Int) -> Int) {
                    if (o.type == 13) return
                    val to = when (o.type) { 0 -> temps[o.index]; 2 -> out[o.index]; 3 -> arrays[o.sub]?.getOrNull(o.index + (o.relative?.let { get(it)[0] } ?: 0)) ?: return; else -> return }
                    val made = IntArray(4) { if (o.bits shr it and 1 != 0) v(it) else to[it] }; made.copyInto(to)
                }
                fun f(o: Operand): FloatArray = get(o).let { v -> FloatArray(4) { c -> var x = Float.fromBits(v[c]); if (o.change and 2 != 0) x = abs(x); if (o.change and 1 != 0) x = -x; x } }
                fun n(o: Operand): IntArray = get(o).let { v -> if (o.change and 1 != 0) IntArray(4) { -v[it] } else v }
                val full = t shr 13 and 1 != 0
                fun float(v: (Int) -> Float) = put(l[0]) { c -> v(c).let { if (full) it.coerceIn(0f, 1f) else it }.toRawBits() }
                fun yes(v: (Int) -> Boolean) = put(l[0]) { if (v(it)) -1 else 0 }
                fun sum(k: Int) { val a = f(l[1]); val e = f(l[2]); val s = (0 until k).sumOf { (a[it] * e[it]).toDouble() }.toFloat(); float { s } }
                when (op) {
                    0 -> { val a = f(l[1]); val e = f(l[2]); float { a[it] + e[it] } }
                    56 -> { val a = f(l[1]); val e = f(l[2]); float { a[it] * e[it] } }
                    14 -> { val a = f(l[1]); val e = f(l[2]); float { a[it] / e[it] } }
                    50 -> { val a = f(l[1]); val e = f(l[2]); val g = f(l[3]); float { a[it] * e[it] + g[it] } }
                    51 -> { val a = f(l[1]); val e = f(l[2]); float { minOf(a[it], e[it]) } }
                    52 -> { val a = f(l[1]); val e = f(l[2]); float { maxOf(a[it], e[it]) } }
                    15 -> sum(2); 16 -> sum(3); 17 -> sum(4)
                    54 -> if (l[1].change != 0 || full) { val a = f(l[1]); float { a[it] } } else { val a = get(l[1]); put(l[0]) { a[it] } }
                    55 -> { val w = get(l[1]); val a = f(l[2]); val e = f(l[3]); put(l[0]) { if (w[it] != 0) a[it].toRawBits() else e[it].toRawBits() } }
                    25 -> { val a = f(l[1]); float { Math.pow(2.0, a[it].toDouble()).toFloat() } }
                    26 -> { val a = f(l[1]); float { a[it] - kotlin.math.floor(a[it]) } }
                    47 -> { val a = f(l[1]); float { (Math.log(a[it].toDouble()) / Math.log(2.0)).toFloat() } }
                    64 -> { val a = f(l[1]); float { Math.rint(a[it].toDouble()).toFloat() } }
                    65 -> { val a = f(l[1]); float { kotlin.math.floor(a[it]) } }
                    66 -> { val a = f(l[1]); float { kotlin.math.ceil(a[it]) } }
                    67 -> { val a = f(l[1]); float { kotlin.math.truncate(a[it]) } }
                    68 -> { val a = f(l[1]); float { 1 / kotlin.math.sqrt(a[it]) } }
                    75 -> { val a = f(l[1]); float { kotlin.math.sqrt(a[it]) } }
                    129 -> { val a = f(l[1]); float { 1 / a[it] } }
                    77 -> { val a = f(l[2]); put(l[0]) { kotlin.math.sin(a[it]).toRawBits() }; put(l[1]) { kotlin.math.cos(a[it]).toRawBits() } }
                    24 -> { val a = f(l[1]); val e = f(l[2]); yes { a[it] == e[it] } }
                    57 -> { val a = f(l[1]); val e = f(l[2]); yes { a[it] != e[it] } }
                    29 -> { val a = f(l[1]); val e = f(l[2]); yes { a[it] >= e[it] } }
                    49 -> { val a = f(l[1]); val e = f(l[2]); yes { a[it] < e[it] } }
                    27, 28 -> { val a = f(l[1]); put(l[0]) { a[it].toInt() } }
                    43 -> { val a = n(l[1]); float { a[it].toFloat() } }
                    86 -> { val a = n(l[1]); float { (a[it].toLong() and 0xFFFFFFFFL).toFloat() } }
                    1 -> { val a = n(l[1]); val e = n(l[2]); put(l[0]) { a[it] and e[it] } }
                    60 -> { val a = n(l[1]); val e = n(l[2]); put(l[0]) { a[it] or e[it] } }
                    87 -> { val a = n(l[1]); val e = n(l[2]); put(l[0]) { a[it] xor e[it] } }
                    59 -> { val a = n(l[1]); put(l[0]) { a[it].inv() } }
                    40 -> { val a = n(l[1]); put(l[0]) { -a[it] } }
                    30 -> { val a = n(l[1]); val e = n(l[2]); put(l[0]) { a[it] + e[it] } }
                    35, 82 -> { val a = n(l[1]); val e = n(l[2]); val g = n(l[3]); put(l[0]) { a[it] * e[it] + g[it] } }
                    38, 81 -> { val a = n(l[2]); val e = n(l[3]); put(l[1]) { a[it] * e[it] } }
                    36 -> { val a = n(l[1]); val e = n(l[2]); put(l[0]) { maxOf(a[it], e[it]) } }
                    37 -> { val a = n(l[1]); val e = n(l[2]); put(l[0]) { minOf(a[it], e[it]) } }
                    83 -> { val a = n(l[1]); val e = n(l[2]); put(l[0]) { if (Integer.compareUnsigned(a[it], e[it]) > 0) a[it] else e[it] } }
                    84 -> { val a = n(l[1]); val e = n(l[2]); put(l[0]) { if (Integer.compareUnsigned(a[it], e[it]) < 0) a[it] else e[it] } }
                    78 -> { val a = n(l[2]); val e = n(l[3]); put(l[0]) { if (e[it] == 0) -1 else Integer.divideUnsigned(a[it], e[it]) }; put(l[1]) { if (e[it] == 0) -1 else Integer.remainderUnsigned(a[it], e[it]) } }
                    32 -> { val a = n(l[1]); val e = n(l[2]); yes { a[it] == e[it] } }
                    39 -> { val a = n(l[1]); val e = n(l[2]); yes { a[it] != e[it] } }
                    33 -> { val a = n(l[1]); val e = n(l[2]); yes { a[it] >= e[it] } }
                    34 -> { val a = n(l[1]); val e = n(l[2]); yes { a[it] < e[it] } }
                    79 -> { val a = n(l[1]); val e = n(l[2]); yes { Integer.compareUnsigned(a[it], e[it]) < 0 } }
                    80 -> { val a = n(l[1]); val e = n(l[2]); yes { Integer.compareUnsigned(a[it], e[it]) >= 0 } }
                    41 -> { val a = n(l[1]); val e = n(l[2]); put(l[0]) { a[it] shl (e[it] and 31) } }
                    42 -> { val a = n(l[1]); val e = n(l[2]); put(l[0]) { a[it] shr (e[it] and 31) } }
                    85 -> { val a = n(l[1]); val e = n(l[2]); put(l[0]) { a[it] ushr (e[it] and 31) } }
                    138 -> { val w = n(l[1]); val o = n(l[2]); val a = n(l[3]); put(l[0]) { c -> val k = w[c] and 31; if (k == 0) 0 else (a[c] ushr (o[c] and 31)) and ((1 shl k) - 1) } }
                    140 -> { val w = n(l[1]); val o = n(l[2]); val a = n(l[3]); val e = n(l[4]); put(l[0]) { c -> val m = ((1 shl (w[c] and 31)) - 1) shl (o[c] and 31); (a[c] shl (o[c] and 31) and m) or (e[c] and m.inv()) } }
                    45, 46, 61, 69, 70, 71, 72, 73, 74, 163, 165, 167 -> put(l[0]) { 0 }
                    else -> error("operation $op")
                }
            }
            return out
        }
    }
    private val SYSTEM = mapOf("sv_position" to "SV_Position", "sv_vertexid" to "SV_VertexID", "sv_instanceid" to "SV_InstanceID")
}

package dev.unidroid.core

/** A Unity editor/player version such as 2019.4.40f1. */
data class UnityVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val type: Char,
    val build: Int,
) : Comparable<UnityVersion> {

    override fun compareTo(other: UnityVersion): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { typeRank(it.type) }, { it.build })

    /** Same release stream (e.g. 2019.4): serialized formats and icalls are usually compatible. */
    fun sameStream(other: UnityVersion) = major == other.major && minor == other.minor

    /** Rough distance used to pick the closest runtime inside a stream. */
    fun distance(other: UnityVersion): Int =
        if (!sameStream(other)) Int.MAX_VALUE else kotlin.math.abs(patch - other.patch) * 100 + kotlin.math.abs(build - other.build)

    override fun toString() = "$major.$minor.$patch$type$build"

    companion object {
        private val FULL = Regex("""(\d{1,4})\.(\d{1,2})\.(\d{1,3})([abfpx])(\d{1,3})""")
        private val SHORT = Regex("""(\d{1,4})\.(\d{1,2})\.(\d{1,3})""")

        fun parse(text: String?): UnityVersion? {
            if (text == null) return null
            val s = text.trim()
            FULL.find(s)?.let { m ->
                val (a, b, c, t, d) = m.destructured
                return UnityVersion(a.toInt(), b.toInt(), c.toInt(), t[0], d.toInt())
            }
            SHORT.find(s)?.let { m ->
                val (a, b, c) = m.destructured
                // "0.0.0" is what stripped builds report; it carries no information.
                if (a == "0") return null
                return UnityVersion(a.toInt(), b.toInt(), c.toInt(), 'f', 0)
            }
            return null
        }

        private fun typeRank(c: Char) = when (c) {
            'a' -> 0
            'b' -> 1
            'f' -> 2
            'p' -> 3
            else -> 2
        }
    }
}

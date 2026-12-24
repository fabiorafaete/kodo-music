package com.youtubelite.app.update

/** A semantic version: `1.10.0` is newer than `1.9.3`, and `1.2.0-alpha.1` is older than `1.2.0`. */
data class SemVer(val numbers: List<Int>, val preRelease: String) : Comparable<SemVer> {
    val isPreRelease: Boolean get() = preRelease.isNotEmpty()

    override fun compareTo(other: SemVer): Int {
        for (i in 0 until maxOf(numbers.size, other.numbers.size)) {
            val order = numbers.getOrElse(i) { 0 }.compareTo(other.numbers.getOrElse(i) { 0 })
            if (order != 0) return order
        }
        return when {
            preRelease == other.preRelease -> 0
            !isPreRelease -> 1
            !other.isPreRelease -> -1
            else -> comparePreRelease(preRelease.split('.'), other.preRelease.split('.'))
        }
    }

    /** Numbers compare as numbers, so `alpha.10` is newer than `alpha.9`. */
    private fun comparePreRelease(a: List<String>, b: List<String>): Int {
        for ((x, y) in a.zip(b)) {
            val n = x.toIntOrNull()
            val m = y.toIntOrNull()
            val order = when {
                n != null && m != null -> n.compareTo(m)
                n != null -> -1
                m != null -> 1
                else -> x.compareTo(y)
            }
            if (order != 0) return order
        }
        return a.size.compareTo(b.size)
    }

    companion object {
        private val FORMAT = Regex("""v?(\d{1,6}(?:\.\d{1,6}){0,3})(?:-([0-9A-Za-z.-]+))?""")

        fun parse(text: String): SemVer? = FORMAT.matchEntire(text.trim())?.destructured
            ?.let { (base, pre) -> SemVer(base.split('.').map(String::toInt), pre) }
    }
}

enum class UpdateChannel {
    /** Final versions only. */
    STABLE,

    /** Also the test versions. */
    ALPHA;

    companion object {
        /** Who installed a test version keeps getting them until choosing another channel. */
        fun defaultFor(version: String): UpdateChannel =
            if (SemVer.parse(version)?.isPreRelease == true) ALPHA else STABLE
    }
}

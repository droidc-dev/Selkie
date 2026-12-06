package io.github.keplersj.selkie.engine

/**
 * A SemVer 2.0.0 version, compared by its precedence rules: build metadata is ignored and a prerelease
 * sorts before its release (`0.1.0-mvp.1` < `0.1.0`). Used for the engine artifact's signed
 * `org.opencontainers.image.version` and `io.github.droidc.selkie.min-version` annotations.
 */
class SemVer private constructor(
    private val core: List<String>,
    private val prerelease: List<String>,
) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        for (i in 0..2) compareNumeric(core[i], other.core[i]).let { if (it != 0) return it }
        if (prerelease.isEmpty() || other.prerelease.isEmpty()) {
            return other.prerelease.size.coerceAtMost(1) - prerelease.size.coerceAtMost(1)
        }
        for (i in 0 until minOf(prerelease.size, other.prerelease.size)) {
            val a = prerelease[i]
            val b = other.prerelease[i]
            val c = when {
                a.isNumeric() && b.isNumeric() -> compareNumeric(a, b)
                a.isNumeric() -> -1
                b.isNumeric() -> 1
                else -> a.compareTo(b)
            }
            if (c != 0) return c
        }
        return prerelease.size.compareTo(other.prerelease.size)
    }

    override fun equals(other: Any?): Boolean = other is SemVer && compareTo(other) == 0
    override fun hashCode(): Int = (core + prerelease).hashCode()
    override fun toString(): String =
        core.joinToString(".") + if (prerelease.isEmpty()) "" else "-" + prerelease.joinToString(".")

    companion object {
        private const val NUMERIC = "0|[1-9][0-9]*"
        private const val IDENT = "[0-9A-Za-z-]+"
        private val PATTERN = Regex(
            "($NUMERIC)\\.($NUMERIC)\\.($NUMERIC)" +
                "(?:-((?:$NUMERIC|[0-9]*[A-Za-z-][0-9A-Za-z-]*)(?:\\.(?:$NUMERIC|[0-9]*[A-Za-z-][0-9A-Za-z-]*))*))?" +
                "(?:\\+($IDENT(?:\\.$IDENT)*))?"
        )

        /** Null unless [value] is exactly a SemVer 2.0.0 version (no `v` prefix, no surrounding space). */
        fun parse(value: String): SemVer? {
            if (value.length > 256) return null
            val m = PATTERN.matchEntire(value) ?: return null
            val pre = m.groupValues[4]
            return SemVer(m.groupValues.subList(1, 4), if (pre.isEmpty()) emptyList() else pre.split('.'))
        }

        private fun String.isNumeric() = all { it in '0'..'9' }

        /** Numeric identifiers have no leading zeros, so length then text orders them without overflow. */
        private fun compareNumeric(a: String, b: String): Int =
            a.length.compareTo(b.length).takeIf { it != 0 } ?: a.compareTo(b)
    }
}

package dev.desx.update

/**
 * SemVer 2.0 parsing/comparison plus the Android versionCode formula used by
 * `.github/workflows/release.yml` (`MAJOR * 10000 + MINOR * 100 + PATCH`).
 */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val prerelease: List<String> = emptyList()
) : Comparable<SemVer> {

    override fun compareTo(other: SemVer): Int {
        compareValues(major, other.major).let { if (it != 0) return it }
        compareValues(minor, other.minor).let { if (it != 0) return it }
        compareValues(patch, other.patch).let { if (it != 0) return it }
        return comparePrerelease(prerelease, other.prerelease)
    }

    private fun comparePrerelease(a: List<String>, b: List<String>): Int {
        if (a.isEmpty() && b.isEmpty()) return 0
        if (a.isEmpty()) return 1
        if (b.isEmpty()) return -1
        val max = maxOf(a.size, b.size)
        for (i in 0 until max) {
            val left = a.getOrNull(i) ?: return -1
            val right = b.getOrNull(i) ?: return 1
            val leftNumeric = left.all { it.isDigit() }
            val rightNumeric = right.all { it.isDigit() }
            val cmp = when {
                leftNumeric && rightNumeric -> left.toLongOrNull()
                    ?.compareTo(right.toLongOrNull() ?: Long.MAX_VALUE) ?: left.compareTo(right)
                leftNumeric -> -1
                rightNumeric -> 1
                else -> left.compareTo(right)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }

    fun versionCode(): Long = major.toLong() * 10000L + minor.toLong() * 100L + patch.toLong()
}

object UpdateVersion {

    private val SEMVER_REGEX = Regex(
        "^(?:v)?(\\d+)\\.(\\d+)\\.(\\d+)(?:-([0-9A-Za-z.-]+))?(?:\\+([0-9A-Za-z.-]+))?$"
    )

    fun parse(raw: String): SemVer? {
        val match = SEMVER_REGEX.matchEntire(raw.trim()) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].toIntOrNull() ?: return null
        val prerelease = match.groupValues[4]
            .takeIf { it.isNotEmpty() }
            ?.split('.')
            .orEmpty()
        return SemVer(major, minor, patch, prerelease)
    }

    fun deriveVersionCode(version: SemVer): Long = version.versionCode()

    fun isPrerelease(versionName: String): Boolean {
        val parsed = parse(versionName)
        if (parsed != null) return parsed.prerelease.isNotEmpty()
        return versionName.contains('-')
    }
}

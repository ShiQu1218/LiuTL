package tw.luitl.noveltranslator.update

/**
 * Semantic version with strict MAJOR.MINOR.PATCH components matching the release tag format
 * (`vMAJOR.MINOR.PATCH`) and `appVersionName` in `android-app/app/build.gradle.kts`.
 */
data class SemanticVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
) : Comparable<SemanticVersion> {
    init {
        require(major >= 0 && minor >= 0 && patch >= 0) {
            "Version components must be non-negative: $major.$minor.$patch"
        }
    }

    override fun compareTo(other: SemanticVersion): Int =
        compareValuesBy(this, other, SemanticVersion::major, SemanticVersion::minor, SemanticVersion::patch)

    /** Mirrors `versionCodeOf` in `app/build.gradle.kts` (`MMmmpp` when each part is in `0..99`). */
    fun toVersionCode(): Int? =
        if (major in 0..99 && minor in 0..99 && patch in 0..99) {
            major * 10_000 + minor * 100 + patch
        } else {
            null
        }

    fun isNewerThan(currentVersionName: String, currentVersionCode: Int): Boolean {
        val current = parse(currentVersionName)
        if (current != null) {
            val comparison = compareTo(current)
            if (comparison != 0) return comparison > 0
            return toVersionCode()?.let { it > currentVersionCode } ?: false
        }
        return toVersionCode()?.let { it > currentVersionCode } ?: false
    }

    override fun toString(): String = "$major.$minor.$patch"

    companion object {
        private val STRICT_PATTERN = Regex("^[vV]?(\\d+)\\.(\\d+)\\.(\\d+)$")

        fun parse(raw: String?): SemanticVersion? {
            val trimmed = raw?.trim().orEmpty()
            val match = STRICT_PATTERN.matchEntire(trimmed) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].toIntOrNull() ?: return null
            return SemanticVersion(major, minor, patch)
        }
    }
}

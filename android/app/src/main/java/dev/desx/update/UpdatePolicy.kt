package dev.desx.update

/**
 * Pure decision logic for selecting and describing GitHub releases.
 */
object UpdatePolicy {

    const val RELEASES_API_URL =
        "https://api.github.com/repos/HyperAfnan/Mconnect/releases?per_page=30"
    const val RELEASE_DOWNLOAD_PREFIX =
        "https://github.com/HyperAfnan/Mconnect/releases/download/"
    const val CHECKSUM_ASSET_NAME = "SHA256SUMS.txt"
    const val CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L

    /**
     * Stable builds ignore prereleases; prerelease/dev builds accept them so a
     * `-rc`/`-dev` install can still receive newer prerelease builds.
     */
    fun allowsPrereleases(installedVersionName: String): Boolean =
        UpdateVersion.isPrerelease(installedVersionName)

    fun eligibleReleases(
        releases: List<GitHubRelease>,
        installedVersionName: String
    ): List<Pair<SemVer, GitHubRelease>> {
        val allowPrerelease = allowsPrereleases(installedVersionName)
        return releases.mapNotNull { release ->
            if (release.draft) return@mapNotNull null
            if (release.prerelease && !allowPrerelease) return@mapNotNull null
            val semver = UpdateVersion.parse(release.tagName) ?: return@mapNotNull null
            semver to release
        }
    }

    fun selectLatestRelease(
        releases: List<GitHubRelease>,
        installedVersionName: String
    ): UpdateInfo? {
        val best = eligibleReleases(releases, installedVersionName)
            .maxWithOrNull(compareBy { it.first })
            ?: return null
        return toUpdateInfo(best.first, best.second)
    }

    fun isUpdateAvailable(
        latest: UpdateInfo,
        installedVersionName: String,
        installedVersionCode: Long
    ): Boolean {
        val latestVersion = UpdateVersion.parse(latest.versionName) ?: return false
        val installed = UpdateVersion.parse(installedVersionName)
        if (installed != null) {
            return latestVersion > installed
        }
        return UpdateVersion.deriveVersionCode(latestVersion) > installedVersionCode
    }

    fun shouldRunStartupCheck(
        autoCheck: Boolean,
        lastCheckedAt: Long,
        now: Long,
        intervalMs: Long = CHECK_INTERVAL_MS
    ): Boolean {
        if (!autoCheck) return false
        if (lastCheckedAt <= 0L) return true
        return now - lastCheckedAt >= intervalMs
    }

    fun pickApkAsset(
        release: GitHubRelease,
        versionName: String
    ): GitHubAsset? {
        val signed = release.assets.filter { asset ->
            val name = asset.name
            name.endsWith(".apk", ignoreCase = true) &&
                !name.contains("-unsigned", ignoreCase = true) &&
                isAllowedAssetUrl(asset.browserDownloadUrl)
        }
        val expected = "mconnect-$versionName.apk"
        return signed.firstOrNull { it.name.equals(expected, ignoreCase = true) }
            ?: signed.firstOrNull()
    }

    fun pickChecksumAsset(release: GitHubRelease): GitHubAsset? =
        release.assets.firstOrNull { asset ->
            asset.name.equals(CHECKSUM_ASSET_NAME, ignoreCase = true) &&
                isAllowedAssetUrl(asset.browserDownloadUrl)
        }

    fun isAllowedAssetUrl(url: String): Boolean =
        url.startsWith(RELEASE_DOWNLOAD_PREFIX) && url.startsWith("https://")

    fun toUpdateInfo(version: SemVer, release: GitHubRelease): UpdateInfo {
        val versionName = release.tagName.removePrefix("v").takeIf { it.isNotBlank() }
            ?: "${version.major}.${version.minor}.${version.patch}"
        val apkAsset = pickApkAsset(release, versionName)
        val checksumAsset = pickChecksumAsset(release)
        return UpdateInfo(
            versionName = versionName,
            tagName = release.tagName,
            title = release.name.ifBlank { "MConnect v$versionName" },
            notes = release.body.trim(),
            htmlUrl = release.htmlUrl.takeIf { it.startsWith("https://") } ?: "",
            publishedAt = release.publishedAt,
            prerelease = release.prerelease || version.prerelease.isNotEmpty(),
            apkUrl = apkAsset?.browserDownloadUrl.orEmpty(),
            apkName = apkAsset?.name.orEmpty(),
            apkSize = apkAsset?.size ?: 0L,
            checksumUrl = checksumAsset?.browserDownloadUrl.orEmpty()
        )
    }
}

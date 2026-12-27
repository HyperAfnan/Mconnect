package dev.desx.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {

    private fun asset(name: String, url: String = "${UpdatePolicy.RELEASE_DOWNLOAD_PREFIX}v0.2.0/$name") =
        GitHubAsset(name = name, browserDownloadUrl = url, size = 1234L)

    private fun release(
        tag: String,
        prerelease: Boolean = false,
        draft: Boolean = false,
        assets: List<GitHubAsset> = emptyList()
    ) = GitHubRelease(
        tagName = tag,
        name = "Release $tag",
        body = "Release notes for $tag",
        htmlUrl = "https://github.com/HyperAfnan/Mconnect/releases/tag/$tag",
        publishedAt = "2026-12-27T00:00:00Z",
        draft = draft,
        prerelease = prerelease,
        assets = assets
    )

    @Test
    fun selectsHighestEligibleStableReleaseAndSkipsDrafts() {
        val releases = listOf(
            release("v0.1.5"),
            release("v0.3.0", draft = true),
            release("v0.2.0"),
            release("not-a-version")
        )
        val latest = UpdatePolicy.selectLatestRelease(releases, "0.1.0")
        assertEquals("0.2.0", latest?.versionName)
    }

    @Test
    fun stableBuildIgnoresPrereleases() {
        val releases = listOf(
            release("v0.2.0"),
            release("v0.3.0-rc.1", prerelease = true)
        )
        val latest = UpdatePolicy.selectLatestRelease(releases, "0.1.0")
        assertEquals("0.2.0", latest?.versionName)
        assertTrue(UpdatePolicy.eligibleReleases(releases, "0.1.0").none { it.first.prerelease.isNotEmpty() })
    }

    @Test
    fun prereleaseBuildAcceptsPrereleaseChannel() {
        val releases = listOf(
            release("v0.2.0"),
            release("v0.3.0-rc.1", prerelease = true)
        )
        val latest = UpdatePolicy.selectLatestRelease(releases, "0.2.0-dev.abc123")
        assertEquals("0.3.0-rc.1", latest?.versionName)
    }

    @Test
    fun comparesInstalledVersionBySemverAndFallsBackToVersionCode() {
        val latest = UpdateInfo(versionName = "0.2.0", tagName = "v0.2.0")
        assertTrue(UpdatePolicy.isUpdateAvailable(latest, "0.1.0", 100L))
        assertFalse(UpdatePolicy.isUpdateAvailable(latest, "0.2.0", 200L))
        assertFalse(UpdatePolicy.isUpdateAvailable(latest, "0.3.0", 300L))
        assertTrue(UpdatePolicy.isUpdateAvailable(latest, "custom-build", 100L))
        assertFalse(UpdatePolicy.isUpdateAvailable(latest, "custom-build", 200L))
    }

    @Test
    fun startupCheckThrottlesFor24Hours() {
        val now = 1_000_000_000_000L
        assertFalse(UpdatePolicy.shouldRunStartupCheck(false, 0L, now))
        assertTrue(UpdatePolicy.shouldRunStartupCheck(true, 0L, now))
        assertFalse(
            UpdatePolicy.shouldRunStartupCheck(
                true,
                now - UpdatePolicy.CHECK_INTERVAL_MS + 1000L,
                now
            )
        )
        assertTrue(
            UpdatePolicy.shouldRunStartupCheck(
                true,
                now - UpdatePolicy.CHECK_INTERVAL_MS,
                now
            )
        )
    }

    @Test
    fun picksSignedApkAssetAndIgnoresUnsignedOrUntrusted() {
        val release = release(
            "v0.2.0",
            assets = listOf(
                asset("mconnect-0.2.0-x86_64-linux.tar.gz"),
                asset("mconnect-0.2.0-unsigned.apk"),
                asset("mconnect-0.2.0.apk"),
                asset("mconnect-0.2.0.apk", "https://evil.example/mconnect-0.2.0.apk")
            )
        )
        val asset = UpdatePolicy.pickApkAsset(release, "0.2.0")
        assertEquals("mconnect-0.2.0.apk", asset?.name)
        assertTrue(UpdatePolicy.isAllowedAssetUrl(asset!!.browserDownloadUrl))
    }

    @Test
    fun returnsNullWhenOnlyUnsignedApkExists() {
        val release = release("v0.2.0", assets = listOf(asset("mconnect-0.2.0-unsigned.apk")))
        assertNull(UpdatePolicy.pickApkAsset(release, "0.2.0"))
    }

    @Test
    fun rejectsUntrustedAssetUrls() {
        assertFalse(UpdatePolicy.isAllowedAssetUrl("http://github.com/HyperAfnan/Mconnect/releases/download/v0.1.0/a.apk"))
        assertFalse(UpdatePolicy.isAllowedAssetUrl("https://example.com/mconnect-0.1.0.apk"))
        assertTrue(UpdatePolicy.isAllowedAssetUrl("${UpdatePolicy.RELEASE_DOWNLOAD_PREFIX}v0.1.0/mconnect-0.1.0.apk"))
    }

    @Test
    fun buildsUpdateInfoWithApkAndChecksumAssets() {
        val release = release(
            "v0.2.0",
            assets = listOf(
                asset("mconnect-0.2.0.apk"),
                asset(UpdatePolicy.CHECKSUM_ASSET_NAME)
            )
        )
        val info = UpdatePolicy.selectLatestRelease(listOf(release), "0.1.0")!!
        assertEquals("0.2.0", info.versionName)
        assertEquals("v0.2.0", info.tagName)
        assertEquals("mconnect-0.2.0.apk", info.apkName)
        assertEquals(1234L, info.apkSize)
        assertTrue(info.apkUrl.endsWith("/mconnect-0.2.0.apk"))
        assertTrue(info.checksumUrl.endsWith("/${UpdatePolicy.CHECKSUM_ASSET_NAME}"))
        assertFalse(info.prerelease)
    }
}

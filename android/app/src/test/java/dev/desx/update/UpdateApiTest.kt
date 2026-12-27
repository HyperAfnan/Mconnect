package dev.desx.update

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateApiTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun decodesGitHubReleasesPayload() {
        val payload = """
            [
              {
                "tag_name": "v0.2.0",
                "name": "MConnect 0.2.0",
                "body": "### Changes\n- Updater",
                "html_url": "https://github.com/HyperAfnan/Mconnect/releases/tag/v0.2.0",
                "published_at": "2026-12-27T05:00:00Z",
                "draft": false,
                "prerelease": false,
                "extra_unknown_field": "ignored",
                "assets": [
                  {
                    "name": "mconnect-0.2.0.apk",
                    "browser_download_url": "https://github.com/HyperAfnan/Mconnect/releases/download/v0.2.0/mconnect-0.2.0.apk",
                    "size": 2500000
                  },
                  {
                    "name": "SHA256SUMS.txt",
                    "browser_download_url": "https://github.com/HyperAfnan/Mconnect/releases/download/v0.2.0/SHA256SUMS.txt",
                    "size": 120
                  }
                ]
              },
              {
                "tag_name": "v0.3.0-rc.1",
                "draft": false,
                "prerelease": true,
                "assets": []
              }
            ]
        """.trimIndent()

        val releases = json.decodeFromString<List<GitHubRelease>>(payload)
        assertEquals(2, releases.size)
        assertEquals("v0.2.0", releases[0].tagName)
        assertEquals("MConnect 0.2.0", releases[0].name)
        assertFalse(releases[0].prerelease)
        assertEquals(2, releases[0].assets.size)
        assertEquals("mconnect-0.2.0.apk", releases[0].assets[0].name)
        assertEquals(2_500_000L, releases[0].assets[0].size)
        assertTrue(releases[1].prerelease)
        assertEquals("v0.3.0-rc.1", releases[1].tagName)
    }

    @Test
    fun parsesSha256SumsOutput() {
        val hashA = "a".repeat(64)
        val hashB = "b".repeat(64)
        val text = buildString {
            append("$hashA  mconnect-0.2.0.apk\n")
            append("${hashB.uppercase()} *mconnect-0.2.0-x86_64-linux.tar.gz\r\n")
            append("\n")
            append("not-a-valid-line\n")
            append("${"z".repeat(64)}  invalid.apk\n")
            append("short  short.apk\n")
        }
        val sums = parseSha256Sums(text)
        assertEquals(2, sums.size)
        assertEquals(hashA, sums["mconnect-0.2.0.apk"])
        assertEquals(hashB, sums["mconnect-0.2.0-x86_64-linux.tar.gz"])
    }

    @Test
    fun updateInfoRoundTripsThroughJson() {
        val info = UpdateInfo(
            versionName = "0.2.0",
            tagName = "v0.2.0",
            title = "MConnect 0.2.0",
            notes = "Notes",
            htmlUrl = "https://github.com/HyperAfnan/Mconnect/releases/tag/v0.2.0",
            apkUrl = "https://github.com/HyperAfnan/Mconnect/releases/download/v0.2.0/mconnect-0.2.0.apk",
            apkName = "mconnect-0.2.0.apk",
            apkSize = 2500000L,
            checksumUrl = "https://github.com/HyperAfnan/Mconnect/releases/download/v0.2.0/SHA256SUMS.txt"
        )
        val encoded = json.encodeToString(UpdateInfo.serializer(), info)
        val decoded = json.decodeFromString(UpdateInfo.serializer(), encoded)
        assertEquals(info, decoded)
    }
}

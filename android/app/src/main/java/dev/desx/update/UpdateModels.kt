package dev.desx.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * GitHub Releases API payload subset used by the in-app updater.
 */
@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    val body: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("published_at") val publishedAt: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GitHubAsset> = emptyList()
)

@Serializable
data class GitHubAsset(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val size: Long = 0L
)

/**
 * Cached, UI-ready description of the latest eligible release. JSON-serializable so
 * it can be restored from SharedPreferences across process restarts.
 */
@Serializable
data class UpdateInfo(
    val versionName: String,
    val tagName: String,
    val title: String = "",
    val notes: String = "",
    val htmlUrl: String = "",
    val publishedAt: String = "",
    val prerelease: Boolean = false,
    val apkUrl: String = "",
    val apkName: String = "",
    val apkSize: Long = 0L,
    val checksumUrl: String = ""
)

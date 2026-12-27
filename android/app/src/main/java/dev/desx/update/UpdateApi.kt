package dev.desx.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

interface UpdateApi {
    suspend fun fetchReleases(): List<GitHubRelease>
    suspend fun fetchChecksumText(url: String): String
}

/**
 * Unauthenticated GitHub Releases client. Uses its own plain OkHttpClient with
 * system trust — never the certificate-pinned deck connection client.
 */
class GitHubUpdateApi(
    private val userAgent: String,
    private val client: OkHttpClient = buildUpdateHttpClient(API_CALL_TIMEOUT_SECONDS)
) : UpdateApi {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun fetchReleases(): List<GitHubRelease> {
        val request = Request.Builder()
            .url(UpdatePolicy.RELEASES_API_URL)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", userAgent)
            .get()
            .build()
        return withContext(Dispatchers.IO) {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException(describeHttpError(response.code, response.header("X-RateLimit-Remaining")))
                }
                val body = response.body?.string() ?: throw IOException("Empty response from GitHub")
                runCatching { json.decodeFromString<List<GitHubRelease>>(body) }
                    .getOrElse { throw IOException("Could not read release list from GitHub", it) }
            }
        }
    }

    override suspend fun fetchChecksumText(url: String): String {
        if (!UpdatePolicy.isAllowedAssetUrl(url)) {
            throw IOException("Unexpected checksum URL")
        }
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "application/octet-stream")
            .get()
            .build()
        return withContext(Dispatchers.IO) {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException(describeHttpError(response.code, response.header("X-RateLimit-Remaining")))
                }
                response.body?.string() ?: throw IOException("Empty checksum file")
            }
        }
    }

    private fun describeHttpError(code: Int, rateLimitRemaining: String?): String = when {
        code == 403 || code == 429 ->
            if (rateLimitRemaining == "0") "GitHub rate limit reached. Try again later."
            else "GitHub rejected the request ($code)"
        code == 404 -> "No releases found on GitHub"
        else -> "GitHub request failed ($code)"
    }

    companion object {
        private const val API_CALL_TIMEOUT_SECONDS = 30L

        fun buildUpdateHttpClient(callTimeoutSeconds: Long): OkHttpClient {
            val builder = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
            if (callTimeoutSeconds > 0L) {
                builder.callTimeout(callTimeoutSeconds, TimeUnit.SECONDS)
            }
            return builder.build()
        }
    }
}

/**
 * Parses `sha256sum` output (`<64-hex>  <filename>`, optional `*` binary marker).
 */
fun parseSha256Sums(text: String): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    for (rawLine in text.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        val parts = line.split(Regex("\\s+"), limit = 2)
        if (parts.size != 2) continue
        val hash = parts[0].lowercase()
        if (hash.length != 64 || !hash.all { it in "0123456789abcdef" }) continue
        val name = parts[1].trim().removePrefix("*").removePrefix("./")
        if (name.isEmpty()) continue
        result[name] = hash
    }
    return result
}

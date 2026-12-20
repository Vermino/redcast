package com.oak404.redcast.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * A published release with an APK attached. [checksumsUrl] points at the release's `SHA256SUMS`
 * file, or is null for a release published without one.
 */
data class Release(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkBytes: Long,
    val apkName: String = apkUrl.substringAfterLast('/'),
    val checksumsUrl: String? = null,
)

/** An update that must not be installed. The message says why, in words for the person. */
class UpdateRejected(message: String) : IOException(message)

/**
 * Finds and fetches new versions from the project's GitHub releases.
 *
 * [download] checks the APK against the SHA-256 that `scripts/release.sh` publishes in the
 * release's `SHA256SUMS` before handing it back. The checksum comes from the same release as the
 * APK, so this catches a corrupted, truncated or swapped download. It does not protect against a
 * compromised release: whoever can replace the APK there can replace the checksum too. Android's
 * installer adds its own check on top: it only accepts an update signed with the same key as the
 * installed app.
 */
class Updates(private val http: OkHttpClient, private val latestUrl: String = LATEST_URL) {

    suspend fun latest(): Release? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(latestUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Redcast")
            .build()
        http.newCall(request).execute().use { response ->
            if (response.code == 404) return@withContext null
            if (!response.isSuccessful) throw IOException("Couldn't check for updates (${response.code})")
            // A captive portal or proxy answers 200 with a page of its own.
            try {
                parseRelease(JSONObject(response.body?.string().orEmpty()))
            } catch (e: JSONException) {
                throw IOException("Couldn't read the update reply", e)
            }
        }
    }

    /**
     * Downloads [release] into [dir], reporting progress from 0 to 1, and returns the APK only if
     * its SHA-256 matches the one published with the release. Otherwise nothing is left in [dir]
     * and it throws: [UpdateRejected] when the file must not be installed. A release without a
     * checksum is refused before anything is downloaded.
     */
    suspend fun download(release: Release, dir: File, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            val expected = expectedSha256(release)
            dir.mkdirs()
            dir.listFiles()?.forEach { it.delete() }
            val file = File(dir, "redcast-${release.version}.apk")
            try {
                fetch(release, file, onProgress)
                if (!MessageDigest.isEqual(expected, sha256(file))) throw UpdateRejected(MISMATCH)
            } catch (e: Throwable) {
                file.delete()
                throw e
            }
            file
        }

    /** The SHA-256 that the release's `SHA256SUMS` lists for its APK. */
    private fun expectedSha256(release: Release): ByteArray {
        val url = release.checksumsUrl ?: throw UpdateRejected(NO_CHECKSUM)
        val request = Request.Builder().url(url).header("User-Agent", "Redcast").build()
        val text = http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Couldn't fetch the update's checksum (${response.code})")
            val source = response.body?.source() ?: throw IOException("Couldn't fetch the update's checksum")
            source.request(MAX_CHECKSUMS_BYTES + 1)
            if (source.buffer.size > MAX_CHECKSUMS_BYTES) throw UpdateRejected(UNLISTED)
            source.buffer.readUtf8()
        }
        return checksumFor(text, release.apkName) ?: throw UpdateRejected(UNLISTED)
    }

    private fun fetch(release: Release, file: File, onProgress: (Float) -> Unit) {
        val request = Request.Builder().url(release.apkUrl).header("User-Agent", "Redcast").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Download failed (${response.code})")
            val body = response.body ?: throw IOException("Download failed")
            val total = body.contentLength().takeIf { it > 0 } ?: release.apkBytes
            var done = 0L
            body.byteStream().use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        if (total > 0) onProgress((done.toFloat() / total).coerceAtMost(1f))
                    }
                }
            }
            if (release.apkBytes > 0 && done != release.apkBytes) throw IOException("Download was incomplete")
        }
    }

    companion object {
        const val LATEST_URL = "https://api.github.com/repos/Vermino/redcast/releases/latest"
        private const val BUFFER_BYTES = 64 * 1024
        private const val MAX_CHECKSUMS_BYTES = 64 * 1024L

        // Every release before checksums were added has none. Refusing them strands no one:
        // copies older than this check install updates without it, so they still reach the first
        // release that has a checksum, and from then on every release is checked.
        const val NO_CHECKSUM =
            "This release was published without a checksum, so Redcast won't install it. You can " +
                "download it yourself from github.com/Vermino/redcast/releases."
        const val UNLISTED = "This release's checksum file doesn't list its APK, so Redcast won't install it."
        const val MISMATCH =
            "The download didn't match the checksum published with this release, so it was deleted, " +
                "not installed. Try again later."
    }
}

/** SHA-256 of [file], read a block at a time. */
internal fun sha256(file: File): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest()
}

private val SUMS_LINE = Regex("^([0-9a-fA-F]{64}) [ *](.+)$")

/**
 * The digest that a `sha256sum` style file ("<64 hex digits>  <name>", or " *<name>" in binary
 * mode) lists for [name]. Null when it isn't listed, or is listed twice with different digests.
 */
internal fun checksumFor(sums: String, name: String): ByteArray? {
    val hex = sums.lineSequence()
        .mapNotNull { SUMS_LINE.find(it.trimEnd())?.groupValues }
        .filter { it[2] == name }
        .map { it[1].lowercase() }
        .distinct()
        .singleOrNull() ?: return null
    return ByteArray(32) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}

/** Null for drafts, pre-releases, and releases without an APK. */
internal fun parseRelease(json: JSONObject): Release? {
    if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
    val version = json.optString("tag_name").removePrefix("v").ifEmpty { return null }
    val assets = json.optJSONArray("assets") ?: return null
    val all = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
    val apk = all.firstOrNull { it.optString("name").endsWith(".apk") } ?: return null
    val url = apk.optString("browser_download_url").ifEmpty { return null }
    val sums = all.firstOrNull { it.optString("name") == "SHA256SUMS" }
        ?.optString("browser_download_url")?.ifEmpty { null }
    return Release(version, json.optString("body").trim(), url, apk.optLong("size"), apk.optString("name"), sums)
}

/** Whether [remote] is a later version than [local], comparing "1.10.2" style numbers part by part. */
internal fun isNewer(remote: String, local: String): Boolean {
    fun parts(version: String) = version.removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: 0 }
    val a = parts(remote)
    val b = parts(local)
    for (i in 0 until maxOf(a.size, b.size)) {
        val diff = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
        if (diff != 0) return diff > 0
    }
    return false
}

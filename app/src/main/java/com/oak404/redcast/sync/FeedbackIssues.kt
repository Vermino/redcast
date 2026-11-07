package com.oak404.redcast.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/** An issue the feedback was filed as. */
data class FiledIssue(val number: Int, val url: String)

/**
 * Files toy-test feedback as an issue on the private Forgejo repo, so it lands where the work is
 * tracked. [token] may only open issues there (dev builds carry it); without one, sharing as text
 * is the way out.
 */
class FeedbackIssues(
    private val http: OkHttpClient,
    private val issuesUrl: String,
    private val token: String,
) {
    val available: Boolean get() = issuesUrl.isNotEmpty() && token.isNotEmpty()

    suspend fun file(entries: List<FeedbackEntry>, version: String): FiledIssue = withContext(Dispatchers.IO) {
        if (!available) throw IOException("This build can't file issues")
        val clips = entries.map { it.gifId }.distinct().size
        val body = JSONObject()
            .put("title", "Toy feedback: ${entries.size} notes on $clips clips ($version)")
            .put("body", feedbackMarkdown(entries, version))
            .toString()
            .toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(issuesUrl)
            .header("Authorization", "token $token")
            .header("User-Agent", "Redcast")
            .header("Accept", "application/json")
            .post(body)
            .build()
        http.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) throw IOException("Forgejo didn't accept the feedback token")
            if (!response.isSuccessful) throw IOException("Couldn't file the issue (${response.code})")
            val json = JSONObject(response.body?.string().orEmpty())
            FiledIssue(json.getInt("number"), json.optString("html_url"))
        }
    }
}

/** The report as Markdown for an issue: a section per clip with a link, then one line per note. */
fun feedbackMarkdown(entries: List<FeedbackEntry>, version: String): String {
    val out = StringBuilder("Filed from the dev overlay in Redcast $version.\n")
    entries.groupBy { it.gifId }.forEach { (gifId, list) ->
        out.append("\n### ").append(list.first().creator.ifEmpty { "?" })
            .append(" · [").append(gifId).append("](https://www.redgifs.com/watch/").append(gifId).append(")\n\n")
        list.forEach { e ->
            out.append("- **").append(clock(e.positionMs)).append("** ").append(e.label)
            out.append(" · toy ").append(e.level).append("/").append(e.ceiling)
            e.intensity?.let { out.append(", track ").append(String.format(Locale.US, "%.1f", it * 10)).append("/10") }
            e.source?.let { out.append(", ").append(it) }
            e.bpm?.let { out.append(" ").append(it).append("/min") }
            if (e.toys.isNotBlank()) out.append(" · ").append(e.toys)
            if (e.note.isNotBlank()) out.append("\n  > ").append(e.note.trim().replace("\n", "\n  > "))
            out.append("\n")
        }
    }
    return out.toString()
}

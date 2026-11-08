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

    suspend fun file(
        entries: List<FeedbackEntry>,
        version: String,
        trained: List<TrainedTrack> = emptyList(),
    ): FiledIssue = withContext(Dispatchers.IO) {
        if (!available) throw IOException("This build can't file issues")
        val clips = entries.map { it.gifId }.distinct().size
        val title = buildList {
            if (entries.isNotEmpty()) add("${entries.size} notes on $clips clips")
            if (trained.isNotEmpty()) add(if (trained.size == 1) "trained clip" else "${trained.size} trained clips")
        }.joinToString(", ")
        val body = JSONObject()
            .put("title", "Toy feedback: $title ($version)")
            .put("body", feedbackMarkdown(entries, version) + trainedMarkdown(trained))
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

/**
 * Trained tracks for an issue: per clip, a link, how much was pressed out, and the levels (0-9,
 * '.' not recorded) one character per 50 ms, a line per 5 seconds, for the track builder to read.
 */
fun trainedMarkdown(trained: List<TrainedTrack>): String {
    if (trained.isEmpty()) return ""
    val out = StringBuilder("\n## Trained tracks\n\nPressed out in train mode: one character per 50 ms, 0-9, `.` not pressed out yet.\n")
    trained.forEach { track ->
        out.append("\n### ").append(track.creator.ifEmpty { "?" })
            .append(" · [").append(track.gifId).append("](https://www.redgifs.com/watch/").append(track.gifId).append(")")
            .append(" · ").append((track.covered * 100).toInt()).append("% pressed out\n\n```trained ").append(track.gifId).append("\n")
        track.levels.chunked(100).forEach { out.append(it).append("\n") }
        out.append("```\n")
    }
    return out.toString()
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

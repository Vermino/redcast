package com.oak404.redcast

import com.oak404.redcast.sync.FeedbackEntry
import com.oak404.redcast.sync.FeedbackIssues
import com.oak404.redcast.sync.feedbackMarkdown
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class FeedbackIssuesTest {

    private val server = MockWebServer()

    @After
    fun stop() = server.shutdown()

    private val entries = listOf(
        FeedbackEntry("abc", "pumpjav", 12_000, "Too strong", 8, 10, 0.84f, "Prepared", 180),
        FeedbackEntry("abc", "pumpjav", 30_000, "Note", 2, 10, null, "Prepared", 180, "should\nstop"),
        FeedbackEntry("xyz", "hoejabixxox", 5_000, "Good", 3, 10, 0.3f, "Sound", null),
    )

    @Test
    fun filesOneIssueWithTheTokenAndReturnsItsNumber(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"number":42,"html_url":"https://forge/x/issues/42"}"""))
        val issue = FeedbackIssues(OkHttpClient(), server.url("/api/v1/repos/V/r/issues").toString(), "tok").file(entries, "1.2-toys.21")
        assertEquals(42, issue.number)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/repos/V/r/issues", request.path)
        assertEquals("token tok", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("Toy feedback: 3 notes on 2 clips (1.2-toys.21)", body.getString("title"))
        assertTrue(body.getString("body").contains("### pumpjav · [abc](https://www.redgifs.com/watch/abc)"))
    }

    @Test
    fun aRefusedTokenSaysSo(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403))
        try {
            FeedbackIssues(OkHttpClient(), server.url("/issues").toString(), "tok").file(entries, "v")
            fail("expected a failure")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("token"))
        }
    }

    @Test
    fun withoutATokenItIsUnavailable() {
        assertFalse(FeedbackIssues(OkHttpClient(), "https://forge/issues", "").available)
        assertFalse(FeedbackIssues(OkHttpClient(), "", "tok").available)
    }

    @Test
    fun markdownHasALinePerNoteAndQuotesTypedNotes() {
        val md = feedbackMarkdown(entries, "v")
        assertTrue(md.contains("- **0:12** Too strong · toy 8/10, track 8.4/10, Prepared 180/min\n"))
        assertTrue(md.contains("- **0:30** Note · toy 2/10, Prepared 180/min\n  > should\n  > stop\n"))
        assertTrue(md.contains("### hoejabixxox"))
    }
}

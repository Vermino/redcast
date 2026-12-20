package com.oak404.redcast

import com.oak404.redcast.auth.Jwt
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.likeBody
import com.oak404.redcast.data.parseGif
import com.oak404.redcast.data.parseGifPage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ParsingTest {

    private fun gifJson() = JSONObject(
        """{"id":"abc","type":1,"userName":"someone","duration":12.5,"gallery":null,
            "tags":["One","Two"],
            "urls":{"hd":"https://m/a.mp4","sd":"https://m/a-mobile.mp4",
                    "poster":"https://m/a.jpg","thumbnail":"https://m/a-mobile.jpg"}}""",
    )

    private fun jwt(sub: String, exp: Long): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val payload = encoder.encodeToString("""{"sub":"$sub","exp":$exp}""".toByteArray())
        return "header.$payload.signature"
    }

    @Test
    fun parsesAPlayableVideo() {
        val gif = parseGif(gifJson())!!
        assertEquals("https://m/a.mp4", gif.hdUrl)
        assertEquals(listOf("One", "Two"), gif.tags)
        assertEquals(12.5, gif.durationSec, 0.0)
    }

    @Test
    fun readsSoundAndViewsAndKeepsUnknownSoundUnknown() {
        val loud = parseGif(gifJson().put("hasAudio", true).put("views", 1200))!!
        assertEquals(true, loud.hasAudio)
        assertEquals(1200L, loud.views)
        assertEquals(false, parseGif(gifJson().put("hasAudio", false))!!.hasAudio)
        // A reply that doesn't say, or says something else, and a clip saved by an older build.
        val unsaid = parseGif(gifJson())!!
        assertNull(unsaid.hasAudio)
        assertEquals(0L, unsaid.views)
        assertNull(parseGif(gifJson().put("hasAudio", JSONObject.NULL))!!.hasAudio)
        assertNull(parseGif(gifJson().put("hasAudio", "yes"))!!.hasAudio)
        // Saving and reading back keeps all three apart.
        for (gif in listOf(loud, loud.copy(hasAudio = false), unsaid)) {
            val read = parseGif(JSONObject(gif.toJson().toString()))!!
            assertEquals(gif.hasAudio, read.hasAudio)
            assertEquals(gif.views, read.views)
        }
    }

    @Test
    fun skipsImagesAndGalleries() {
        assertNull(parseGif(gifJson().put("type", 2)))
        assertNull(parseGif(gifJson().put("gallery", "g1")))
    }

    @Test
    fun keepsPromotedClipsAndMarksThem() {
        assertTrue(parseGif(gifJson().put("promoted", true))!!.promoted)
        assertFalse(parseGif(gifJson())!!.promoted)
    }

    @Test
    fun aLikeNamesItsFeedAndPosition() {
        val body = likeBody(FeedSource.Tag("Cute"), 3)
        assertEquals("tag-gifs", body.getString("source"))
        assertEquals("Cute", body.getString("source_id"))
        assertEquals(3, body.getInt("position"))
        assertTrue(body.isNull("context"))
    }

    @Test
    fun aLikeFromALocalFeedStillHasASource() {
        val body = likeBody(FeedSource.Mix, 0)
        assertEquals("watch", body.getString("source"))
        assertTrue(body.isNull("source_id"))
        assertEquals(1, body.getInt("position"))
    }

    @Test
    fun aPageKeepsOnlyPlayableEntries() {
        val json = JSONObject().put("pages", 3)
            .put("gifs", JSONArray().put(gifJson()).put(gifJson().put("type", 2)))
        val page = parseGifPage(json)
        assertEquals(1, page.gifs.size)
        assertEquals(3, page.pages)
    }

    @Test
    fun tellsUserTokensFromGuestTokens() {
        assertFalse(Jwt.parse(jwt("client/1823c31f7d3", 2000))!!.isUser)
        assertTrue(Jwt.parse(jwt("kp_0123456789abcdef", 2000))!!.isUser)
        assertFalse(Jwt.parse(jwt("", 2000))!!.isUser)
    }

    @Test
    fun treatsTokensNearExpiryAsExpired() {
        val token = Jwt.parse(jwt("kp_x", exp = 1000))!!
        assertTrue(token.isValid(nowSec = 900))
        assertFalse(token.isValid(nowSec = 950))
    }

    @Test
    fun rejectsMalformedTokens() {
        assertNull(Jwt.parse("not-a-jwt"))
        assertNull(Jwt.parse("expired"))
        assertNotNull(Jwt.parse(jwt("x", 1)))
    }
}

package com.oak404.redcast

import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.isRepeat
import com.oak404.redcast.data.withoutRepeats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepeatsTest {

    private val clip = Gif(
        id = "first",
        userName = "maker",
        hdUrl = "https://m/first.mp4",
        sdUrl = "https://m/first-mobile.mp4",
        posterUrl = "https://m/first-poster.jpg",
        thumbnailUrl = "",
        durationSec = 12.34,
        tags = listOf("Beach", "Sunset"),
        width = 1080,
        height = 1920,
    )

    private val again = clip.copy(id = "second", posterUrl = "https://m/second-poster.jpg")

    private fun assertRepeat(a: Gif, b: Gif) {
        assertTrue(isRepeat(a, b))
        assertTrue(isRepeat(b, a))
    }

    private fun assertDifferent(a: Gif, b: Gif) {
        assertFalse(isRepeat(a, b))
        assertFalse(isRepeat(b, a))
    }

    @Test
    fun aReUploadByTheSameCreatorIsARepeat() {
        assertRepeat(clip, again)
        assertRepeat(clip, again.copy(durationSec = 12.37))
        assertRepeat(clip, again.copy(userName = "Maker", tags = listOf("sunset", "BEACH")))
    }

    @Test
    fun anotherClipByTheSameCreatorIsNot() {
        assertDifferent(clip, again.copy(durationSec = 12.44))
        assertDifferent(clip, again.copy(durationSec = 31.5))
        assertDifferent(clip, again.copy(width = 720, height = 1280))
        assertDifferent(clip, again.copy(width = 1920, height = 1080))
        assertDifferent(clip, again.copy(tags = listOf("Beach")))
        assertDifferent(clip, again.copy(tags = listOf("Beach", "Sunset", "Night")))
        assertDifferent(clip, again.copy(tags = listOf("Indoors")))
    }

    @Test
    fun roundLengthsProveNothing() {
        for (length in listOf(8.0, 60.0, 59.98, 15.03)) {
            assertDifferent(clip.copy(durationSec = length), again.copy(durationSec = length))
        }
        // One side being just clear of a whole second isn't enough.
        assertDifferent(clip.copy(durationSec = 15.04), again.copy(durationSec = 15.08))
    }

    @Test
    fun anotherCreatorsClipIsNot() {
        assertDifferent(clip, again.copy(userName = "someoneelse"))
    }

    @Test
    fun whatTheListingLeavesOutNeverMatches() {
        assertDifferent(clip.copy(userName = ""), again.copy(userName = ""))
        assertDifferent(clip.copy(width = 0), again.copy(width = 0))
        assertDifferent(clip.copy(height = 0), again.copy(height = 0))
        assertDifferent(clip.copy(tags = emptyList()), again.copy(tags = emptyList()))
        assertDifferent(clip.copy(durationSec = 0.0), again.copy(durationSec = 0.0))
        // A shared poster doesn't make up for an unknown length either.
        assertDifferent(clip.copy(durationSec = 0.0), clip.copy(id = "second", durationSec = 0.0))
    }

    @Test
    fun theSamePosterFileIsARepeatWhoeverPostedIt() {
        val copy = Gif("second", "someoneelse", "", "", "https://m/first-poster.jpg?token=2", "", 12.34, emptyList())
        assertRepeat(clip.copy(posterUrl = "https://m/first-poster.jpg?token=1"), copy)
        assertRepeat(clip.copy(durationSec = 8.0), copy.copy(durationSec = 8.0))
    }

    @Test
    fun aPosterSharedByClipsOfDifferentLengthsIsAPlaceholder() {
        assertDifferent(clip, again.copy(posterUrl = clip.posterUrl, durationSec = 31.5))
    }

    @Test
    fun anAddressThatNamesNoFileDoesNotMatch() {
        val addresses = listOf("", "https://m.example.com", "https://m.example.com/", "https://m/poster?id=1", "https://m.example.com?id=1")
        for (address in addresses) {
            assertDifferent(
                clip.copy(posterUrl = address),
                again.copy(userName = "someoneelse", posterUrl = address),
            )
        }
    }

    @Test
    fun theFirstOfEachStaysInOrder() {
        val other = clip.copy(id = "other", durationSec = 31.5, posterUrl = "https://m/other-poster.jpg")
        val third = again.copy(id = "third", posterUrl = "https://m/third-poster.jpg")
        assertEquals(listOf(again, other), listOf(again, other, third).withoutRepeats(emptyList()))
        assertEquals(listOf(other), listOf(again, other, third).withoutRepeats(listOf(clip)))
    }
}

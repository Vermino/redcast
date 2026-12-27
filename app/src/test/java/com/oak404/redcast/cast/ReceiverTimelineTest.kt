package com.oak404.redcast.cast

import com.google.android.gms.cast.MediaSeekOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ReceiverTimelineTest {
    private val item = ReceiverItem(10, 4, "first")
    private val playing = ReceiverPosition(item, 3000, 8000, true)
    private var active: ReceiverPosition? = playing
    private val sent = mutableListOf<MediaSeekOptions>()
    private val results = mutableListOf<(Boolean) -> Unit>()
    private val reports = mutableListOf<Boolean>()
    private val timeline = ReceiverTimeline(
        read = { active },
        send = { options, callback -> sent.add(options); results.add(callback) },
        report = { reports.add(it) },
    )

    @Test
    fun seeksWithinClipWithoutChangingPlayStateAndReportsRecovery() {
        assertEquals(playing, timeline.positionFor("first"))
        assertNull(timeline.positionFor("other"))
        timeline.seek(item, -5)
        results.single()(false)
        timeline.seek(item, 8000)
        results.last()(true)
        assertEquals(listOf(0L, 7999L), sent.map { it.position })
        assertTrue(sent.all { it.resumeState == MediaSeekOptions.RESUME_STATE_UNCHANGED })
        assertEquals(listOf(false, true), reports)
    }

    @Test
    fun refusesUnavailableAndStaleTargets() {
        for (state in listOf(null, playing.copy(seekable = false), playing.copy(durationMs = 0))) {
            active = state
            assertNull(timeline.positionFor("first"))
            timeline.seek(item, 1000)
        }
        active = playing
        timeline.seek(item.copy(generation = 9), 1000)
        timeline.seek(item.copy(itemId = 3), 1000)
        timeline.seek(item.copy(gifId = "second"), 1000)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun anOldCallbackCannotOverwriteANewerSeekOrAReplacementQueue() {
        timeline.seek(item, 500)
        timeline.seek(item, 700)
        results.last()(true)
        results.first()(false)
        timeline.seek(item, 900)
        active = playing.copy(item = item.copy(generation = 11))
        results.last()(false)
        assertEquals(listOf(true), reports)
    }
}

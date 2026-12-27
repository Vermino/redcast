package com.oak404.redcast

import android.net.Uri
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The preloader over a real disk cache, counting what it and a player ask of the media host. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PreloaderTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val media = FakeMedia()
    private val cache by lazy {
        SimpleCache(folder.newFolder(), NoOpCacheEvictor(), StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext()))
    }
    private val preloader by lazy { Preloader(cache, media) }

    private val one = "https://media.redgifs.com/one.mp4"
    private val two = "https://media.redgifs.com/two.mp4"
    private val three = "https://media.redgifs.com/three.mp4"
    private val headsOnly = PreloadPlan(clips = 3, headBytes = HEAD, whole = 0, posters = 0)

    @After
    fun close() {
        media.beforeRead = {}
        preloader.cancel()
        await { !preloader.downloading }
        cache.release()
    }

    @Test
    fun theStartsComeFirstAndThenTheNearestWhole() {
        preloader.preload(listOf(one, two, three), PreloadPlan(clips = 3, headBytes = HEAD, whole = 1, posters = 0))
        finish()

        assertEquals(listOf(one, two, three, one), media.opens.map { it.uri.toString() })
        assertEquals(listOf(FakeMedia.SIZE, HEAD, HEAD), listOf(one, two, three).map(media::served))
    }

    @Test
    fun onAMeteredConnectionOnlyTheNextClipsStartIsFetched() {
        val plan = PreloadPolicy.plan(dataSaver = false, metered = true)
        preloader.preload(listOf(one, two, three), plan)
        finish()

        assertEquals(listOf(one), media.opens.map { it.uri.toString() })
        assertEquals(plan.headBytes, media.served(one))
    }

    @Test
    fun withDataSaverOnNothingIsFetched() {
        preloader.preload(listOf(one, two, three), PreloadPolicy.plan(dataSaver = true, metered = false))
        finish()

        assertTrue(media.opens.isEmpty())
    }

    @Test
    fun nothingIsFetchedWhileHeldAndLettingGoCarriesOn() {
        preloader.hold(true)
        preloader.preload(listOf(one), headsOnly)
        Thread.sleep(QUIET_MS)
        assertTrue(media.opens.isEmpty())

        preloader.hold(false)
        finish()
        assertEquals(HEAD, media.served(one))
    }

    @Test
    fun holdingStopsADownloadWhichLaterResumesWhereItStopped() {
        slowly()
        preloader.preload(listOf(one), headsOnly)
        await { media.served(one) > 256 * KB }
        preloader.hold(true)
        await { !preloader.downloading }
        Thread.sleep(QUIET_MS)
        val soFar = media.served(one)
        assertTrue("stopped part way, at $soFar", soFar < HEAD)

        preloader.hold(false)
        finish()
        // Nothing was asked for twice.
        assertEquals(HEAD, media.served(one))
        assertEquals(listOf(0L, soFar), media.opened(one).map { it.position })
    }

    @Test
    fun clipsSwipedPastAreDroppedAtOnce() {
        slowly()
        preloader.preload(listOf(one, two, three), headsOnly)
        await { media.served(one) > 256 * KB }
        // The viewer is on to the second clip: only what follows it is wanted now.
        preloader.preload(listOf(three), headsOnly)
        finish()

        assertTrue("the old download ran on: ${media.served(one)}", media.served(one) < HEAD)
        assertTrue(media.opened(two).isEmpty())
        assertEquals(HEAD, media.served(three))
    }

    @Test
    fun swipingQuicklyFetchesNothingForTheClipsPassedOver() {
        val plan = headsOnly.copy(settleMs = 2_000)
        // On to the next clip, and the next, each before the last has been settled on.
        preloader.preload(listOf(one, two, three), plan)
        preloader.preload(listOf(two, three), plan)
        preloader.preload(listOf(three), plan)
        finish()

        assertEquals(listOf(three), media.opens.map { it.uri.toString() })
    }

    @Test
    fun aClipThePlayerHasOpenIsLeftToIt() {
        val player = open(one)
        read(player, 256 * KB)
        preloader.preload(listOf(one, two), PreloadPlan(clips = 2, headBytes = HEAD, whole = 2, posters = 0))
        finish()
        // The preloader goes on to the others meanwhile.
        assertEquals(FakeMedia.SIZE, media.served(two))
        readToEnd(player)

        // Before this rule the same sequence asked for 9,961,472 bytes of this 4,194,304 byte clip.
        assertEquals(FakeMedia.SIZE, media.served(one))
        assertEquals(1, media.opened(one).size)
    }

    @Test
    fun aPlayerTakesOverADownloadWithoutFetchingAnyOfItTwice() {
        slowly()
        preloader.preload(listOf(one, two), headsOnly)
        await { media.served(one) > 256 * KB }
        readToEnd(open(one))
        finish()

        // Before this rule the same sequence asked for 5,799,936 bytes of this 4,194,304 byte clip.
        assertEquals(FakeMedia.SIZE, media.served(one))
        val requests = media.opened(one)
        assertEquals(2, requests.size)
        assertTrue("the player starts where the preloader stopped", requests[1].position > 0)
        assertEquals(HEAD, media.served(two))
    }

    @Test
    fun aPlayerIsNotKeptWaitingByADownloadThatHasHung() {
        val hung = CountDownLatch(1)
        val release = CountDownLatch(1)
        media.beforeRead = { url ->
            if (url == one && onPreloaderThread() && media.served(one) > 0) {
                hung.countDown()
                release.await(20, TimeUnit.SECONDS)
            }
        }
        preloader.preload(listOf(one, two), headsOnly)
        assertTrue(hung.await(10, TimeUnit.SECONDS))
        val started = System.nanoTime()
        readToEnd(open(one))
        assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(10))

        // Once the hung read returns, the preloader goes on to the next clip.
        release.countDown()
        await { media.served(two) == HEAD }
    }

    @Test
    fun aClipThePlayerHasClosedIsFairGameAgain() {
        val player = open(one)
        read(player, 64 * KB)
        player.close()
        val asked = media.opened(one).size
        preloader.preload(listOf(one), headsOnly)
        finish()
        assertTrue(media.opened(one).size > asked)
    }

    @Test
    fun a429QuietsThePreloaderForAsLongAsTheHostAsks() {
        media.limitedFor = "1"
        val asked = System.nanoTime()
        preloader.preload(listOf(one, two), headsOnly)
        await { media.opens.size == 1 }
        media.limitedFor = null
        // A new batch waits out the same cool-off.
        preloader.preload(listOf(two, three), headsOnly)
        Thread.sleep(500)
        assertEquals(1, media.opens.size)

        finish()
        assertEquals(HEAD, media.served(three))
        assertTrue(System.nanoTime() - asked >= TimeUnit.MILLISECONDS.toNanos(1_000))
        assertEquals(HEAD, media.served(two))
    }

    /** Makes the preloader's downloads take long enough to be caught part way. */
    private fun slowly() {
        media.beforeRead = { if (onPreloaderThread()) Thread.sleep(5) }
    }

    private fun onPreloaderThread() = Thread.currentThread().name.startsWith("DefaultDispatcher")

    private fun open(url: String): DataSource =
        preloader.playerSources.createDataSource().also { it.open(DataSpec(Uri.parse(url))) }

    private fun read(source: DataSource, atLeast: Long) {
        val buffer = ByteArray(FakeMedia.CHUNK)
        var total = 0L
        while (total < atLeast) total += source.read(buffer, 0, buffer.size)
    }

    private fun readToEnd(source: DataSource) {
        val buffer = ByteArray(FakeMedia.CHUNK)
        while (source.read(buffer, 0, buffer.size) != -1) Unit
        source.close()
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out. Requests: ${media.opens}" }
            Thread.sleep(2)
        }
    }

    /** Waits for the preloader to be through its batch. */
    private fun finish() = await { !preloader.busy }

    private companion object {
        const val KB = 1024L
        const val HEAD = 1536 * KB

        /** Long enough for a download that shouldn't happen to show itself. */
        const val QUIET_MS = 500L
    }
}

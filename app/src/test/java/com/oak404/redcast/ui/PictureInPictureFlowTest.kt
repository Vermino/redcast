package com.oak404.redcast.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.cast.CastController
import com.oak404.redcast.data.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The real app's player going into its window and coming out of it. Robolectric has no window
 * manager, so the tests tell the activity what Android would: that it is in the window, paused.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1280dp")
class PictureInPictureFlowTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val fake = FakeRedgifs()
    // Long enough that no clip runs out during a test; the autoscroll one brings its own.
    private var media = FakeClipFiles()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val app get() = ApplicationProvider.getApplicationContext<RedcastApp>()

    @Before
    fun setUp() {
        RedcastApp.httpForTests = OkHttpClient.Builder()
            .addInterceptor { chain -> media.intercept(chain) }
            .addInterceptor(fake)
            .build()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
            .putBoolean("age_confirmed", true)
            .putBoolean("swipe_hint_seen", true)
            .putString("settings", Settings(checkForUpdates = false).toJson().toString())
            .commit()
        fake.clips = listOf(
            FakeRedgifs.Clip("tall0", "user0", listOf("Asian"), FakeRedgifs.NOW + 1000, 1080, 1920),
            FakeRedgifs.Clip("wide1", "user1", listOf("Asian"), FakeRedgifs.NOW + 900, 1920, 1080),
            FakeRedgifs.Clip("tall2", "user2", listOf("Asian"), FakeRedgifs.NOW + 800, 720, 1280),
        )
        // Half a second of each clip, short of what the player needs to start: it stays on the
        // clip it is given, meaning to play, instead of racing through them.
        fake.clips.forEach { media.stallAfter("${it.id}.mp4", seconds = 0.5) }
        fake.clips.forEach { media.stallAfter("${it.id}-mobile.mp4", seconds = 0.5) }
    }

    @After
    fun close() {
        media.letGo()
        scenario.close()
        RedcastApp.httpForTests = null
    }

    @Test
    fun aPlayingClipIsOfferedToTheWindowAndNothingElseIs() {
        launch()
        assertNull("no player on screen", offered())
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }
        assertEquals("tall0", offered()?.clip?.id)

        compose.onRoot().performTouchInput { click(center) }
        waitFor { offered()?.mayEnter == false }

        // Paused, the back gesture goes back to the list as it always has.
        back()
        waitFor { onActivity { it.viewModel().backStack.isEmpty() } }
        assertFalse(onActivity { it.isInPictureInPictureMode })
        assertNull(offered())
    }

    @Test
    fun theBackGestureShrinksAPlayingClipAndTheBackArrowStillGoesBack() {
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }

        back()
        waitFor { onActivity { it.isInPictureInPictureMode } }
        assertEquals(1, onActivity { it.viewModel().backStack.size })

        compose.onNodeWithContentDescription("Back").performClick()
        waitFor { onActivity { it.viewModel().backStack.isEmpty() } }
    }

    @Test
    fun theWindowShowsOnlyTheClipAndExpandingReturnsToIt() {
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }

        shrink(paused = false)
        waitFor { !shows("Back") }
        listOf("Like", "Save to a list", "Mute", "More options").forEach { assertFalse(it, shows(it)) }
        assertTrue(compose.onAllNodesWithText("user0").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Hold a clip", substring = true).fetchSemanticsNodes().isEmpty())

        expand()
        waitFor { shows("Back") }
        compose.onNodeWithText("user0").assertExists()
        assertEquals(0, playerIndex())
    }

    @Test
    fun theWindowsButtonsPauseAndMoveOn() {
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }
        shrink()

        press(PictureInPicture.ACTION_PLAY_PAUSE)
        waitFor { offered()?.playing == false }
        press(PictureInPicture.ACTION_PLAY_PAUSE)
        waitFor { offered()?.playing == true }

        press(PictureInPicture.ACTION_NEXT)
        waitFor { playerIndex() == 1 }
        // The window follows, so it can take the new clip's shape.
        waitFor { offered()?.clip?.id == "wide1" }
        press(PictureInPicture.ACTION_NEXT)
        waitFor { offered()?.clip?.id == "tall2" }
        waitFor { offered()?.hasNext == false }

        expand()
        waitFor { compose.onAllNodesWithText("user2").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun shrinkingCancelsADragAndSeekingToTheEndRespectsRepeat() {
        launch()
        app.library.updateSettings { it.copy(autoscroll = false) }
        openTheFirstClip()
        val timeline = compose.onNodeWithContentDescription("Clip timeline")
        fun fraction() = timeline.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.current
        waitFor { fraction() != null }
        timeline.performTouchInput { down(center) }
        waitFor { fraction() == .5f }
        shrink(paused = false)
        waitFor { !shows("Clip timeline") }
        compose.onRoot().performTouchInput { up() }
        expand()
        waitFor { shows("Clip timeline") && (fraction() ?: 1f) < .01f }
        timeline.performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        waitFor { (fraction() ?: 0f) > .99f }
        assertEquals(true, offered()?.playing)
        shrink()
        media.letGo()
        waitFor(30_000) { app.library.taste.value.creatorScores["user0"] == 1.0 }
        assertEquals(0, playerIndex())
        assertEquals(listOf("tall0"), app.library.taste.value.seen)
    }

    @Test
    fun autoscrollCarriesOnInTheWindow() {
        media = FakeClipFiles(seconds = 3)
        media.stallAfter("tall0-mobile.mp4", seconds = 0.5)
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }
        shrink()
        assertEquals(0, playerIndex())

        // The first clip now arrives whole and runs out, which should bring on the next.
        media.letGo()
        waitFor(30_000) { playerIndex() > 0 }
    }

    @Test
    fun playInTheWindowCallsOffASleepTimerThatRanOut() {
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }
        onActivity { it.viewModel().setSleepTimer(15) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(16))
        waitFor { offered()?.playing == false }

        press(PictureInPicture.ACTION_PLAY_PAUSE)
        waitFor { offered()?.playing == true }
        assertFalse(onActivity { it.viewModel().sleeping })
    }

    @Test
    fun switchedOffInSettingsNothingIsOffered() {
        launch()
        app.library.updateSettings { it.copy(pictureInPicture = false) }
        openTheFirstClip()
        waitFor { offered() != null }
        assertFalse(offered()!!.mayEnter)

        back()
        waitFor { onActivity { it.viewModel().backStack.isEmpty() } }
        assertFalse(onActivity { it.isInPictureInPictureMode })
    }

    @Test
    fun onAPhoneWithoutPictureInPictureTheBackGestureJustGoesBack() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, false)
        launch()
        openTheFirstClip()
        back()
        waitFor { onActivity { it.viewModel().backStack.isEmpty() } }
        assertFalse(onActivity { it.isInPictureInPictureMode })
    }

    @Test
    fun theSettingIsOnThePlaybackPage() {
        launch()
        compose.onNodeWithContentDescription("Account").performClick()
        compose.onNodeWithText("Settings").performClick()
        waitForText("Playback")
        compose.onNodeWithText("Playback").performClick()
        waitForText("Picture in picture")
        compose.onNodeWithText("Picture in picture").performClick()
        waitFor { !app.library.settings.value.pictureInPicture }
        assertFalse(com.oak404.redcast.data.settingsFrom(app.library.settings.value.toJson()).pictureInPicture)
    }

    @Test
    fun castingIsNeverOfferedAndClosesAWindowThatIsUp() {
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }
        shrink()
        assertFalse(onActivity { shadowOf(it).isTaskMovedToBack })

        startCasting()
        waitFor { offered()?.mayEnter == false }
        waitFor { onActivity { shadowOf(it).isTaskMovedToBack } }
    }

    @Test
    fun aLockedAppShowsNoClipInTheWindow() {
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }
        onActivity { it.appLock.enabled = true }
        shrink(paused = false)

        pass(seconds = 20)
        assertFalse(onActivity { it.appLock.locked })
        pass(seconds = 11)
        waitFor { shows("Redcast is locked") }
        assertNull("the player is gone, and the window's buttons with it", offered())

        expand()
        waitForText("Unlock")
    }

    @Test
    fun comingBackFromTheWindowSoonNeedsNoUnlock() {
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }
        onActivity { it.appLock.enabled = true }
        shrink()
        pass(seconds = 10)
        expand()

        // Nor does the countdown that started in the window lock the app later.
        pass(seconds = 40)
        assertFalse(onActivity { it.appLock.locked })
        compose.onNodeWithText("user0").assertExists()
    }

    @Test
    fun closingTheWindowDoesNotRestartTheLocksGracePeriod() {
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }
        onActivity { it.appLock.enabled = true }
        shrink()
        pass(seconds = 20)
        // Closed: Android stops the activity and says the window is gone.
        scenario.moveToState(Lifecycle.State.CREATED)
        onActivity { it.onPictureInPictureModeChanged(false, it.resources.configuration) }
        pass(seconds = 20)
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitForText("Unlock")
    }

    @Test
    fun comingBackSoonAfterClosingTheWindowReturnsToTheClip() {
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }
        onActivity { it.appLock.enabled = true }
        shrink()
        press(PictureInPicture.ACTION_NEXT)
        waitFor { playerIndex() == 1 }
        // The other order Android may close it in.
        onActivity { it.onPictureInPictureModeChanged(false, it.resources.configuration) }
        scenario.moveToState(Lifecycle.State.CREATED)
        pass(seconds = 5)
        scenario.moveToState(Lifecycle.State.RESUMED)

        waitForText("user1")
        assertFalse(onActivity { it.appLock.locked })
    }

    @Test
    fun turningThePhoneChangesWhichClipsMatchTheScreen() {
        app.library.updateSettings { it.copy(matchOrientation = true) }
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }
        waitFor { offered()?.hasNext == true }
        turnToLandscape()
        press(PictureInPicture.ACTION_NEXT)
        waitFor { offered()?.clip?.id == "wide1" }
    }

    @Test
    fun theWindowsShapeDoesNotCountAsTurningThePhone() {
        app.library.updateSettings { it.copy(matchOrientation = true) }
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }
        shrink()
        // A window wider than it is tall reads as landscape.
        turnToLandscape()
        press(PictureInPicture.ACTION_NEXT)
        waitFor { offered()?.clip?.id == "tall2" }
    }

    @Test
    fun theWindowsShapeDoesNotReFilterTheFeed() {
        // The filter lives in the feed (#16), shared with the gallery: a wide window must not
        // swap the upright clips for wide ones, there or in the gallery behind it.
        app.library.updateSettings { it.copy(matchOrientation = true) }
        launch()
        openTheFirstClip()
        waitFor { offered()?.mayEnter == true }
        val feed = onActivity { (it.viewModel().backStack.last() as Route.Player).feed }
        assertEquals(listOf("tall0", "tall2"), feed.items.value.map { it.id })

        shrink()
        turnToLandscape()
        pass(1)
        assertEquals(true, feed.filter.value.portrait)
        assertEquals(listOf("tall0", "tall2"), feed.items.value.map { it.id })

        // Out of the window, full screen and upright again, and back to the gallery.
        onActivity {
            val upright = Configuration(it.resources.configuration)
            upright.orientation = Configuration.ORIENTATION_PORTRAIT
            it.window.decorView.dispatchConfigurationChanged(upright)
        }
        expand()
        // The arrow on screen, as the back gesture would offer the window again.
        compose.onNodeWithContentDescription("Back").performClick()
        waitFor { shows("Video by user2") }
        assertEquals(true, feed.filter.value.portrait)
        assertTrue(compose.onAllNodesWithContentDescription("Video by user1").fetchSemanticsNodes().isEmpty())
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun openTheFirstClip() {
        compose.onNodeWithText("Trending").performClick()
        waitFor { shows("Video by user0") }
        compose.onNodeWithContentDescription("Video by user0").performClick()
        waitForText("user0")
    }

    /**
     * What Android does on Home: the activity goes into the window and is paused, not stopped.
     * The test rule only reads the screen of a resumed activity, so tests that look at the
     * window leave it unpaused.
     */
    private fun shrink(paused: Boolean = true) {
        onActivity { it.onPictureInPictureModeChanged(true, it.resources.configuration) }
        if (paused) scenario.moveToState(Lifecycle.State.STARTED)
        compose.waitForIdle()
    }

    private fun expand() {
        onActivity { it.onPictureInPictureModeChanged(false, it.resources.configuration) }
        scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private fun press(action: String) {
        app.sendBroadcast(Intent(action).setPackage(app.packageName))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun back() = onActivity { it.onBackPressedDispatcher.onBackPressed() }

    private fun pass(seconds: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
        compose.waitForIdle()
    }

    private fun turnToLandscape() {
        onActivity {
            val turned = Configuration(it.resources.configuration)
            turned.orientation = Configuration.ORIENTATION_LANDSCAPE
            it.window.decorView.dispatchConfigurationChanged(turned)
        }
        compose.waitForIdle()
    }

    /** There is no TV here, so the controller is told it has one. */
    private fun startCasting() {
        val field = CastController::class.java.getDeclaredField("_deviceName").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(app.cast) as MutableStateFlow<String?>).value = "Test TV"
    }

    private fun offered(): PipState? = onActivity { it.pictureInPicture.offered }

    private fun playerIndex(): Int =
        onActivity { (it.viewModel().backStack.last() as Route.Player).startIndex }

    private fun MainActivity.viewModel() = ViewModelProvider(this)[MainViewModel::class.java]

    private fun <T> onActivity(read: (MainActivity) -> T): T {
        var out: T? = null
        scenario.onActivity { out = read(it) }
        @Suppress("UNCHECKED_CAST")
        return out as T
    }

    private fun shows(description: String) =
        compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()

    private fun waitForText(text: String, substring: Boolean = false) =
        waitFor { compose.onAllNodesWithText(text, substring).fetchSemanticsNodes().isNotEmpty() }

    private fun waitFor(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            compose.waitForIdle()
            if (condition()) return
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Timed out. Offered: ${offered()}. Media requests:\n" + media.requests.joinToString("\n"))
            }
            compose.mainClock.advanceTimeBy(100)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }
    }
}

package com.oak404.redcast.ui

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.cast.MediaStatus
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.Library
import com.oak404.redcast.data.SearchQuery
import com.oak404.redcast.data.Settings
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.io.IOException
import com.oak404.redcast.data.Gif

/** The real app, driven through its screens, against [FakeRedgifs]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1280dp")
class AppFlowTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val fake = FakeRedgifs()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val app get() = ApplicationProvider.getApplicationContext<RedcastApp>()

    @Before
    fun launch() {
        RedcastApp.httpForTests = OkHttpClient.Builder().addInterceptor(fake).build()
        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
            .putBoolean("age_confirmed", true)
            .putString("settings", Settings(checkForUpdates = false).toJson().toString())
            .commit()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun close() {
        scenario.close()
        RedcastApp.httpForTests = null
    }

    @Test
    fun aSearchForSeveralTagsCanBeSavedAndShowsItsNewClips() {
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("blo")
        waitForText("Blonde")
        compose.onNodeWithText("Blonde").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("bea")
        waitForText("Beach")
        compose.onNodeWithText("Beach").performClick()
        compose.onNodeWithText("Search Blonde + Beach").performClick()

        waitFor { fake.searchesFor("Blonde", "Beach").isNotEmpty() }
        waitForText("Blonde + Beach")
        compose.onNodeWithText("Save search").performClick()
        assertEquals(
            listOf(SearchQuery(tags = listOf("Blonde", "Beach"))),
            app.library.savedSearches.value.map { it.query },
        )

        // A clip posted after saving counts as new in the Library, and on its place in the bottom bar.
        fake.clips = fake.clips + FakeRedgifs.Clip("cliplater", "user9", listOf("Blonde", "Beach"), FakeRedgifs.NOW + 5000)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Library", substring = true).performClick()
        waitForText("new", substring = true)
        compose.onNodeWithText("Blonde + Beach").assertExists()
        compose.onNodeWithText("Library · ", substring = true).assertExists()
    }

    @Test
    fun theHeaderIsTheSameOnEveryPage() {
        // Each page keeps search, cast's place and the account button, so nothing shifts under a thumb.
        fun assertHeader() {
            compose.onNodeWithContentDescription("Search").assertExists()
            compose.onNodeWithContentDescription("Account").assertExists()
        }
        assertHeader()
        compose.onNodeWithText("Library").performClick()
        waitForText("Saved searches")
        assertHeader()
        compose.onNodeWithText("History").performClick()
        waitForText("Clear history")
        assertHeader()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Following").performClick()
        waitForText("Sign in to see your feeds")
        assertHeader()
        compose.onNodeWithContentDescription("Back").performClick()

        compose.onNodeWithContentDescription("Account").performClick()
        compose.onNodeWithText("Settings").performClick()
        waitForText("Appearance")
        assertHeader()
        compose.onNodeWithText("Muted and hidden").performClick()
        waitForText("No muted words")
        assertHeader()

        // The bottom bar goes home from however deep.
        compose.onNodeWithText("Feeds").performClick()
        waitForText("My Mix")
        assertTrue(scenarioBackStackIsEmpty())
    }

    @Test
    // Exercise real overwrites on Windows too. API 35's AtomicFile relies on POSIX
    // rename-over-existing, which Robolectric delegates to the host File.renameTo.
    @Config(sdk = [28])
    fun thePlayerRemembersBothModesWhenLeavingTheApp() {
        // The merged manifest grants this signature permission to our own PiP receiver.
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val advance = "Autoscroll on, tap to loop this video"
        val repeat = "Looping, tap for autoscroll"
        openTheFirstTrendingClip()
        compose.onNodeWithContentDescription(advance).performClick()
        waitFor { !app.library.settings.value.autoscroll }
        scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(false, Library(app).settings.value.autoscroll)
        scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithContentDescription(repeat).performClick()
        waitFor { app.library.settings.value.autoscroll }
        scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(true, Library(app).settings.value.autoscroll)
    }

    @Test
    fun importedRepeatModeAppliesBeforeOpeningThePlayer() {
        val other = FreshContext(app)
        Library(other).apply {
            updateSettings { it.copy(autoscroll = false, checkForUpdates = false) }
            flush()
        }
        val backup = Library(other).exportJson()
        app.library.importJson(org.json.JSONObject(backup.toString()))
        assertEquals(MediaStatus.REPEAT_MODE_REPEAT_SINGLE, app.cast.repeatMode())
        openTheFirstTrendingClip()
        compose.onNodeWithContentDescription("Looping, tap for autoscroll").performClick()
        waitFor { app.cast.repeatMode() == MediaStatus.REPEAT_MODE_REPEAT_OFF }
    }

    @Test
    fun unavailableTimelineDoesNotPauseLikeOrSortTheClipBehindIt() {
        app.cast.pretendConnectedForTests("Test TV")
        openTheFirstTrendingClip()
        val bar = compose.onNodeWithContentDescription("Clip timeline")
        bar.performTouchInput { doubleClick(center) }
        compose.onNodeWithContentDescription("Like").assertExists()
        bar.performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(androidx.compose.ui.geometry.Offset(1f, 1f))
        }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("Drag onto a list").assertDoesNotExist()
        bar.performTouchInput { up() }
        app.cast.pretendConnectedForTests(null)
        waitFor { compose.onAllNodesWithContentDescription("Mute").fetchSemanticsNodes().isNotEmpty() }
        bar.performTouchInput { click(center) }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithContentDescription("Paused").assertDoesNotExist()
    }

    @Test
    fun notInterestedCanBeUndoneWithoutHidingAnything() {
        openTheFirstTrendingClip()
        val before = app.library.taste.value
        compose.onNodeWithContentDescription("More options").performClick()
        waitForText("Not interested")
        compose.onNodeWithText("Not interested").performClick()
        waitForText("Undo")
        assertEquals(-3.0, app.library.taste.value.creatorScores.getValue("user0"), 0.0)
        assertEquals(before.hiddenGifs, app.library.taste.value.hiddenGifs)
        assertEquals(before.hiddenCreators, app.library.taste.value.hiddenCreators)
        compose.onNodeWithText("Undo").performClick()
        assertEquals(before.creatorScores["user0"], app.library.taste.value.creatorScores["user0"])
        assertTrue(fake.likes.isEmpty())
    }

    @Test
    fun learnedTagsCanBePinnedAndUnpinnedWithoutACaption() {
        app.library.updateTaste { it.copy(baseTags = mapOf("Beach" to 8.0, "Sunset" to 6.0)) }
        waitForText("Beach")
        compose.onNodeWithText("Pinned first", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Popular tags for now", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Beach").performClick()
        waitFor { "Beach" in app.library.taste.value.pinnedTags }
        compose.onNodeWithContentDescription("Pinned").assertExists()
        compose.onNodeWithText("Pinned first", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Your pinned tags", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Beach").performClick()
        waitFor { "Beach" !in app.library.taste.value.pinnedTags }
        compose.onNodeWithContentDescription("Pinned").assertDoesNotExist()
    }

    @Test
    fun aPinRebuildsTheGalleryAndItsRemovalDoesNotJumpThePlayer() {
        val old = scenarioViewModel { it.mix }
        scenarioViewModel { it.togglePinned("Sunset") }
        waitFor { scenarioViewModel { it.mix !== old && it.mix.items.value.isNotEmpty() } }
        val pinned = scenarioViewModel { it.mix }
        // Pinning steers the first slot. The rest includes discovery outside this one tag.
        assertEquals("clipzero", pinned.items.value.first().id)
        assertTrue("Sunset" in pinned.items.value.first().tags)
        assertTrue(pinned.items.value.drop(1).any { "Sunset" !in it.tags })
        scenarioViewModel { it.openGif(pinned, 0) }
        waitForText("user0")
        scenarioViewModel { it.togglePinned("Sunset") }
        assertTrue(scenarioViewModel { it.mix !== pinned })
        compose.onNodeWithText("user0").assertExists()
    }

    private fun signInForFeedback(): MainViewModel {
        val vm = scenarioViewModel { it }
        fake.signIn(vm.session, "viewer")
        waitFor { vm.userName.value == "viewer" && vm.liked.exhausted.value }
        return vm
    }

    private fun sample(id: String) = Gif(id, id, "", "", "", "", 8.0, listOf("tag-$id"))

    @Test
    fun rejectedLikeDoesNotChangeTasteOrUndoAnotherClipsSuccess() {
        val vm = signInForFeedback()
        val release = CountDownLatch(1)
        fake.beforeReply = { url ->
            if (url.encodedPath == "/v2/gifs/rejected/like") {
                release.await(8, TimeUnit.SECONDS)
                throw IOException("Rejected")
            }
        }
        try {
            scenario.onActivity { vm.toggleLike(sample("rejected"), null, 0) }
            waitFor { fake.likes.isNotEmpty() }
            scenario.onActivity { vm.toggleLike(sample("accepted"), null, 1) }
            waitFor { "accepted" in app.library.taste.value.creatorScores }
            assertTrue("rejected" !in app.library.taste.value.creatorScores)
        } finally { release.countDown() }
        waitFor { "rejected" !in vm.likedIds.value }
        assertEquals(setOf("accepted"), vm.likedIds.value)
        assertEquals(mapOf("accepted" to 3.0), app.library.taste.value.creatorScores)
    }

    @Test
    fun droppedReplyAfterServerAppliedLikeStillReconcilesTheOppositeChoice() {
        val vm = signInForFeedback()
        val gif = sample("drop")
        val release = CountDownLatch(1)
        fake.loseNextLikeReply = true
        fake.beforeReply = { if (it.encodedPath.endsWith("/like")) release.await(8, TimeUnit.SECONDS) }
        try {
            scenario.onActivity { vm.toggleLike(gif, null, 0) }
            waitFor { fake.likes.isNotEmpty() }
            scenario.onActivity { vm.toggleLike(gif, null, 0) }
        } finally { release.countDown() }
        waitFor { fake.likes.size == 2 && fake.serverLikes.isEmpty() }
        assertTrue(vm.likedIds.value.isEmpty())
        assertTrue(app.library.taste.value.creatorScores.isEmpty())
    }

    @Test
    fun aLikeBeforeProfileLookupFinishesSurvivesMissingProfile() {
        val vm = scenarioViewModel { it }
        val release = CountDownLatch(1)
        fake.beforeReply = { url ->
            if (url.encodedPath == "/v1/me") {
                release.await(8, TimeUnit.SECONDS)
                throw IOException("Profile unavailable")
            }
        }
        try {
            fake.signIn(vm.session, "viewer")
            waitFor { fake.requests.any { it.encodedPath == "/v1/me" } }
            scenario.onActivity { vm.toggleLike(sample("pending"), null, 0) }
            waitFor { app.library.taste.value.creatorScores["pending"] == 3.0 }
        } finally { release.countDown() }
        waitFor { vm.liked.exhausted.value }
        assertEquals(3.0, app.library.taste.value.creatorScores.getValue("pending"), 0.0)
    }

    @Test
    fun membershipFromALateListingSurvivesAFailedOverlappingLike() {
        val vm = scenarioViewModel { it }
        val listing = CountDownLatch(1)
        val mutation = CountDownLatch(1)
        fake.accountLikes = listOf(FakeRedgifs.Clip("prior", "prior", listOf("tag-prior"), FakeRedgifs.NOW))
        fake.beforeReply = {
            when {
                it.encodedPath.endsWith("/liked") && it.queryParameter("count") != "1" -> listing.await(8, TimeUnit.SECONDS)
                it.encodedPath.endsWith("/like") -> {
                    mutation.await(8, TimeUnit.SECONDS)
                    throw IOException("Rejected overlapping PUT")
                }
            }
        }
        try {
            fake.signIn(vm.session, "viewer")
            waitFor { vm.liked.loading.value }
            scenario.onActivity { vm.toggleLike(sample("prior"), null, 0) }
            waitFor { fake.likes.isNotEmpty() }
            listing.countDown()
            waitFor { vm.liked.exhausted.value }
        } finally {
            listing.countDown()
            mutation.countDown()
        }
        fake.beforeReply = null
        waitFor { scenarioViewModel { !it.likePending("prior") } }
        assertTrue("prior" in vm.likedIds.value)
        scenario.onActivity { vm.toggleLike(sample("prior"), null, 0) }
        waitFor { fake.likes.any { it.second == "DELETE" } }
        assertTrue(app.library.taste.value.creatorScores.isEmpty())
    }

    @Test
    fun shuffledFirstPageDoesNotDiscardKnownMembership() {
        fake.accountLikes = List(60) { FakeRedgifs.Clip("old$it", "user$it", listOf("Old"), FakeRedgifs.NOW - it) }
        val vm = signInForFeedback()
        kotlinx.coroutines.runBlocking { vm.liked.shuffled().ensureLoaded(1) }
        scenario.onActivity { vm.toggleLike(sample("fresh"), null, 0) }
        waitFor { app.library.taste.value.creatorScores["fresh"] == 3.0 }
        assertTrue(fake.requests.none { it.encodedPath == "/v2/feeds/liked" && it.queryParameter("count") == "1" })
    }

    @Test
    fun twoNewLikesOnAPartialAccountHaveIndependentCounts() {
        fake.accountLikes = List(100) { FakeRedgifs.Clip("old$it", "user$it", listOf("Old"), FakeRedgifs.NOW - it) }
        val vm = scenarioViewModel { it }
        fake.signIn(vm.session, "viewer")
        waitFor { vm.liked.items.value.size >= 80 && !vm.liked.loading.value }
        val release = CountDownLatch(1)
        fake.beforeReply = {
            if (it.encodedPath == "/v2/gifs/first/like") release.await(8, TimeUnit.SECONDS)
        }
        try {
            scenario.onActivity { vm.toggleLike(sample("first"), null, 0) }
            waitFor { fake.likes.isNotEmpty() }
            scenario.onActivity { vm.toggleLike(sample("second"), null, 1) }
            assertTrue("second" in vm.likedIds.value)
        } finally { release.countDown() }
        waitFor { scenarioViewModel { !it.likePending("first") && !it.likePending("second") } }
        assertEquals(3.0, app.library.taste.value.creatorScores.getValue("first"), 0.0)
        assertEquals(3.0, app.library.taste.value.creatorScores.getValue("second"), 0.0)
    }

    @Test
    fun aPartialLikedListingDoesNotTeachAnIdempotentLikeTwice() {
        fake.accountLikes = List(95) { FakeRedgifs.Clip("known$it", "account$it", listOf("Test"), FakeRedgifs.NOW - it) }
        fake.serverLikes.add("known94")
        val vm = scenarioViewModel { it }
        fake.signIn(vm.session, "viewer")
        waitFor { vm.liked.items.value.size >= 80 && !vm.liked.loading.value }
        assertTrue("known94" !in vm.likedIds.value)
        val gif = sample("known94")
        scenario.onActivity { vm.toggleLike(gif, null, 0) }
        waitFor { vm.liked.items.value.firstOrNull()?.id == gif.id }
        assertTrue(gif.id !in app.library.taste.value.creatorScores)
        scenario.onActivity { vm.toggleLike(sample("fresh"), null, 1) }
        waitFor { app.library.taste.value.creatorScores["fresh"] == 3.0 }
        assertEquals(2, fake.requests.count { it.encodedPath == "/v2/feeds/liked" && it.queryParameter("count") != "1" })
        assertEquals(4, fake.requests.count { it.encodedPath == "/v2/feeds/liked" && it.queryParameter("count") == "1" })
        scenario.onActivity { vm.openLiked() }
        waitFor { !scenarioBackStackIsEmpty() }
        val old = vm.liked
        fake.accountLikes = emptyList()
        fake.signIn(vm.session, "second")
        waitFor { vm.userName.value == "second" && scenarioBackStackIsEmpty() }
        assertTrue(vm.liked !== old)
        assertTrue(vm.likedIds.value.isEmpty())
    }

    @Test
    fun aFailedBootstrapLeavesCreditForTheNextConfirmedSnapshot() {
        val vm = scenarioViewModel { it }
        fake.beforeReply = { if (it.encodedPath == "/v2/feeds/liked") throw IOException("No snapshot") }
        fake.signIn(vm.session, "viewer")
        waitFor { vm.liked.error.value != null }
        val gif = sample("target")
        scenario.onActivity { vm.toggleLike(gif, null, 0) }
        waitFor { vm.liked.items.value.firstOrNull()?.id == gif.id }
        fake.beforeReply = null
        fake.accountLikes = listOf(FakeRedgifs.Clip("target", "target", listOf("tag-target"), FakeRedgifs.NOW))
        fake.signIn(vm.session, "viewer")
        waitFor { app.library.seededFromLikes }
        assertEquals(3.0, app.library.taste.value.creatorScores.getValue("target"), 0.0)
    }

    @Test
    fun rapidTogglesConvergeAndRelikingDoesNotMultiplyCredit() {
        val vm = signInForFeedback()
        val gif = sample("target")
        val release = CountDownLatch(1)
        fake.beforeReply = { if (it.encodedPath.endsWith("/like")) release.await(8, TimeUnit.SECONDS) }
        try {
            scenario.onActivity { vm.toggleLike(gif, null, 0) }
            waitFor { fake.likes.isNotEmpty() }
            scenario.onActivity { repeat(2) { vm.toggleLike(gif, null, 0) } }
            assertTrue(app.library.taste.value.creatorScores.isEmpty())
        } finally { release.countDown() }
        waitFor { app.library.taste.value.creatorScores[gif.id] == 3.0 }
        scenario.onActivity { vm.toggleLike(gif, null, 0) }
        waitFor { gif.id !in app.library.taste.value.creatorScores }
        scenario.onActivity { vm.toggleLike(gif, null, 0) }
        waitFor { app.library.taste.value.creatorScores[gif.id] == 3.0 }
        assertEquals(listOf("PUT", "DELETE", "PUT"), fake.likes.map { it.second })
    }

    @Test
    fun aLateResponseFromAnotherLoginCannotCreditOrRevertThisAccount() {
        val vm = signInForFeedback()
        val release = CountDownLatch(1)
        fake.beforeReply = { if (it.encodedPath.endsWith("/like")) release.await(8, TimeUnit.SECONDS) }
        try {
            scenario.onActivity { vm.toggleLike(sample("old"), null, 0) }
            waitFor { fake.likes.isNotEmpty() }
            fake.signIn(vm.session, "different")
            waitFor { vm.userName.value == "different" && vm.liked.exhausted.value }
        } finally { release.countDown() }
        scenario.onActivity { vm.toggleLike(sample("new"), null, 0) }
        waitFor { "new" in app.library.taste.value.creatorScores }
        assertEquals(setOf("new"), vm.likedIds.value)
        assertEquals(mapOf("new" to 3.0), app.library.taste.value.creatorScores)
    }

    @Test
    fun aLikeWhileSignedOutStaysOnThePhone() {
        openTheFirstTrendingClip()
        compose.onNodeWithContentDescription("Like").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Unlike").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("clipzero"), app.library.lists.value[MainViewModel.LOCAL_LIKES].orEmpty().map { it.id })
        // It teaches My Mix like any other like.
        assertTrue(app.library.taste.value.tagScores.getValue("Blonde") > 0)

        compose.onNodeWithContentDescription("Unlike").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Like").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(app.library.lists.value[MainViewModel.LOCAL_LIKES].orEmpty().isEmpty())
    }

    @Test
    fun theClipMenuIsASheetWithTheSleepTimerInOneRow() {
        openTheFirstTrendingClip()
        compose.onNodeWithContentDescription("More options").performClick()
        waitForText("Sleep timer")
        compose.onNodeWithText("30 min").performClick()
        compose.onNodeWithText("Hide this video").assertExists()
        waitFor { scenarioViewModel { it.sleepMinutes } == 30 }
    }

    @Test
    fun hiddenControlsStayHiddenAcrossSwipesAndTapRestoresWithoutPausing() {
        app.library.updateSettings { it.copy(hideAfterSec = 0) }
        openTheFirstTrendingClip()
        compose.onRoot().performTouchInput { click(center) }
        waitFor { compose.onAllNodesWithContentDescription("More options").fetchSemanticsNodes().isEmpty() }
        compose.onRoot().performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("More options").assertDoesNotExist()
        compose.onRoot().performTouchInput { click(center) }
        waitForText("user1")
        compose.onNodeWithContentDescription("Pause").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Paused").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Play").performClick()
        compose.onNodeWithContentDescription("Paused").assertDoesNotExist()
    }

    @Test
    fun timeoutHidesTheRailUntilTappedAndPausingSuspendsIt() {
        openTheFirstTrendingClip()
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithContentDescription("More options").assertExists()
        compose.mainClock.advanceTimeBy(1_500)
        compose.onNodeWithContentDescription("More options").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show controls").performClick()
        waitForText("user0")
        compose.onNodeWithContentDescription("Pause").performClick()
        compose.mainClock.advanceTimeBy(4_000)
        compose.onNodeWithContentDescription("Play").assertExists()
    }

    @Test
    fun sharedClipShowsOnlyTheSelectedTileAndCanBePlayed() {
        scenario.onActivity {
            androidx.lifecycle.ViewModelProvider(it)[MainViewModel::class.java].openPublicLink(
                PublicLink.parse("https://www.redgifs.com/watch/clipone")!!,
            )
        }
        waitForText("Shared clip")
        waitFor { compose.onAllNodesWithContentDescription("Video by user1").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Video by user0").assertDoesNotExist()
        compose.onNodeWithContentDescription("Video by user1").performClick()
        waitForText("user1")
    }

    @Test
    fun minimalControlsAndLockCanBeReversed() {
        app.library.updateSettings { it.copy(hideAfterSec = 0) }
        openTheFirstTrendingClip()
        fun choose(label: String) {
            compose.onNodeWithContentDescription("More options").performClick()
            waitForText(label)
            compose.onNodeWithText(label).performScrollTo().performClick()
        }
        choose("Collapse tags")
        compose.onNodeWithText("Beach").assertDoesNotExist()
        choose("Expand tags")
        waitForText("Beach")
        choose("Minimal controls")
        waitFor { app.library.settings.value.minimalControls }
        compose.onNodeWithContentDescription("Like").assertDoesNotExist()
        choose("Show full controls")
        waitForText("user0")
        choose("Lock gestures")
        compose.onRoot().performTouchInput { swipeUp() }
        compose.onRoot().performTouchInput { doubleClick(center) }
        compose.onNodeWithContentDescription("Unlock gestures").performClick()
        waitForText("user0")
        compose.onNodeWithContentDescription("Like").assertExists()
    }

    private fun openTheFirstTrendingClip() {
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Video by user0").performClick()
        waitForText("user0")
    }

    private fun <T> scenarioViewModel(read: (MainViewModel) -> T): T {
        var out: T? = null
        scenario.onActivity { activity ->
            out = read(androidx.lifecycle.ViewModelProvider(activity)[MainViewModel::class.java])
        }
        @Suppress("UNCHECKED_CAST")
        return out as T
    }

    private fun scenarioBackStackIsEmpty() = scenarioViewModel { it.backStack.isEmpty() }

    @Test
    fun theBottomBarGoesToEachSectionAndBackToTheLastFeed() {
        waitForText("My Mix")
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithText("Explore").performClick()
        waitForText("Popular tags")
        assertEquals(HomeTab.Explore, scenarioViewModel { it.tab })

        compose.onNodeWithText("Library").performClick()
        waitForText("Saved searches")
        assertEquals(HomeTab.Library, scenarioViewModel { it.tab })

        // Feeds goes back to the feed that was open, not always the first one.
        compose.onNodeWithText("Feeds").performClick()
        waitFor { scenarioViewModel { it.tab } == HomeTab.Trending }
        compose.onNodeWithContentDescription("Shuffle this feed").assertExists()
    }

    @Test
    fun shuffleIsTheSameRoundButtonOnEveryFeed() {
        waitForText("My Mix")
        for (feed in listOf("My Mix", "Trending")) {
            compose.onNodeWithText(feed).performClick()
            waitFor { compose.onAllNodesWithContentDescription("Shuffle this feed").fetchSemanticsNodes().isNotEmpty() }
        }
        // A creator's page has one too, in the same corner.
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        scenario.onActivity { activity ->
            androidx.lifecycle.ViewModelProvider(activity)[MainViewModel::class.java].openCreator("user0")
        }
        waitFor { compose.onAllNodesWithContentDescription("Shuffle this feed").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun theLibraryHoldsLikedFollowingHistorySearchesAndLists() {
        val clip = com.oak404.redcast.data.Gif("clipzero", "user0", "https://m/a.mp4", "https://m/a.mp4", "", "", 12.0, listOf("Blonde"))
        app.library.addToList("Faves", clip)
        app.library.saveSearch(SearchQuery(tags = listOf("Blonde", "Beach")), 100)
        compose.onNodeWithText("Library").performClick()
        waitForText("Saved searches")
        listOf("Liked", "Following", "History", "Lists", "Faves", "Blonde + Beach").forEach {
            compose.onNodeWithText(it).assertExists()
        }

        // Signed out, Liked is the likes kept on this phone.
        app.library.addToList(MainViewModel.LOCAL_LIKES, clip)
        // (The phone's likes are also a list of their own, further down; the tile comes first.)
        compose.onAllNodesWithText("Liked").onFirst().performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Back").performClick()

        compose.onNodeWithText("Faves").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aSavedHomeTabThatMovedIntoTheLibraryStillOpens() {
        assertEquals(HomeTab.Library, HomeTab.named("Liked"))
        assertEquals(HomeTab.Library, HomeTab.named("Searches"))
        assertEquals(HomeTab.Trending, HomeTab.named("Trending"))
        assertEquals(HomeTab.Mix, HomeTab.named("Gone"))
    }

    @Test
    fun tuneMixHasAnEmptyStateAndAnAccessibleDiscoveryControl() {
        compose.onNodeWithContentDescription("Tune My Mix").performClick()
        waitForText("Learned interests")
        compose.onNodeWithText("No recent interests yet").assertExists()
        compose.onNodeWithContentDescription("Discovery percentage")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(45f) }
        waitFor { app.library.settings.value.discovery == 45 }
        compose.onNodeWithText("Creators").performClick()
        compose.onNodeWithText("Like, finish or save a clip to teach My Mix.").assertExists()
    }

    @Test
    fun adjustingAPinAndResettingRecentKeepsHistoryLikesAndRules() {
        val gif = sample("leaf")
        val vm = scenarioViewModel { it }
        scenario.onActivity {
            vm.toggleLike(gif, null, 0)
            vm.saveTo("Later", gif)
            vm.onClipSeen(gif)
            vm.hideTag("Hidden")
            vm.muteWord("Noise")
        }
        compose.onNodeWithContentDescription("Tune My Mix").performClick()
        waitForText("Learned interests")
        compose.onNodeWithContentDescription("Pin tag-leaf").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Weight for tag-leaf")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(20f) }
        waitFor { app.library.taste.value.tagWeights["tag-leaf"] == 20.0 }
        compose.onNodeWithText("Reset recent recommendations").performScrollTo().performClick()
        compose.onNodeWithText("Reset").performClick()
        waitFor { app.library.taste.value.recent.isEmpty() }
        val taste = app.library.taste.value
        assertEquals(listOf("tag-leaf"), taste.pinnedTags)
        assertEquals(20.0, taste.tagScores.getValue("tag-leaf"), 0.0)
        assertTrue("Hidden" in taste.hiddenTags && "noise" in taste.mutedWords)
        assertTrue("leaf" in taste.seen)
        assertEquals(listOf(gif), app.library.history.value)
        assertEquals(listOf(gif), app.library.lists.value["Liked"])
        assertEquals(listOf(gif), app.library.lists.value["Later"])
        compose.onNodeWithText("Creators").performClick()
        compose.onNodeWithText("Remove").performScrollTo().performClick()
        waitFor { "leaf" !in app.library.taste.value.creatorScores }
        compose.onNodeWithText("Restore interest").performScrollTo().performClick()
        waitFor { "leaf" in app.library.taste.value.creatorScores }
    }

    @Test
    fun mixExplainsADiscoveryAndLinksToItsSettings() {
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Video by user0").performClick()
        waitForText("user0")
        compose.onNodeWithContentDescription("More options").performClick()
        waitForText("Why this clip?")
        compose.onNodeWithText("Why this clip?").performClick()
        waitForText("A chance to discover something new")
        compose.onNodeWithText("Tune My Mix").performClick()
        waitForText("Learned interests")
    }

    @Test
    fun settingsIsAShortListOfPages() {
        compose.onNodeWithContentDescription("Account").performClick()
        compose.onNodeWithText("Settings").performClick()
        waitForText("Muted and hidden")
        SettingsPage.entries.forEach { compose.onNodeWithText(it.title).assertExists() }

        // Each page has its own settings, and what is changed on one is kept.
        compose.onNodeWithText("Appearance").performClick()
        waitForText("Feed layout")
        compose.onNodeWithText("List").performClick()
        waitFor { app.library.settings.value.layout == com.oak404.redcast.data.FeedLayout.List }
        compose.onNodeWithContentDescription("Back").performClick()

        val onEachPage = mapOf(
            SettingsPage.Playback to "Video quality",
            SettingsPage.Privacy to "App lock",
            SettingsPage.Hidden to "No muted words",
            SettingsPage.About to "Check for updates",
        )
        onEachPage.forEach { (page, setting) ->
            compose.onNodeWithText(page.title).performClick()
            waitForText(setting)
            compose.onNodeWithContentDescription("Back").performClick()
            waitForText("Muted and hidden")
        }
        // The list says what each page is set to.
        compose.onNodeWithText("list", substring = true).assertExists()
    }

    @Test
    fun mutingATagFromThePlayerStepsOverEveryClipWithIt() {
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Video by user0").performClick()
        waitForText("user0")

        compose.onNodeWithText("Blonde").performTouchInput { longClick() }
        waitForText("Mute “blonde” everywhere")
        compose.onNodeWithText("Mute “blonde” everywhere").performClick()

        // The next clip is Blonde too, so the player goes on to the one after it.
        waitForText("user2")
        assertTrue("blonde" in app.library.taste.value.mutedWords)
    }

    @Test
    fun matchingTheScreenLeavesWideClipsOutOfAnUprightPlayer() {
        fake.clips = listOf(
            FakeRedgifs.Clip("tall0", "user0", listOf("Asian"), FakeRedgifs.NOW + 1000, 1080, 1920),
            FakeRedgifs.Clip("wide1", "user1", listOf("Asian"), FakeRedgifs.NOW + 900, 1920, 1080),
            FakeRedgifs.Clip("tall2", "user2", listOf("Asian"), FakeRedgifs.NOW + 800, 720, 1280),
        )
        app.library.updateSettings { it.copy(matchOrientation = true) }
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Video by user0").performClick()
        waitForText("user0")

        compose.onRoot().performTouchInput { swipeUp() }
        waitForText("user2")
        assertTrue(compose.onAllNodesWithText("user1").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aReUploadShowsOnceInTheGallery() {
        val original = FakeRedgifs.Clip("original", "user0", listOf("Asian"), FakeRedgifs.NOW + 1000, 1080, 1920, 12.34)
        fake.clips = listOf(
            original,
            original.copy(id = "reupload", created = FakeRedgifs.NOW + 900),
            // The same creator's other clip, alike in all but its length.
            original.copy(id = "another", created = FakeRedgifs.NOW + 800, duration = 20.5),
            FakeRedgifs.Clip("lastone", "user3", listOf("Asian"), FakeRedgifs.NOW + 700),
        )
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user3").fetchSemanticsNodes().isNotEmpty() }

        // Three tiles for four clips: the original and the other clip, but not the re-upload.
        assertEquals(2, compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().size)
        compose.onAllNodesWithText("12s").assertCountEquals(1)
        compose.onAllNodesWithText("20s").assertCountEquals(1)
    }

    @Test
    fun swipingSidewaysDoesNothingButHoldingSortsIntoAList() {
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Video by user0").performClick()
        waitForText("user0")
        compose.onNodeWithText("Hold a clip to sort", substring = true).assertDoesNotExist()

        compose.onRoot().performTouchInput { swipeLeft() }
        compose.onRoot().performTouchInput { swipeRight() }
        waitForText("user0")
        assertTrue(app.library.taste.value.hiddenGifs.isEmpty())
        assertTrue(app.library.lists.value.isEmpty())

        compose.onRoot().performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(androidx.compose.ui.geometry.Offset(1f, 1f))
        }
        waitForText("Drag onto a list")
        compose.onRoot().performTouchInput { up() }
    }

    @Test
    fun moreLikeThisFollowsTheClipsLeastCommonTags() {
        // Plenty of clips share all three of the first clip's tags.
        fake.clips = fake.clips + List(70) { FakeRedgifs.Clip("same$it", "maker$it", listOf("Blonde", "Beach", "Sunset"), 0) }
        openMoreLikeTheFirstClip()
        waitForText("Like this: Sunset + Beach + Blonde")
    }

    @Test
    fun moreLikeThisDropsTagsUntilItFindsEnough() {
        // Only the first clip has all three tags, and Sunset + Beach finds no more, so it falls
        // back to the rarest tag alone.
        openMoreLikeTheFirstClip()
        waitForText("Like this: Sunset")
    }

    private fun openMoreLikeTheFirstClip() {
        compose.onNodeWithText("Trending").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Video by user0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Video by user0").performClick()
        waitForText("user0")
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("More like this").performClick()
    }

    @Test
    fun anExportImportsIntoAnotherPhone() {
        val library = app.library
        library.addToList("Faves", com.oak404.redcast.data.Gif("a", "u", "https://media.redgifs.com/a.mp4", "https://media.redgifs.com/a.mp4", "", "", 5.0, listOf("Blonde")))
        library.saveSearch(SearchQuery(tags = listOf("Blonde", "Beach")), 100)
        library.updateTaste { it.copy(mutedWords = setOf("gay")) }
        val file = org.json.JSONObject(library.exportJson().toString())

        // Another phone's library, with something of its own already.
        val other = com.oak404.redcast.data.Library(FreshContext(app))
        other.addToList("Faves", com.oak404.redcast.data.Gif("b", "u", "https://m/b.mp4", "https://m/b.mp4", "", "", 5.0, emptyList()))
        val result = other.importJson(file)

        assertEquals(listOf("b", "a"), other.lists.value.getValue("Faves").map { it.id })
        assertEquals(listOf(SearchQuery(tags = listOf("Blonde", "Beach"))), other.savedSearches.value.map { it.query })
        assertEquals(setOf("gay"), other.taste.value.mutedWords)
        assertEquals("Imported 1 list (1 clip), 1 saved search, 1 muted word", result.summary)
        // Importing the same file again changes nothing.
        other.importJson(file)
        assertEquals(listOf("b", "a"), other.lists.value.getValue("Faves").map { it.id })
    }

    /** A context whose preferences are separate from the app's, standing in for another phone. */
    private class FreshContext(base: Context) : android.content.ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("other-$name", mode)
        override fun getFilesDir(): java.io.File = java.io.File(super.getFilesDir(), "other").apply { mkdirs() }
    }

    @Test
    fun aChangedApiIsSaidPlainlyInsteadOfAnEmptyFeed() {
        fake.listingsChanged = true
        compose.onNodeWithText("Trending").performClick()
        waitForText("Redcast can't read RedGIFs' clip listings any more", substring = true)
        compose.onAllNodesWithText("Check for updates").onFirst().assertExists()
    }

    private fun waitForText(text: String, substring: Boolean = false) =
        waitFor { compose.onAllNodesWithText(text, substring).fetchSemanticsNodes().isNotEmpty() }

    /** Runs the main thread, including delayed work such as debounces, until [condition] holds. */
    private fun waitFor(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            compose.waitForIdle()
            if (condition()) return
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError(
                    "Timed out. Requests:\n" + fake.requests.joinToString("\n") +
                        "\nScreen:\n" + compose.onRoot(useUnmergedTree = true).printToString(),
                )
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }
    }

}

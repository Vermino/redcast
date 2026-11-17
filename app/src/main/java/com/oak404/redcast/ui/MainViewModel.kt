package com.oak404.redcast.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import android.net.ConnectivityManager
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.ApiChangedException
import com.oak404.redcast.data.Creator
import com.oak404.redcast.data.NewClips
import com.oak404.redcast.data.SavedSearch
import com.oak404.redcast.data.SearchOrder
import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.Profile
import com.oak404.redcast.data.Release
import com.oak404.redcast.data.SelfInstaller
import com.oak404.redcast.data.isNewer
import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.Signal
import com.oak404.redcast.data.ToyMode
import com.oak404.redcast.data.SearchQuery
import com.oak404.redcast.data.Suggestion
import com.oak404.redcast.data.normalizeWord
import com.oak404.redcast.data.searchOf
import com.oak404.redcast.data.TrendingTag
import com.oak404.redcast.data.videoUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

sealed interface Route {
    data class Listing(val feed: Feed) : Route
    data class Creator(val userName: String, val order: String, val feed: Feed) : Route
    data class Player(val feed: Feed, val startIndex: Int) : Route
    data object Following : Route
    /** The list of settings pages, or one of them. */
    data class Settings(val page: SettingsPage? = null) : Route
}

/** Settings, a page at a time. */
enum class SettingsPage(val title: String) {
    Appearance("Appearance"),
    Playback("Playback"),
    Toys("Toys"),
    Privacy("Privacy and data"),
    Hidden("Muted and hidden"),
    About("About and updates"),
}

/** The three places in the bottom bar. */
enum class Section(val label: String) {
    Feeds("Feeds"),
    Explore("Explore"),
    Library("Library"),
}

/** Where Redcast can open: one of the feeds, or another section. */
enum class HomeTab(val label: String, val section: Section) {
    Mix("My Mix", Section.Feeds),
    Trending("Trending", Section.Feeds),
    ForYou("For You", Section.Feeds),
    Explore("Explore", Section.Explore),
    Library("Library", Section.Library),
    ;

    companion object {
        val feeds = entries.filter { it.section == Section.Feeds }

        /** A saved name, including the tabs that have since moved into Library. */
        fun named(name: String): HomeTab = entries.firstOrNull { it.name == name }
            ?: if (name in MOVED_TO_LIBRARY) Library else Mix

        private val MOVED_TO_LIBRARY = setOf("Searches", "Liked", "Following", "Saved")
    }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = RedcastApp.get(application)
    private val api = app.api
    private val feeds = app.feeds
    val library = app.library
    val session = app.session
    val cast = app.cast
    val toys = app.toys

    /** Screens opened on top of Home; the last entry is the one showing. */
    val backStack = mutableStateListOf<Route>()

    val defaultTab: HomeTab
        get() = HomeTab.named(library.settings.value.defaultTab)

    var tab by mutableStateOf(defaultTab)

    /** The feed last looked at, which the bottom bar's Feeds goes back to. */
    private var feedTab = defaultTab.takeIf { it.section == Section.Feeds } ?: HomeTab.Mix

    /** One of the feed tabs. */
    fun showFeed(feed: HomeTab) {
        feedTab = feed
        tab = feed
    }

    /** The bottom bar: to a section's own page, from wherever this is. */
    fun goTo(section: Section) {
        if (searching) closeSearch()
        backStack.clear()
        tab = when (section) {
            Section.Feeds -> feedTab
            Section.Explore -> HomeTab.Explore
            Section.Library -> HomeTab.Library
        }
    }
    var ageConfirmed by mutableStateOf(library.ageConfirmed)
        private set

    /** A newer release to offer, and its download progress once the person says yes. */
    var update by mutableStateOf<Release?>(null)
        private set
    var updateProgress by mutableStateOf<Float?>(null)
        private set
    /** A dev build that downloaded itself and waits to be installed. */
    var updateReady by mutableStateOf<java.io.File?>(null)
        private set
    private val installer = SelfInstaller(application)
    /** Whether this build updates from the private Forgejo repo. */
    val devUpdates: Boolean get() = app.updates.isDev
    private var checkingForUpdates = false
    var autoscroll by mutableStateOf(true)

    /** Set when the sleep timer runs out; the phone player stays paused until it clears. */
    var sleeping by mutableStateOf(false)
        private set

    /** What the sleep timer was set to, while it's counting down. */
    var sleepMinutes by mutableStateOf<Int?>(null)
        private set

    /** Where the phone player is, so a new Cast session can pick up from the same clip. */
    private var playerPosition: Pair<Feed, Int>? = null
    // Unlikes made while the Liked feed is playing; taking them out then would shift the player.
    private val unlikedWhilePlaying = HashSet<String>()
    private var sleepJob: Job? = null

    private val trending = feeds.create(FeedSource.Trending)
    var mix by mutableStateOf(feeds.create(FeedSource.Mix))
        private set
    var forYou by mutableStateOf(feeds.create(FeedSource.ForYou))
        private set
    var liked by mutableStateOf(feeds.create(FeedSource.Liked))
        private set

    private val _likedIds = MutableStateFlow<Set<String>>(emptySet())
    val likedIds: StateFlow<Set<String>> = _likedIds.asStateFlow()

    private val _following = MutableStateFlow<List<Creator>>(emptyList())
    val following: StateFlow<List<Creator>> = _following.asStateFlow()

    private val _trendingTags = MutableStateFlow<List<TrendingTag>>(emptyList())
    val trendingTags: StateFlow<List<TrendingTag>> = _trendingTags.asStateFlow()

    private val _suggestions = MutableStateFlow<List<Suggestion>>(emptyList())
    val suggestions: StateFlow<List<Suggestion>> = _suggestions.asStateFlow()

    private val _userName = MutableStateFlow<String?>(null)
    val userName: StateFlow<String?> = _userName.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private var suggestJob: Job? = null

    private val _newClips = MutableStateFlow<Map<SearchQuery, NewClips>>(emptyMap())

    /** New clips per saved search, filled in by [refreshNewClips]. */
    val newClips: StateFlow<Map<SearchQuery, NewClips>> = _newClips.asStateFlow()
    private var newClipsCheckedAtMs = 0L
    private var newClipsJob: Job? = null

    /** Set when a reply from RedGIFs no longer has the shape Redcast reads. */
    val apiChanged: StateFlow<ApiChangedException?> = api.changed

    /** While "more like this" works out which tags to follow. */
    var findingSimilar by mutableStateOf(false)
        private set

    init {
        // Clips picked to try prepared toy tracks on.
        viewModelScope.launch(Dispatchers.IO) {
            app.prepared.testList?.let { library.seedList(it.name, it.gifs, it.built) }
        }
        // Only a few requests go out at a time, and the first screen's clips should be among
        // them: what isn't on that screen waits a moment.
        viewModelScope.launch {
            delay(LAUNCH_HEAD_START_MS)
            checkForUpdates(manual = false)
            refreshNewClips()
        }
        viewModelScope.launch {
            if (session.signedIn.value) refreshAccount()
            session.signedIn.drop(1).collect { signedIn ->
                forYou = feeds.create(FeedSource.ForYou)
                liked = feeds.create(FeedSource.Liked)
                _likedIds.value = emptySet()
                _following.value = emptyList()
                _userName.value = null
                if (signedIn) refreshAccount()
            }
        }
        viewModelScope.launch {
            cast.sessionStarted.collect {
                val (feed, index) = playerPosition ?: (feedFor(tab) to 0)
                feed.ensureLoaded(index + 1)
                cast.play(feed, index)
            }
        }
        viewModelScope.launch {
            try {
                _trendingTags.value = api.trendingTags()
            } catch (_: IOException) {
                // The tag row is a shortcut; My Mix works without it.
            }
        }
    }

    fun feedFor(tab: HomeTab): Feed = when (tab) {
        HomeTab.Mix -> mix
        HomeTab.ForYou -> forYou
        else -> trending
    }

    fun openGif(feed: Feed, index: Int) {
        // With the toy on, short clips are left out so it isn't jumping from clip to clip.
        val settings = library.settings.value
        val min = settings.toyMinClipSec
        val tapped = feed.items.value.getOrNull(index)
        val (playing, at) = if (settings.toyMode != ToyMode.Off && min > 0 && tapped != null) {
            feed.filtered(tapped) { it.durationSec >= min }.let { child ->
                child to child.items.value.indexOfFirst { it.id == tapped.id }.coerceAtLeast(0)
            }
        } else {
            feed to index
        }
        backStack += Route.Player(playing, at)
        if (cast.deviceName.value != null) cast.play(playing, at)
    }

    /** Opens [feed] in random order, starting from whatever comes up first. */
    fun shufflePlay(feed: Feed) {
        val shuffled = feed.shuffled()
        viewModelScope.launch {
            shuffled.ensureLoaded(1)
            if (shuffled.items.value.isNotEmpty()) openGif(shuffled, 0)
        }
    }

    /** Whether the search bar is open, and the tags and words being put together in it. */
    var searching by mutableStateOf(false)
    var draft by mutableStateOf(SearchQuery())

    fun openSearch(start: SearchQuery = SearchQuery()) {
        draft = start
        searching = true
        _suggestions.value = emptyList()
    }

    fun closeSearch() {
        searching = false
        draft = SearchQuery()
        _suggestions.value = emptyList()
    }

    /** Runs [query], or the draft with whatever is still typed in the box as its text. */
    fun search(query: SearchQuery) {
        _suggestions.value = emptyList()
        val tidy = query.copy(text = query.text.trim())
        if (tidy.isEmpty) return
        library.addSearch(tidy.toRecent())
        closeSearch()
        openListing(tidy.toSource())
    }

    /** A tag suggestion joins the draft; anything else is searched as text. */
    fun pickSuggestion(suggestion: Suggestion, exclude: Boolean = false) {
        _suggestions.value = emptyList()
        draft = when {
            exclude -> draft.withExcluded(suggestion.text)
            suggestion.isTag -> draft.withTag(suggestion.text)
            else -> return search(draft.copy(text = suggestion.text))
        }
    }

    /** Opens the search bar on the search behind [feed], so it can be changed. */
    fun editSearch(feed: Feed) {
        val query = searchOf(feed.source) ?: SearchQuery()
        if (backStack.lastOrNull().let { it is Route.Listing && it.feed === feed }) backStack.removeAt(backStack.lastIndex)
        openSearch(query)
    }

    /** Replaces the listing on top with [feed]'s search narrowed by [tag], or with [tag] left out. */
    fun narrow(feed: Feed, tag: String, exclude: Boolean = false) {
        val query = searchOf(feed.source) ?: return
        val narrowed = if (exclude) query.withExcluded(tag) else query.withTag(tag)
        library.addSearch(narrowed.toRecent())
        val top = backStack.lastIndex
        val route = Route.Listing(feeds.create(narrowed.toSource()))
        if (backStack.getOrNull(top).let { it is Route.Listing && it.feed === feed }) backStack[top] = route
        else backStack += route
    }

    fun onQueryChanged(query: String) {
        suggestJob?.cancel()
        val text = query.trim()
        if (text.length < MIN_SUGGEST_LENGTH) {
            _suggestions.value = emptyList()
            return
        }
        suggestJob = viewModelScope.launch {
            delay(SUGGEST_DEBOUNCE_MS)
            try {
                _suggestions.value = api.suggestions(text)
            } catch (_: IOException) {
                _suggestions.value = emptyList()
            }
        }
    }

    fun openTag(tag: String) = openListing(FeedSource.Tag(tag))

    fun muteWord(text: String) {
        val word = normalizeWord(text)
        if (word.isNotEmpty()) library.updateTaste { it.copy(mutedWords = it.mutedWords + word) }
    }

    fun unmuteWord(word: String) = library.updateTaste { it.copy(mutedWords = it.mutedWords - word) }

    fun muteTag(tag: String) = muteWord(tag)

    /** Follows [gif]'s least common tags, falling back to its first ones if that takes too long. */
    fun openSimilar(gif: Gif) {
        if (findingSimilar) return
        findingSimilar = true
        viewModelScope.launch {
            val tags = try {
                withTimeoutOrNull(SIMILAR_TIMEOUT_MS) { feeds.similarTags(gif) }
            } catch (_: IOException) {
                null
            }
            findingSimilar = false
            openListing(FeedSource.Similar(gif, tags ?: gif.tags.take(FALLBACK_SIMILAR_TAGS)))
        }
    }

    /** Whether [feed]'s search is on the Searches tab. */
    fun isSaved(query: SearchQuery?): Boolean =
        query != null && library.savedSearches.value.any { it.query == query }

    fun toggleSaved(query: SearchQuery) {
        if (isSaved(query)) {
            library.unsaveSearch(query)
            _message.value = "Removed from Searches"
        } else {
            library.saveSearch(query, nowSec())
            _message.value = "Saved to Searches. New clips will show up there."
        }
    }

    fun unsave(query: SearchQuery) = library.unsaveSearch(query)

    /** Opens a saved search, newest first when [newestFirst], and counts its clips as seen. */
    fun openSavedSearch(saved: SavedSearch, newestFirst: Boolean) {
        library.markSearchSeen(saved.query, nowSec())
        _newClips.value -= saved.query
        val query = if (newestFirst) saved.query.copy(order = SearchOrder.Latest) else saved.query
        openListing(query.toSource())
    }

    /** Checks each saved search for new clips, at most every few minutes unless [force]d. */
    fun refreshNewClips(force: Boolean = false) {
        val saved = library.savedSearches.value
        val now = System.currentTimeMillis()
        if (saved.isEmpty() || newClipsJob?.isActive == true) return
        if (!force && now - newClipsCheckedAtMs < NEW_CLIPS_EVERY_MS) return
        newClipsCheckedAtMs = now
        newClipsJob = viewModelScope.launch {
            saved.forEach { search ->
                try {
                    val found = feeds.newClips(search)
                    _newClips.value = if (found.count > 0) _newClips.value + (search.query to found)
                    else _newClips.value - search.query
                } catch (_: IOException) {
                    // A count is a nicety; the search itself still opens.
                }
            }
        }
    }

    fun dismissApiChanged() = api.dismissChanged()

    /** A listing that has clips on screen couldn't fetch its next page. */
    fun onLoadMoreFailed(error: Throwable) {
        _message.value = error.message ?: "Couldn't load more"
    }


    /**
     * Fetches the clips after [index] ahead of time: on Wi-Fi the starts of the next six and then
     * the whole of the next three, on mobile data just the starts of the next three.
     */
    fun preloadAfter(gifs: List<Gif>, index: Int) {
        val metered = isMetered()
        val next = gifs.drop(index + 1).take(if (metered) PRELOAD_METERED else PRELOAD_UNMETERED)
        app.preloader.preload(
            next.map(::playbackUrl),
            headBytes = PRELOAD_HEAD_BYTES,
            whole = if (metered) 0 else PRELOAD_WHOLE,
        )
    }

    fun stopPreloading() = app.preloader.cancel()

    fun importFrom(uri: Uri) {
        viewModelScope.launch {
            _message.value = try {
                val json = withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    val size = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                    if (size > MAX_IMPORT_BYTES) throw IOException("That file is too big to be a Redcast export")
                    val input = resolver.openInputStream(uri) ?: throw IOException("Couldn't open that file")
                    JSONObject(input.use { it.readBytes().decodeToString() })
                }
                val result = library.importJson(json)
                refreshMix()
                refreshNewClips(force = true)
                result.summary
            } catch (_: JSONException) {
                "That file isn't a Redcast export"
            } catch (e: IOException) {
                e.message
            }
        }
    }

    private fun nowSec() = System.currentTimeMillis() / 1000

    fun openSavedList(name: String) = openListing(FeedSource.SavedList(name))

    fun openHistory() = openListing(FeedSource.History)

    /** Signed in, the site's likes; signed out, the ones kept on this phone. */
    fun openLiked() {
        if (session.signedIn.value) backStack += Route.Listing(liked) else openSavedList(LOCAL_LIKES)
    }

    fun openFollowing() {
        backStack += Route.Following
    }

    fun clearHistory() {
        library.clearHistory()
        val top = backStack.lastIndex
        val route = backStack.getOrNull(top) as? Route.Listing ?: return
        if (route.feed.source == FeedSource.History) backStack[top] = Route.Listing(feeds.create(FeedSource.History))
    }

    /**
     * When Redcast comes to the front, at most every few hours (if allowed), or whenever the person
     * asks. Dev builds check more often and download a new build on their own.
     */
    fun checkForUpdates(manual: Boolean) {
        val now = System.currentTimeMillis()
        val every = if (app.updates.isDev) DEV_UPDATE_CHECK_EVERY_MS else UPDATE_CHECK_EVERY_MS
        if (!manual && (!library.settings.value.checkForUpdates || now - library.lastUpdateCheckMs < every)) {
            return
        }
        if (checkingForUpdates || updateProgress != null) return
        checkingForUpdates = true
        viewModelScope.launch {
            try {
                val release = app.updates.latest()
                library.lastUpdateCheckMs = now
                val newer = release != null && isNewer(release.version, installedVersion())
                when {
                    newer && app.updates.isDev -> prepareDevUpdate(release!!, manual)
                    newer && (manual || release!!.version != library.skippedVersion) -> update = release
                    manual -> _message.value = "Redcast is up to date"
                }
            } catch (e: IOException) {
                if (manual) _message.value = e.message
            } finally {
                checkingForUpdates = false
            }
        }
    }

    /** Fetches a dev build in the background, then offers to restart into it. */
    private suspend fun prepareDevUpdate(release: Release, manual: Boolean) {
        if (updateReady != null && update?.version == release.version) {
            if (manual) update = release
            return
        }
        val context = getApplication<Application>()
        if (manual) {
            update = release
            updateProgress = 0f
        }
        try {
            updateReady = app.updates.download(release, java.io.File(context.cacheDir, "updates")) {
                if (manual) viewModelScope.launch { updateProgress = it }
            }
            update = release
        } finally {
            updateProgress = null
        }
    }

    /** A dev build that is ready goes in while Redcast is out of sight, unless it's casting. */
    fun onAppHidden() {
        toys.onAppHidden()
        val file = updateReady ?: return

        if (!app.updates.isDev || cast.deviceName.value != null || !installer.canUpdateSilently()) return
        install(file)
    }

    fun dismissUpdate() {
        update = null
    }

    fun skipUpdate() {
        library.skippedVersion = update?.version
        update = null
    }

    /**
     * Downloads the release if needed and hands it to Android's installer. It asks the person to
     * confirm unless Redcast installed itself last time.
     */
    fun installUpdate() {
        val release = update ?: return
        val context = getApplication<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            _message.value = "Allow Redcast to install updates, then tap Update again"
            context.startActivity(
                Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        updateReady?.let {
            install(it)
            return
        }
        updateProgress = 0f
        viewModelScope.launch {
            try {
                install(app.updates.download(release, java.io.File(context.cacheDir, "updates")) {
                    viewModelScope.launch { updateProgress = it }
                })
            } catch (e: IOException) {
                _message.value = e.message
            } catch (e: RuntimeException) {
                // No installer to hand the file to, or the file can't be shared with it.
                if (e is kotlinx.coroutines.CancellationException) throw e
                _message.value = "Couldn't open the installer"
            } finally {
                updateProgress = null
            }
        }
    }

    private fun install(file: java.io.File) {
        try {
            installer.install(file)
            update = null
            updateReady = null
        } catch (e: IOException) {
            _message.value = "Update didn't install: ${e.message}"
        } catch (e: SecurityException) {
            _message.value = "Update didn't install: ${e.message}"
        }
    }

    private fun installedVersion(): String {
        val context = getApplication<Application>()
        return context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }

    fun openSettings(page: SettingsPage? = null) {
        backStack += Route.Settings(page)
    }

    fun confirmAge() {
        library.ageConfirmed = true
        ageConfirmed = true
    }

    fun updateSettings(change: (Settings) -> Settings) = library.updateSettings(change)

    /** The file to play on the phone. Chromecast always gets HD. */
    fun playbackUrl(gif: Gif): String {
        return gif.videoUrl(library.settings.value.quality, isMetered())
    }

    private val connectivityManager =
        getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var meteredAtMs = Long.MIN_VALUE
    private var metered = false

    /** Asked once per clip when a page is queued, so the answer is kept for a moment. */
    private fun isMetered(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (meteredAtMs == Long.MIN_VALUE || now - meteredAtMs > METERED_FOR_MS) {
            metered = connectivityManager.isActiveNetworkMetered
            meteredAtMs = now
        }
        return metered
    }

    fun exportTo(uri: Uri) {
        viewModelScope.launch {
            _message.value = try {
                val json = library.exportJson().toString(2)
                withContext(Dispatchers.IO) {
                    val output = getApplication<Application>().contentResolver.openOutputStream(uri)
                        ?: throw IOException("Couldn't open that file")
                    output.use { it.write(json.toByteArray()) }
                }
                "Exported"
            } catch (e: IOException) {
                e.message
            }
        }
    }

    fun openCreator(userName: String) {
        backStack += Route.Creator(userName, CREATOR_ORDER, feeds.create(FeedSource.CreatorGifs(userName, CREATOR_ORDER)))
    }

    fun sortCreator(route: Route.Creator, order: String) {
        val top = backStack.lastIndex
        if (backStack.getOrNull(top) == route) {
            backStack[top] = route.copy(order = order, feed = feeds.create(FeedSource.CreatorGifs(route.userName, order)))
        }
    }

    suspend fun profile(userName: String): Profile? = try {
        api.profile(userName)
    } catch (_: IOException) {
        null
    }

    private fun openListing(source: FeedSource) {
        backStack += Route.Listing(feeds.create(source))
    }

    fun back() {
        backStack.removeLastOrNull()
    }

    fun onPlayerPosition(feed: Feed, index: Int) {
        playerPosition = feed to index
        // Coming back from a profile should land on this clip, not the one first opened.
        val top = backStack.lastIndex
        val route = backStack.getOrNull(top) as? Route.Player ?: return
        if (route.feed === feed && route.startIndex != index) {
            backStack[top] = route.copy(startIndex = index)
            // The grid leaves out hidden and muted clips, so its place for this clip is the
            // number of clips before it that it still shows.
            val taste = library.taste.value
            feed.rememberScroll(feed.items.value.take(index).count { !taste.hidesByRule(it) }, 0)
        }
    }


    fun onPlayerClosed() {
        playerPosition = null
        liked.remove(unlikedWhilePlaying.toSet())
        unlikedWhilePlaying.clear()
    }

    fun onClipSeen(gif: Gif) {
        library.updateTaste { it.markSeen(gif.id) }
        library.addToHistory(gif)
    }

    fun onClipFinished(gif: Gif) = library.updateTaste { it.record(gif, Signal.Finished) }

    fun onClipSkipped(gif: Gif) = library.updateTaste { it.record(gif, Signal.Skipped) }

    /** Into a collection, which also counts toward My Mix. */
    fun saveTo(list: String, gif: Gif) {
        val already = library.lists.value[list].orEmpty().any { it.id == gif.id }
        library.addToList(list, gif)
        if (!already) library.updateTaste { it.record(gif, Signal.Saved) }
        _message.value = if (already) "Already in $list" else "Saved to $list"
    }

    fun setListDiscovery(on: Boolean) {
        library.updateSettings { it.copy(listDiscovery = on) }
        val top = backStack.lastIndex
        val route = backStack.getOrNull(top) as? Route.Listing ?: return
        if (route.feed.source is FeedSource.SavedList) backStack[top] = Route.Listing(feeds.create(route.feed.source))
    }

    fun togglePinned(tag: String) {
        library.updateTaste { it.togglePinned(tag) }
    }

    /** Rebuilds My Mix from the latest taste, which also drops clips seen since it loaded. */
    fun refreshMix() {
        mix = feeds.create(FeedSource.Mix)
    }

    fun hideGif(gif: Gif) = library.updateTaste { it.copy(hiddenGifs = it.hiddenGifs + gif.id) }

    fun hideCreator(userName: String) =
        library.updateTaste { it.copy(hiddenCreators = it.hiddenCreators + userName) }

    fun hideTag(tag: String) {
        library.updateTaste {
            it.copy(hiddenTags = it.hiddenTags + tag, pinnedTags = it.pinnedTags - tag)
        }
    }

    fun unhideTag(tag: String) = library.updateTaste { it.copy(hiddenTags = it.hiddenTags - tag) }

    fun unhideCreator(userName: String) =
        library.updateTaste { it.copy(hiddenCreators = it.hiddenCreators - userName) }

    fun unhideGifs() = library.updateTaste { it.copy(hiddenGifs = emptySet()) }

    /** Signed out, likes are the clips in the [LOCAL_LIKES] list on this phone. */
    fun isLiked(gif: Gif, siteLikes: Set<String>, lists: Map<String, List<Gif>>, signedIn: Boolean): Boolean =
        if (signedIn) gif.id in siteLikes else lists[LOCAL_LIKES].orEmpty().any { it.id == gif.id }

    /**
     * [index] is the clip's place in [from], which the site wants with every like. Signed out, the
     * like stays on the phone: it goes into the [LOCAL_LIKES] list and still teaches My Mix.
     */
    fun toggleLike(gif: Gif, from: Feed?, index: Int) {
        if (!session.signedIn.value) {
            val had = library.lists.value[LOCAL_LIKES].orEmpty().any { it.id == gif.id }
            if (had) {
                library.removeFromList(LOCAL_LIKES, gif.id)
            } else {
                library.addToList(LOCAL_LIKES, gif)
                library.updateTaste { it.record(gif, Signal.Liked) }
                if (!library.localLikeHintSeen) {
                    library.localLikeHintSeen = true
                    _message.value = "Liked on this phone. Sign in to like on RedGIFs too."
                }
            }
            return
        }
        val wasLiked = gif.id in _likedIds.value
        _likedIds.value = if (wasLiked) _likedIds.value - gif.id else _likedIds.value + gif.id
        if (!wasLiked) library.updateTaste { it.record(gif, Signal.Liked) }
        showInLiked(gif, liked = !wasLiked)
        viewModelScope.launch {
            try {
                api.setLiked(gif.id, !wasLiked, from?.source, index + 1)
            } catch (e: IOException) {
                _likedIds.value = if (wasLiked) _likedIds.value + gif.id else _likedIds.value - gif.id
                showInLiked(gif, liked = wasLiked)
                _message.value = e.message
            }
        }
    }

    /** The Liked feed is loaded once, so likes made here go into it directly. */
    private fun showInLiked(gif: Gif, liked: Boolean) {
        val playingLiked = playerPosition?.first === this.liked
        when {
            liked -> {
                unlikedWhilePlaying -= gif.id
                if (!playingLiked) this.liked.prepend(gif)
            }
            playingLiked -> unlikedWhilePlaying += gif.id
            else -> this.liked.remove(setOf(gif.id))
        }
    }

    fun toggleFollow(userName: String) {
        val current = _following.value
        val wasFollowing = current.any { it.userName == userName }
        _following.value =
            if (wasFollowing) current.filterNot { it.userName == userName } else current + Creator(userName, null)
        viewModelScope.launch {
            try {
                api.setFollowing(userName, !wasFollowing)
            } catch (e: IOException) {
                _following.value = current
                _message.value = e.message
            }
        }
    }

    /** Stops playback after [minutes], or cancels the timer when null. */
    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        sleeping = false
        sleepMinutes = minutes
        if (minutes == null) return
        sleepJob = viewModelScope.launch {
            delay(minutes * MS_PER_MINUTE)
            sleeping = true
            sleepMinutes = null
            cast.endSession()
        }
    }

    fun signOut() {
        viewModelScope.launch { session.signOut() }
    }

    fun clearMessage() {
        _message.value = null
    }

    private suspend fun refreshAccount() {
        try {
            _userName.value = api.myUserName()
            liked.ensureLoaded(SEED_LIKES)
            val likes = liked.items.value
            _likedIds.value += likes.map { it.id }
            seedTaste(likes)
            // Who is followed only shows on the Following tab and on profiles.
            delay(LAUNCH_HEAD_START_MS)
            var page = 1
            while (page <= MAX_FOLLOWING_PAGES) {
                val creators = api.following(page)
                if (creators.isEmpty()) break
                _following.value += creators
                page++
            }
        } catch (_: IOException) {
            // Account extras are best-effort; each tab shows its own error if it can't load.
        }
    }

    /** Gives My Mix a head start from existing likes, once per install. */
    private fun seedTaste(likes: List<Gif>) {
        if (library.seededFromLikes || likes.isEmpty()) return
        library.updateTaste { taste -> likes.fold(taste) { acc, gif -> acc.record(gif, Signal.Liked) } }
        library.seededFromLikes = true
        refreshMix()
    }

    companion object {
        /** The list that holds likes made while signed out. */
        const val LOCAL_LIKES = "Liked"
        private const val UPDATE_CHECK_EVERY_MS = 12 * 60 * 60 * 1000L
        private const val DEV_UPDATE_CHECK_EVERY_MS = 5 * 60 * 1000L
        /** Far more than any real export: a few thousand clips come to a couple of MB. */
        private const val MAX_IMPORT_BYTES = 32L * 1024 * 1024
        private const val CREATOR_ORDER = "latest"
        private const val MAX_FOLLOWING_PAGES = 10
        private const val SEED_LIKES = 80
        private const val MIN_SUGGEST_LENGTH = 2
        private const val SUGGEST_DEBOUNCE_MS = 250L
        private const val MS_PER_MINUTE = 60_000L
        private const val SIMILAR_TIMEOUT_MS = 4_000L
        private const val FALLBACK_SIMILAR_TAGS = 2
        private const val NEW_CLIPS_EVERY_MS = 10 * 60 * 1000L
        private const val PRELOAD_UNMETERED = 6
        private const val PRELOAD_METERED = 3
        private const val PRELOAD_WHOLE = 3
        private const val PRELOAD_HEAD_BYTES = 1_500_000L
        private const val METERED_FOR_MS = 2_000L
        private const val LAUNCH_HEAD_START_MS = 1_500L
    }
}

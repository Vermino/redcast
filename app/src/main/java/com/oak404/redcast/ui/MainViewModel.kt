package com.oak404.redcast.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import androidx.core.content.FileProvider
import android.net.ConnectivityManager
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.oak404.redcast.PreloadPolicy
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.ApiChangedException
import com.oak404.redcast.data.ApiPriority
import com.oak404.redcast.data.ClipFilter
import com.oak404.redcast.data.Creator
import com.oak404.redcast.data.NewClips
import com.oak404.redcast.data.SavedSearch
import com.oak404.redcast.data.SearchOrder
import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.Profile
import com.oak404.redcast.data.Release
import com.oak404.redcast.data.isNewer
import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.Signal
import com.oak404.redcast.data.ApiException
import com.oak404.redcast.data.SignInRequiredException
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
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
    /** The list of settings pages, or one of them; [extra] names a page from [extraSettingsTitle]. */
    data class Settings(val page: SettingsPage? = null, val extra: String? = null) : Route
}

/** Settings, a page at a time. */
enum class SettingsPage(val title: String) {
    Appearance("Appearance"),
    Playback("Playback"),
    Sound("Sound"),
    Filters("Clip filters"),
    Interests("Tune My Mix"),
    Privacy("Privacy"),
    Data("Data and backup"),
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

    /** Why the last attempt to update didn't reach the installer, shown in the update dialog. */
    var updateError by mutableStateOf<String?>(null)
        private set

    /** Set when the sleep timer runs out; the phone player stays paused until it clears. */
    var sleeping by mutableStateOf(false)
        private set

    /** What the sleep timer was set to, while it's counting down. */
    var sleepMinutes by mutableStateOf<Int?>(null)
        private set

    /**
     * Where the phone player is, by clip, so a new Cast session can pick up from the same clip
     * even when casting changes which clips the feed shows.
     */
    private var playerPosition: Pair<Feed, String>? = null

    /** Whether the screen is held upright, as the screens showing clips last reported it. */
    private val screenPortrait = MutableStateFlow(
        application.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE,
    )
    // Unlikes made while the Liked feed is playing; taking them out then would shift the player.
    private val unlikedWhilePlaying = HashSet<String>()
    private var sleepJob: Job? = null

    private val trending = feeds.create(FeedSource.Trending)
    var mix by mutableStateOf(feeds.create(FeedSource.Mix))
        private set
    private var refreshRound = 0
    private var activeRound = 0
    private var expandedMix = false
    private var mixRefresh: Job? = null
    private var previousMix = emptyList<Gif>()
    var forYou by mutableStateOf(feeds.create(FeedSource.ForYou))
        private set
    var liked by mutableStateOf(feeds.create(FeedSource.Liked))
        private set

    private val _likedIds = MutableStateFlow<Set<String>>(emptySet())
    val likedIds: StateFlow<Set<String>> = _likedIds.asStateFlow()
    private class LikeChange(var confirmed: Boolean, var wanted: Boolean, var known: Boolean)
    private val likeChanges = mutableMapOf<String, LikeChange>()
    @androidx.annotation.VisibleForTesting
    internal fun likePending(id: String) = id in likeChanges
    private val changedLikes = mutableSetOf<String>()
    private var partialLikeWrites = Mutex()
    private val listedLikes = mutableSetOf<String>()
    private var allLikesRead = false
    private class Pass(val gif: Gif)
    private var lastPass by mutableStateOf<Pass?>(null)
    val canUndoPass: Boolean get() = lastPass != null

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

    /** While [feed] waits out a RedGIFs rate limit, and until when; for the gallery to show. */
    fun waitingFor(feed: Feed) = feeds.waiting(feed)

    /** Set when a reply from RedGIFs no longer has the shape Redcast reads. */
    val apiChanged: StateFlow<ApiChangedException?> = api.changed

    /** While "more like this" works out which tags to follow. */
    var findingSimilar by mutableStateOf(false)
        private set
    private var similarJob: Job? = null

    init {
        // Only a few requests go out at a time, and the first screen's clips should be among
        // them: what isn't on that screen waits a moment.
        viewModelScope.launch {
            delay(LAUNCH_HEAD_START_MS)
            checkForUpdates(manual = false)
            refreshNewClips()
        }
        viewModelScope.launch {
            var initial = true
            session.accountVersion.collectLatest { version ->
                likeChanges.clear()
                changedLikes.clear()
                partialLikeWrites = Mutex()
                listedLikes.clear()
                allLikesRead = false
                unlikedWhilePlaying.clear()
                finishPass()
                backStack.removeAll { route ->
                    when (route) {
                        is Route.Listing -> route.feed.accountBound
                        is Route.Player -> route.feed.accountBound
                        else -> false
                    }
                }
                if (!initial) {
                    cast.discardAccountQueue()
                    previousMix = emptyList()
                    refreshRound = 0
                    activeRound = 0
                    expandedMix = false
                    mixRefresh?.cancel()
                    mix = feeds.create(FeedSource.Mix)
                }
                initial = false
                forYou = feeds.create(FeedSource.ForYou)
                liked = feeds.liked { ids, complete ->
                    if (version == session.accountVersion.value) {
                        val confirmed = ids.filterNot { it in changedLikes }
                        listedLikes += confirmed
                        _likedIds.value += confirmed.filterNot { it in likeChanges }
                        // Shuffle uses the same loader and can revisit page one.
                        if (complete) allLikesRead = true
                    }
                }
                _likedIds.value = emptySet()
                _following.value = emptyList()
                _userName.value = null
                if (session.signedIn.value) refreshAccount(version)
            }
        }
        viewModelScope.launch {
            // One filter for every feed: the gallery, the player and the Cast queue walk the same
            // list. Collected on the main thread, so a turn of the phone re-filters at once.
            combine(library.settings, screenPortrait, cast.deviceName) { settings, portrait, device ->
                ClipFilter.of(settings, portrait, casting = device != null)
            }.distinctUntilChanged().collect { filter ->
                cast.refilter(filter)
                feeds.setFilter(filter)
            }
        }
        viewModelScope.launch {
            cast.sessionStarted.collect {
                // The TV counts as wide: re-filter now, before finding the clip's place, rather
                // than whenever the collector above gets to it.
                feeds.setFilter(ClipFilter.of(library.settings.value, screenPortrait.value, casting = true))
                val (feed, gifId) = playerPosition ?: (feedFor(tab) to null)
                val index = gifId?.let { id -> feed.items.value.indexOfFirst { it.id == id } }?.takeIf { it >= 0 } ?: 0
                feed.ensureLoaded(index + 1)
                cast.play(feed, index)
            }
        }
        viewModelScope.launch {
            try {
                // A shortcut row, not the page on screen: it waits behind that page's requests.
                _trendingTags.value = withContext(ApiPriority.background) { api.trendingTags() }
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

    /** Told by the screens that show clips how the phone is held, for the screen-shape filter. */
    fun onScreenShape(portrait: Boolean) {
        screenPortrait.value = portrait
    }

    fun openGif(feed: Feed, index: Int) {
        backStack += Route.Player(feed, index)
        if (cast.deviceName.value != null) cast.play(feed, index)
    }

    /** Opens [feed] in random order, starting from whatever comes up first. */
    fun shufflePlay(feed: Feed) {
        val shuffled = feeds.shuffled(feed)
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

    internal fun openPublicLink(link: PublicLink) {
        searching = false
        when (link.kind) {
            // Show the clip before playing it. A link must never take over a connected TV.
            LinkKind.Clip -> openListing(FeedSource.SharedClip(link.key))
            LinkKind.Creator -> openCreator(link.key)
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
        val origin = backStack.lastOrNull()
        findingSimilar = true
        similarJob = viewModelScope.launch {
            try {
                val source = similarTo(gif)
                if (backStack.lastOrNull() === origin && !searching && playerPosition?.second == gif.id) openListing(source)
            } finally {
                findingSimilar = false
            }
        }
    }

    private suspend fun similarTo(gif: Gif): FeedSource.Similar {
        val tags = try {
            withTimeoutOrNull(SIMILAR_TIMEOUT_MS) { feeds.similarTags(gif) }
        } catch (_: IOException) {
            null
        }
        val taste = library.taste.value
        return FeedSource.Similar(gif, tags ?: gif.tags.filterNot { it in taste.hiddenTags || taste.mutes(it) }
            .take(FALLBACK_SIMILAR_TAGS))
    }

    /** The clips "more like this" would show for [gif], as a feed for the player's Similar panel. */
    suspend fun similarFeed(gif: Gif, discover: Boolean = false): Feed = feeds.create(similarTo(gif).copy(discover = discover))

    fun changeSimilarMode(source: FeedSource.Similar, discover: Boolean) {
        val top = backStack.lastIndex
        val listing = backStack.getOrNull(top) as? Route.Listing ?: return
        if (listing.feed.source == source && source.discover != discover) {
            backStack[top] = Route.Listing(feeds.create(source.copy(discover = discover)))
        }
    }

    /**
     * Queues [gif] to play after the clip being watched in [feed], on this phone and on the TV;
     * the feed carries on after it. While casting, "being watched" is the TV's clip if [feed] has
     * it, and otherwise [onScreenId], the clip the phone's player is on.
     */
    fun playNext(feed: Feed, gif: Gif, onScreenId: String?) {
        val casting = cast.deviceName.value != null
        if (casting && !cast.canQueueNext()) {
            _message.value = "The TV queue is changing. Try again."
            return
        }
        if (!feed.filter.value.passes(gif) || library.taste.value.hides(gif) ||
            (gif.promoted && !library.settings.value.showPromoted)
        ) {
            _message.value = "This clip no longer fits your filters"
            return
        }
        val onTv = cast.nowPlaying.value?.gifId
            ?.takeIf { id -> casting && feed.items.value.any { it.id == id } }
        val after = onTv ?: onScreenId
        if (after == null || !feed.playNext(gif, after)) {
            _message.value = if (gif.id == after) "That clip is playing now" else "Couldn't queue that clip"
            return
        }
        val at = feed.items.value.indexOfFirst { it.id == after }
        if (casting && at >= 0) cast.playNext(feed, at)
        _message.value = if (casting) "Updating the TV queue" else "Plays next"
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
     * Fetches the [upcoming] clips ahead of time, as much of them as the connection allows (see
     * [PreloadPolicy.plan]), and returns those whose posters are worth fetching too.
     */
    fun preloadAfter(upcoming: List<Gif>): List<Gif> {
        // Anything but "disabled" means Data Saver is on, even if this app is let off it.
        val dataSaver = connectivityManager.restrictBackgroundStatus != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED
        val plan = PreloadPolicy.plan(dataSaver, isMetered())
        app.preloader.preload(upcoming.take(plan.clips).map(::playbackUrl), plan)
        return upcoming.take(plan.posters)
    }

    fun holdPreloading(hold: Boolean) = app.preloader.hold(hold)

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

    /** On launch at most every few hours (if allowed), or whenever the person asks. */
    fun checkForUpdates(manual: Boolean) {
        val now = System.currentTimeMillis()
        if (!manual && (!library.settings.value.checkForUpdates || now - library.lastUpdateCheckMs < UPDATE_CHECK_EVERY_MS)) {
            return
        }
        viewModelScope.launch {
            try {
                val release = app.updates.latest()
                library.lastUpdateCheckMs = now
                val newer = release != null && isNewer(release.version, installedVersion())
                when {
                    newer && (manual || release.version != library.skippedVersion) -> {
                        if (release != update) updateError = null
                        update = release
                    }
                    manual -> _message.value = "Redcast is up to date"
                }
            } catch (e: IOException) {
                if (manual) _message.value = e.message
            }
        }
    }

    fun dismissUpdate() {
        update = null
        updateError = null
    }

    fun skipUpdate() {
        library.skippedVersion = update?.version
        update = null
        updateError = null
    }

    /**
     * Downloads the release, checks it against the checksum published with it, and only then hands
     * it to Android's installer, which asks the person to confirm.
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
        updateProgress = 0f
        updateError = null
        viewModelScope.launch {
            try {
                val file = app.updates.download(release, java.io.File(context.cacheDir, "updates")) {
                    viewModelScope.launch { updateProgress = it }
                }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
                context.startActivity(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                update = null
            } catch (e: IOException) {
                // Includes UpdateRejected: a checksum that is missing or doesn't match.
                updateError = e.message ?: "Couldn't download the update"
            } catch (e: RuntimeException) {
                // No installer to hand the file to, or the file can't be shared with it.
                if (e is kotlinx.coroutines.CancellationException) throw e
                _message.value = "Couldn't open the installer"
            } finally {
                updateProgress = null
            }
        }
    }

    private fun installedVersion(): String {
        val context = getApplication<Application>()
        return context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }

    fun openSettings(page: SettingsPage? = null) {
        backStack += Route.Settings(page)
    }

    /** A settings page from [extraSettingsTitle]. */
    fun openExtraSettings(key: String) {
        backStack += Route.Settings(extra = key)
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
        val gif = feed.items.value.getOrNull(index)
        playerPosition = gif?.let { feed to it.id }
        // Coming back from a profile should land on this clip, not the one first opened.
        val top = backStack.lastIndex
        val route = backStack.getOrNull(top) as? Route.Player ?: return
        if (route.feed === feed && route.startIndex != index) {
            backStack[top] = route.copy(startIndex = index)
            // The grid leaves out hidden and muted clips, so its place for this clip is the
            // number of clips before it that it still shows. The clip itself goes too, so the
            // place holds if the filter changes before the grid is back.
            val taste = library.taste.value
            feed.rememberScroll(feed.items.value.take(index).count { !taste.hidesByRule(it) }, 0, gif?.id)
        }
    }


    fun onPlayerClosed() {
        similarJob?.cancel()
        playerPosition = null
        liked.remove(unlikedWhilePlaying.toSet())
        unlikedWhilePlaying.clear()
    }

    fun onClipSeen(gif: Gif) {
        library.updateTaste { it.markSeen(gif.id) }
        library.addToHistory(gif)
    }

    fun onClipFinished(gif: Gif) = library.updateTaste { it.record(gif, Signal.Finished).rememberInterest(gif) }

    fun onClipSkipped(gif: Gif) {
        if (lastPass?.gif?.id != gif.id) library.updateTaste { it.record(gif, Signal.Skipped) }
    }

    fun notInterested(gif: Gif) {
        if (lastPass?.gif?.id == gif.id) return
        val pass = Pass(gif)
        lastPass = pass
        library.updateTaste { it.pass(gif) }
        interestsChanged()
        viewModelScope.launch {
            delay(8_000)
            if (lastPass === pass) finishPass()
        }
    }

    private fun finishPass() {
        lastPass = null
        if (library.taste.value.pendingPass != null) library.updateTaste { it.commitPass() }
    }

    fun undoPass() {
        if (lastPass == null) return
        lastPass = null
        library.updateTaste { it.copy(pendingPass = null) }
        interestsChanged()
    }

    private fun interestsChanged(keepRotation: Boolean = false) {
        if (keepRotation) {
            replaceMix(mix, activeRound, expandedMix)
        } else refreshMix()
        val (feed, id) = playerPosition ?: return
        // The receiver has its own queued order. New pages will use the latest taste.
        if (cast.deviceName.value == null) feed.rerankUpcoming(id, library.taste.value)
    }

    /** Into a collection, which also counts toward My Mix. */
    fun saveTo(list: String, gif: Gif) {
        val already = library.lists.value[list].orEmpty().any { it.id == gif.id }
        library.addToList(list, gif)
        if (!already) library.updateTaste { it.record(gif, Signal.Saved).rememberInterest(gif) }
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
        interestsChanged()
    }

    fun adjustInterest(name: String, creator: Boolean, weight: Double?) {
        library.updateTaste { it.adjust(name, creator, weight) }
        interestsChanged()
    }

    fun setDiscovery(percent: Int) {
        updateSettings { it.copy(discovery = percent.coerceIn(0, 100)) }
        interestsChanged()
    }

    fun resetRecent() {
        library.updateTaste { it.copy(recent = emptyList()) }
        interestsChanged(keepRotation = true)
    }

    /** Rebuild when explicit preferences change, keeping the first choice first. */
    fun refreshMix() {
        activeRound = 0
        expandedMix = false
        mix = feeds.mix(following.value.map { it.userName })
    }

    private fun replaceMix(previous: Feed, round: Int, broaden: Boolean) {
        val follows = following.value.map { it.userName }
        val collected = (previous.items.value.take(30) + previousMix).distinctBy { it.id }.take(60)
        mix = feeds.refreshMix(previous, round, follows, broaden, previousMix)
        activeRound = round
        expandedMix = broaden
        previousMix = collected
    }

    fun freshMix(broaden: Boolean = false) {
        if (mixRefresh?.isActive == true) return
        val current = mix
        mixRefresh = viewModelScope.launch {
            current.loading.first { !it }
            if (mix !== current) return@launch
            replaceMix(current, ++refreshRound, broaden)
        }
    }

    fun widenFromPlayer(feed: Feed) {
        val route = backStack.lastOrNull() as? Route.Player ?: return
        if (route.feed !== feed || feed.source != FeedSource.Mix) return
        backStack.removeLastOrNull()
        showFeed(HomeTab.Mix)
        freshMix(broaden = true)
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
                if (!library.localLikeHintSeen) {
                    library.localLikeHintSeen = true
                    _message.value = "Liked on this phone. Sign in to like on RedGIFs too."
                }
            }
            library.updateTaste { it.likeFeedback(gif, !had) }
            return
        }
        val wasLiked = gif.id in _likedIds.value
        fun show(value: Boolean) {
            _likedIds.value = if (value) _likedIds.value + gif.id else _likedIds.value - gif.id
        }
        show(!wasLiked)
        likeChanges[gif.id]?.let {
            it.wanted = !wasLiked
            return
        }
        val version = session.accountVersion.value
        val change = LikeChange(wasLiked, !wasLiked, wasLiked || allLikesRead || gif.id in changedLikes)
        likeChanges[gif.id] = change
        // Partial listings use an account-wide count. Don't let two different clips
        // change it between the before and after reads. A new login has its own lock.
        val guard = partialLikeWrites.takeIf { !allLikesRead || it.isLocked }
        viewModelScope.launch {
            guard?.lock()
            try {
                var reconcile = false
                while (version == session.accountVersion.value && (reconcile || change.wanted != change.confirmed)) {
                    val target = change.wanted
                    val before = if (target && !change.known) api.likeSummary() else null
                    if (version != session.accountVersion.value) return@launch
                    if (target != change.wanted) continue
                    try {
                        api.setLiked(gif.id, target, from?.source, index + 1)
                    } catch (e: IOException) {
                        if (version != session.accountVersion.value) return@launch
                        // A transport failure can lose the reply after the server applied the
                        // first write. Send the final opposite intent once in that case.
                        if (!reconcile && change.wanted != target && e !is ApiException && e !is SignInRequiredException) {
                            reconcile = true
                            continue
                        }
                        show(change.confirmed || gif.id in listedLikes)
                        _message.value = e.message
                        return@launch
                    }
                    if (version != session.accountVersion.value) return@launch
                    // A successful PUT can mean "already liked". If the directory
                    // was incomplete, require both a new first item and a count increase.
                    val added = before?.added(gif.id, api.likeSummary()) == true
                    if (version != session.accountVersion.value) return@launch
                    val scope = session.feedbackScope
                    if (scope != null && (change.known || added) && change.confirmed != target) {
                        library.updateTaste { it.likeFeedback(gif, target, scope) }
                    }
                    if (target) listedLikes.add(gif.id) else listedLikes.remove(gif.id)
                    changedLikes.add(gif.id)
                    reconcile = false
                    change.known = true
                    change.confirmed = target
                    showInLiked(gif, liked = target)
                }
            } finally {
                likeChanges.remove(gif.id, change)
                guard?.unlock()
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

    private suspend fun refreshAccount(version: Long) {
        try {
            val name = try { api.myUserName() } catch (_: IOException) { null }
            if (version != session.accountVersion.value) return
            _userName.value = name
            liked.ensureLoaded(SEED_LIKES)
            if (version != session.accountVersion.value) return
            val likes = liked.items.value.filterNot { it.id in changedLikes || it.id in likeChanges }
            seedTaste(likes)
            // Who is followed only shows on the Following tab and on profiles.
            delay(LAUNCH_HEAD_START_MS)
            var page = 1
            while (page <= MAX_FOLLOWING_PAGES) {
                val creators = api.following(page)
                if (version != session.accountVersion.value) return
                if (creators.isEmpty()) break
                _following.value += creators
                // Include available follows on the first personalized mix, without
                // disturbing an open player or a gallery the viewer has scrolled.
                if (page == 1 && playerPosition == null && mix.scrollIndex == 0 && refreshRound == 0) refreshMix()
                page++
            }
        } catch (_: IOException) {
            // Account extras are best-effort; each tab shows its own error if it can't load.
        }
    }

    /** Gives My Mix a head start from existing likes, once per install. */
    private fun seedTaste(likes: List<Gif>) {
        if (library.seededFromLikes) return
        if (likes.isEmpty()) {
            // Don't re-credit the first successful like as an imported like next launch.
            if (liked.exhausted.value && liked.error.value == null) library.seededFromLikes = true
            return
        }
        val scope = session.feedbackScope ?: return
        library.updateTaste { taste -> likes.fold(taste) { acc, gif -> acc.likeChanged(gif, true, scope) } }
        library.seededFromLikes = true
        refreshMix()
    }

    companion object {
        /** The list that holds likes made while signed out. */
        const val LOCAL_LIKES = "Liked"
        private const val UPDATE_CHECK_EVERY_MS = 12 * 60 * 60 * 1000L
        /** Far more than any real export: a few thousand clips come to a couple of MB. */
        const val MAX_IMPORT_BYTES = 32L * 1024 * 1024
        const val CREATOR_ORDER = "latest"
        const val MAX_FOLLOWING_PAGES = 10
        const val SEED_LIKES = 80
        const val MIN_SUGGEST_LENGTH = 2
        const val SUGGEST_DEBOUNCE_MS = 250L
        const val MS_PER_MINUTE = 60_000L
        const val SIMILAR_TIMEOUT_MS = 4_000L
        const val FALLBACK_SIMILAR_TAGS = 2
        const val NEW_CLIPS_EVERY_MS = 10 * 60 * 1000L
        const val METERED_FOR_MS = 2_000L
        const val LAUNCH_HEAD_START_MS = 1_500L
    }
}

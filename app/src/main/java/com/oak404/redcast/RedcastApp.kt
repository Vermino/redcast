package com.oak404.redcast

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.oak404.redcast.auth.Session
import com.oak404.redcast.cast.CastController
import com.oak404.redcast.cast.CastRelay
import com.oak404.redcast.data.Feeds
import com.oak404.redcast.data.Library
import com.oak404.redcast.data.RedgifsApi
import com.oak404.redcast.data.Updates
import com.oak404.redcast.sync.AudioTap
import com.oak404.redcast.sync.ClipNotes
import com.oak404.redcast.sync.FeedbackIssues
import com.oak404.redcast.sync.MotionAnalyzer
import com.oak404.redcast.sync.PreparedTracks
import com.oak404.redcast.sync.ToyFeedback
import com.oak404.redcast.toys.ToyLink
import com.oak404.redcast.sync.TimelineStore
import android.net.Uri
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.MainScope
import okhttp3.OkHttpClient
import java.io.File
import kotlin.concurrent.thread

class RedcastApp : Application(), ImageLoaderFactory {

    /** Outlives the UI so a Cast queue keeps topping up while the app is in the background. */
    val scope = MainScope()

    private val http by lazy { httpForTests ?: OkHttpClient() }
    val session by lazy { Session(this, http) }
    val api by lazy { RedgifsApi(session, http) }
    val library by lazy { Library(this) }
    val feeds by lazy { Feeds(api, library) }
    val updates by lazy {
        if (BuildConfig.DEV_UPDATES_URL.isEmpty()) Updates(http)
        else Updates(http, BuildConfig.DEV_UPDATES_URL) {
            library.devUpdateToken ?: BuildConfig.DEV_UPDATES_TOKEN.ifEmpty { null }
        }
    }
    val cast by lazy { CastController(this, scope, CastRelay(http)) }
    private val toyLink = lazy { ToyLink(this, { library.settings.value.toyCeiling }, { library.settings.value.toyPrefs }) }
    val toys by toyLink

    override fun onCreate() {
        super.onCreate()
        // A toy holds its last level until told otherwise, and every timer that would stop it
        // lives in this process. If the app is going down, send the stop first.
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (toyLink.isInitialized()) runCatching { toys.stopNow() }
            before?.uncaughtException(thread, error)
        }
        // Reading saved taste, lists and history takes a while; start now, off the main thread,
        // so it is done (or nearly) by the time the first screen asks for it. Not under
        // Robolectric: tests put saved data in place after the app object exists.
        if (Build.FINGERPRINT != "robolectric") thread(name = "library-load") { library }
    }

    @get:OptIn(UnstableApi::class)
    val motion by lazy {
        // Through the player's cache: a clip already fetched to play isn't fetched again to read.
        val sources = CacheDataSource.Factory()
            .setCache(videoCache)
            .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(http))
        MotionAnalyzer(http, File(cacheDir, "motion")) { url ->
            DataSourceInputStream(sources.createDataSource(), DataSpec(Uri.parse(url)))
        }
    }
    val timelines by lazy { TimelineStore(File(cacheDir, "timelines")) }
    val clipNotes by lazy {
        ClipNotes { runCatching { assets.open(ClipNotes.ASSET).bufferedReader().use { it.readText() } }.getOrNull() }
    }
    val toyFeedback by lazy { ToyFeedback(this) }
    val trained by lazy { com.oak404.redcast.sync.TrainedTracks(this) }
    val feedbackIssues by lazy {
        FeedbackIssues(
            http,
            BuildConfig.DEV_UPDATES_URL.replace("/releases/latest", "/issues").takeIf { it != BuildConfig.DEV_UPDATES_URL }.orEmpty(),
            BuildConfig.DEV_FEEDBACK_TOKEN,
        )
    }
    val prepared by lazy {
        PreparedTracks { runCatching { assets.open(PreparedTracks.ASSET).bufferedReader().use { it.readText() } }.getOrNull() }
    }

    /** Thumbnails and posters go over the same connections as the clips they belong to. */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this).okHttpClient { http }.build()

    @get:OptIn(UnstableApi::class)
    private val videoCache by lazy {
        SimpleCache(
            File(cacheDir, "video"),
            LeastRecentlyUsedCacheEvictor(VIDEO_CACHE_BYTES),
            StandaloneDatabaseProvider(this),
        )
    }

    @get:OptIn(UnstableApi::class)
    val preloader by lazy { Preloader(videoCache, OkHttpDataSource.Factory(http)) }

    /** The phone's player; [tap], if given, hears every clip's decoded sound for toy sync. */
    @OptIn(UnstableApi::class)
    fun createPlayer(tap: AudioTap? = null): ExoPlayer {
        val dataSource = CacheDataSource.Factory()
            .setCache(videoCache)
            .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(http))
        // Clips are short, so start as soon as a second is buffered instead of the default 2.5.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(MIN_BUFFER_MS, MAX_BUFFER_MS, START_BUFFER_MS, REBUFFER_MS)
            .build()
        val builder = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setLoadControl(loadControl)
        builder.setRenderersFactory(PlayerRenderersFactory(this, tap) { library.settings.value.levelAudio })
        return builder.build()
    }

    /**
     * The phone player's sound path: [tap], if given, hears each clip as it is, for toy sync, and
     * then the loudness leveler evens it out, switched by [levelAudio] as it plays.
     */
    @OptIn(UnstableApi::class)
    private class PlayerRenderersFactory(
        context: Context,
        private val tap: AudioTap?,
        private val levelAudio: () -> Boolean,
    ) : DefaultRenderersFactory(context) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean,
        ): AudioSink = DefaultAudioSink.Builder(context)
            .setAudioProcessors(listOfNotNull(tap?.let(::TeeAudioProcessor), LevelingAudioProcessor(levelAudio)).toTypedArray())
            .build()
    }

    companion object {
        private const val VIDEO_CACHE_BYTES = 300L * 1024 * 1024
        private const val MIN_BUFFER_MS = 15_000
        private const val MAX_BUFFER_MS = 30_000
        private const val START_BUFFER_MS = 1_000
        private const val REBUFFER_MS = 2_000

        fun get(context: Context) = context.applicationContext as RedcastApp

        /** Set by UI tests before the app first makes a request, to answer from fakes. */
        @VisibleForTesting
        var httpForTests: OkHttpClient? = null
    }
}

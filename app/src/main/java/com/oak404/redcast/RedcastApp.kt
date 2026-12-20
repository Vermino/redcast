package com.oak404.redcast

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.oak404.redcast.auth.Session
import com.oak404.redcast.cast.CastController
import com.oak404.redcast.cast.CastRelay
import com.oak404.redcast.data.ApiGate
import com.oak404.redcast.data.ApiStats
import com.oak404.redcast.data.Feeds
import com.oak404.redcast.data.Library
import com.oak404.redcast.data.RedgifsApi
import com.oak404.redcast.data.TagSizes
import com.oak404.redcast.data.Updates
import kotlinx.coroutines.MainScope
import okhttp3.OkHttpClient
import java.io.File
import kotlin.concurrent.thread

class RedcastApp : Application(), ImageLoaderFactory {

    /** Outlives the UI so a Cast queue keeps topping up while the app is in the background. */
    val scope = MainScope()

    /** Requests per endpoint and every 429, for Settings' diagnostics. */
    val apiStats = ApiStats()
    private val http by lazy {
        (httpForTests?.newBuilder() ?: OkHttpClient.Builder()).apply { interceptors().add(0, apiStats) }.build()
    }
    private val gate by lazy { ApiGate() }
    val session by lazy { Session(this, http, gate = gate) }
    val api by lazy { RedgifsApi(session, http, gate) }
    val library by lazy { Library(this) }
    val feeds by lazy { Feeds(api, library, TagSizes(getSharedPreferences("tag_sizes", MODE_PRIVATE))) }
    val updates by lazy { Updates(http) }
    val cast by lazy { CastController(this, scope, CastRelay(http)) { library.settings.value.autoscroll } }

    override fun onCreate() {
        super.onCreate()
        // Reading saved taste, lists and history takes a while; start now, off the main thread,
        // so it is done (or nearly) by the time the first screen asks for it. Not under
        // Robolectric: tests put saved data in place after the app object exists.
        if (Build.FINGERPRINT != "robolectric") thread(name = "library-load") { library }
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

    @OptIn(UnstableApi::class)
    fun createPlayer(): ExoPlayer {
        // Clips are short, so start as soon as a second is buffered instead of the default 2.5.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(MIN_BUFFER_MS, MAX_BUFFER_MS, START_BUFFER_MS, REBUFFER_MS)
            .build()
        return ExoPlayer.Builder(this)
            // The preloader's cache, read so that it steps aside for whatever is playing.
            .setMediaSourceFactory(DefaultMediaSourceFactory(preloader.playerSources))
            .setLoadControl(loadControl)
            .setRenderersFactory(LevelingRenderersFactory(this) { library.settings.value.levelAudio })
            .build()
    }

    /** Puts the loudness leveler in the player's sound path, switched by [enabled] as it plays. */
    @OptIn(UnstableApi::class)
    private class LevelingRenderersFactory(context: Context, private val enabled: () -> Boolean) :
        DefaultRenderersFactory(context) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean,
        ): AudioSink = DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(LevelingAudioProcessor(enabled)))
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

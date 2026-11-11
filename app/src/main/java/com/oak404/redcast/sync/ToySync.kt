package com.oak404.redcast.sync

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.MotionArea
import com.oak404.redcast.data.Settings
import com.oak404.redcast.data.ToyMode
import com.oak404.redcast.toys.Lovense
import com.oak404.redcast.toys.Scheduler
import com.oak404.redcast.toys.ToyGovernor
import com.oak404.redcast.toys.ToyLink
import com.oak404.redcast.toys.ToyMix
import com.oak404.redcast.toys.Signals
import com.oak404.redcast.toys.ToyRun
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/** Where the level for the clip on screen comes from. */
enum class SyncSource {
    Sound,
    Motion,
    /** Sound mode, but this clip is silent. */
    MotionNoSound,
    /** The clip's vibe track, made ahead of time. */
    Prepared,
    /** The viewer's own track for this clip, pressed out in train mode. */
    Trained,
    /** Train mode: the viewer's finger, right now. */
    Finger,
    /** The manual pad: the viewer drives the toy and the clip is only something to watch. */
    Manual,
}

data class ToySyncUi(
    val mode: ToyMode = ToyMode.Off,
    val run: ToyRun = ToyRun.Idle,
    val level: Int = 0,
    val ceiling: Int = 0,
    val source: SyncSource? = null,
    /** Motion is still being read for this clip. */
    val reading: Boolean = false,
    /** Motion couldn't be read for this clip. */
    val failed: Boolean = false,
    val bpm: Int? = null,
    val toyConnected: Boolean = false,
    /** The toy to show: the first connected one, else the first remembered ("" key when unknown). */
    val toyKey: String? = null,
    val toyName: String? = null,
)

/** For the dev overlay: the clip on screen, how far in, and the 0-1 intensity the toy was just fed. */
data class ToyLive(val gifId: String? = null, val positionMs: Long = 0, val intensity: Float? = null)

/**
 * Drives the paired toys from the full-screen player: from the clip's sound
 * ([AudioTap]) or its motion ([MotionAnalyzer], read before the clip plays),
 * through the [ToyGovernor]'s caps and timers, to the [ToyLink].
 *
 * The player calls [tick] about [TICK_MS] with what's on screen; nothing
 * reaches a toy until the viewer presses start, and pausing, leaving the
 * app or the player, casting and a dropped link all stop it.
 */
class ToySync(
    private val toys: ToyLink,
    private val analyzer: MotionAnalyzer,
    private val prepared: PreparedTracks,
    private val settings: StateFlow<Settings>,
    private val scope: CoroutineScope,
    private val trained: TrainedTracks? = null,
    /** Timelines read before, on disk; null keeps them in memory only. */
    private val store: TimelineStore? = null,
) {
    private val main = Handler(Looper.getMainLooper())
    private val scheduler = object : Scheduler {
        override fun post(delayMs: Long, task: Runnable) {
            main.postDelayed(task, delayMs)
        }

        override fun cancel(task: Runnable) {
            main.removeCallbacks(task)
        }
    }
    private val governor = ToyGovernor(
        scheduler,
        SystemClock::elapsedRealtime,
        { settings.value.toyCeiling },
        // Each toy plays its own part of the mix; the single level is only what the bubble shows.
        {},
        onChange = { publish() },
        mix = { signals -> toys.setMix(signals) },
    )
    private val build = ToyMix.Build()

    private val _ui = MutableStateFlow(ToySyncUi())
    val ui: StateFlow<ToySyncUi> = _ui.asStateFlow()

    // Separate from [ui], which would otherwise change every tick and redraw the whole player.
    private val _live = MutableStateFlow(ToyLive())
    val live: StateFlow<ToyLive> = _live.asStateFlow()

    /** Timelines read so far, by clip and area; a few clips' worth. */
    private val timelines = object : LinkedHashMap<String, MotionTimeline>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MotionTimeline>) = size > KEEP_TIMELINES
    }
    private val failed = HashSet<String>()
    private val reading = HashMap<String, Job>()
    /** One clip at a time, so the one on screen isn't slowed by the next. */
    private val decoder = Mutex()
    private var current: Gif? = null
    private var positionMs = 0L
    private var intensity: Float? = null
    private var lastMode = settings.value.toyMode
    private var lastPrefs = settings.value.toyPrefs

    init {
        toys.onLinkLost = { governor.linkLost() }
        scope.launch {
            settings.collect { now ->
                if (now.toyMode != lastMode) {
                    lastMode = now.toyMode
                    governor.reset()
                }
                governor.recap()
                if (now.toyPrefs != lastPrefs) {
                    lastPrefs = now.toyPrefs
                    governor.refresh()
                }
                publish()
            }
        }
        scope.launch { toys.status.collect { publish() } }
        scope.launch {
            toys.partnerStopped.collect {
                governor.refresh()
                publish()
            }
        }
    }

    /** The big button: start following, or stop. */
    fun toggle() {
        if (governor.run == ToyRun.Running) governor.stopByYou() else start()
    }

    fun start() {
        if (settings.value.toyMode == ToyMode.Off && manualSignals == null) return
        governor.start()
    }

    fun stop() = governor.stopByYou()

    /** Co-play: the partner's own stop, for their toys only. Pressing it again lets them play. */
    fun togglePartner() = toys.setPartnerStopped(!toys.partnerStopped.value)

    /** The app left the screen, the phone started casting, or the player closed: stop and forget the run. */
    fun reset() = governor.reset()

    fun release() {
        governor.reset()
        toys.onLinkLost = null
        reading.values.forEach { it.cancel() }
        reading.clear()
    }

    /** Read the motion of these clips ahead of time, where the mode needs it. */
    /**
     * The clip plays on a Cast device, not the phone: there's no sound to listen to here, so
     * clips without a prepared track follow motion, read on the phone from the clip itself.
     */
    var remote = false

    /**
     * Train mode: the toy follows the viewer's finger (0-1, 0 when not pressing) instead of the
     * clip. Null when not training.
     */
    var manual: Float? = null

    /**
     * The manual pad is open: the toy takes these (power as rhythm and build, the second lane as
     * depth) whatever the clip is doing, playing or paused. Null when the pad is closed.
     */
    var manualSignals: Signals? = null

    /** Train mode's playback: the toy follows the viewer's track for the clip, however little is pressed out. */
    var review = false

    fun prepare(gifs: List<Gif>, urlOf: (Gif) -> String) {
        val wanted = if (settings.value.toyMode == ToyMode.Off) {
            emptyList()
        } else {
            gifs.filter { sourceFor(it).let { source -> source == SyncSource.Motion || source == SyncSource.MotionNoSound } }
        }
        // Clips scrolled past aren't worth reading any more.
        val keys = wanted.map { key(it) }.toSet()
        reading.filterKeys { it !in keys }.values.forEach { it.cancel() }
        wanted.forEach { read(it, urlOf(it)) }
    }

    /**
     * What's on screen now: the clip, whether the phone is playing it and how
     * far in. Sends the toy the level for this moment.
     */
    fun tick(gif: Gif?, playing: Boolean, positionMs: Long, tap: AudioTap) {
        tap.response = settings.value.toyResponse.amount
        this.positionMs = positionMs
        if (gif?.id != current?.id) {
            // The next clip carries on from this one: no drop to still in between. The build keeps
            // its swell, and the toy holds until the new clip's first reading (a second at most).
            intensity = null
            current = gif
        }
        manualSignals?.let { pad ->
            intensity = pad.rhythm
            if (governor.run == ToyRun.Running) governor.feed(pad)
            return publish()
        }
        if (governor.run != ToyRun.Running || gif == null) {
            intensity = null
            return publish()
        }
        if (!playing) {
            intensity = null
            governor.quiet()
            return publish()
        }
        val timeline = timelines[key(gif)]
        // A level takes a moment to be felt (the gap between sends, Bluetooth, the motor getting
        // up to speed), so the toy is sent what the clip will be doing by then. A track is read
        // that far ahead; the sound, which is decoded ahead of the speaker, is read less far back.
        val lead = leadMs(settings.value, remote)
        val ahead = positionMs + lead
        val intensity = when (sourceFor(gif)) {
            SyncSource.Finger -> manual
            SyncSource.Trained -> trained?.get(gif.id)?.timeline()?.intensityAt(ahead)
            SyncSource.Prepared -> prepared[gif.id]?.intensityAt(ahead)
            SyncSource.Sound -> tap.intensityAt(leadMs = lead)
            else -> when {
                timeline != null -> timeline.intensityAt(ahead)
                // Motion isn't read yet: a clip with sound follows that meanwhile (not when casting:
                // the phone isn't playing it).
                gif.hasAudio && !remote -> tap.intensityAt(leadMs = lead)
                else -> null
            }
        }
        this.intensity = intensity
        // Nothing to follow yet (buffering, still reading): the governor goes quiet by itself.
        if (intensity != null) {
            governor.feed(Signals(intensity, ToyMix.depthOf(intensity), build.next(intensity, TICK_MS)))
        }
        publish()
    }

    private fun sourceFor(gif: Gif): SyncSource = when {
        manual != null -> SyncSource.Finger
        review && trained?.get(gif.id) != null -> SyncSource.Trained
        (trained?.get(gif.id)?.covered ?: 0f) >= TRAINED_ENOUGH -> SyncSource.Trained
        settings.value.toyPrepared && prepared[gif.id] != null -> SyncSource.Prepared
        settings.value.toyMode == ToyMode.Motion || remote -> SyncSource.Motion
        gif.hasAudio -> SyncSource.Sound
        else -> SyncSource.MotionNoSound
    }

    private fun key(gif: Gif, area: MotionArea = settings.value.motionArea) = "${gif.id}/${area.name}"

    private fun read(gif: Gif, url: String) {
        val key = key(gif)
        if (key in timelines || key in failed || reading[key]?.isActive == true) return
        reading[key] = scope.launch {
            try {
                val kept = store?.let { withContext(Dispatchers.IO) { it.read(key) } }
                timelines[key] = kept ?: decoder.withLock { analyzer.analyze(url, settings.value.motionArea) }
                    .also { fresh -> store?.let { withContext(Dispatchers.IO) { it.write(key, fresh) } } }
            } catch (_: IOException) {
                failed += key
            } finally {
                // A read cancelled and started again since belongs to its new job.
                if (reading[key] === coroutineContext[Job]) reading.remove(key)
                publish()
            }
        }
        publish()
    }

    private fun publish() {
        val gif = current
        val source = if (manualSignals != null) SyncSource.Manual else gif?.let(::sourceFor)
        val key = gif?.let { key(it) }
        val motion = source == SyncSource.Motion || source == SyncSource.MotionNoSound
        val toyList = toys.status.value.toys
        val shown = toyList.firstOrNull { it.state == "connected" } ?: toyList.firstOrNull()
        _ui.value = ToySyncUi(
            mode = settings.value.toyMode,
            run = governor.run,
            level = governor.level,
            ceiling = settings.value.toyCeiling,
            source = source,
            reading = motion && reading[key]?.isActive == true,
            failed = motion && key in failed,
            bpm = when {
                source == SyncSource.Prepared -> gif?.let { prepared[it.id]?.bpm }
                motion -> timelines[key]?.bpm
                else -> null
            },
            toyConnected = toys.status.value.connected,
            toyKey = shown?.modelKey,
            toyName = shown?.let { it.modelName.takeIf { name -> name != Lovense.UNKNOWN.name } ?: it.name },
        )
        _live.value = ToyLive(gif?.id, positionMs, intensity)
    }

    companion object {
        const val TICK_MS = 50L

        /** How far ahead of the picture the toy is sent, on the phone or while casting. */
        fun leadMs(settings: Settings, casting: Boolean): Long =
            (if (casting) settings.toyCastLeadMs else settings.toyLeadMs).toLong()
        /** A trained track the toy follows once this much of the clip is pressed out. */
        const val TRAINED_ENOUGH = 0.5f
        private const val KEEP_TIMELINES = 8
    }
}

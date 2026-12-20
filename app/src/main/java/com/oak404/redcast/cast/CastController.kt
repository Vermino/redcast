package com.oak404.redcast.cast

import androidx.annotation.VisibleForTesting
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

import android.net.Uri
import android.util.Log
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.ClipFilter
import com.oak404.redcast.data.Gif
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress

/** What the receiver is showing right now. */
data class NowPlaying(val gifId: String, val paused: Boolean)

class CastController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val relay: CastRelay,
    private val autoscroll: () -> Boolean,
) {

    private val castContext = runCatching { CastContext.getSharedInstance(context) }.getOrNull()

    /** False without Google Play services, which the Cast SDK depends on. */
    val available: Boolean get() = castContext != null

    private val _deviceName = MutableStateFlow<String?>(null)
    val deviceName: StateFlow<String?> = _deviceName.asStateFlow()

    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _nowPlaying.asStateFlow()

    private var relayAddress: InetAddress? = null
    private val _problem = MutableStateFlow<String?>(null)


    /** Why casting stopped, shown to the user until the next attempt. */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _sessionStarted = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Fires for a newly connected device, not when rejoining one that's already playing. */
    val sessionStarted: SharedFlow<Unit> = _sessionStarted.asSharedFlow()

    private var client: RemoteMediaClient? = null
    private var feed: Feed? = null

    // Tags this app's queue so status from an older queue, or another sender's, is ignored.
    private var generation = 0L
    private var nextSeq = 0
    private var lastSeq = -1
    private var handledIdleSeq = -1
    private var failedInARow = 0
    private var topUpJob: Job? = null
    private var loadingQueue: Job? = null
    private var watchRemoval: Job? = null
    private var pendingStart: CastQueuePlan.Start? = null
    private var queues = ReceiverQueues()

    private val mediaCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() = onStatus()
        override fun onQueueStatusUpdated() = onStatus()
    }

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) {
            attach(session)
            _sessionStarted.tryEmit(Unit)
        }

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = attach(session)
        override fun onSessionEnded(session: CastSession, error: Int) = detach()
        override fun onSessionStartFailed(session: CastSession, error: Int) = detach()
        override fun onSessionResumeFailed(session: CastSession, error: Int) = detach()
        override fun onSessionStarting(session: CastSession) = Unit
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
        override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
    }

    init {
        castContext?.sessionManager?.let { manager ->
            manager.addSessionManagerListener(sessionListener, CastSession::class.java)
            manager.currentCastSession?.takeIf { it.isConnected }?.let(::attach)
        }
    }

    /** Replaces whatever is on the receiver with [source], starting at [index]. */
    fun play(source: Feed, index: Int) {
        if (client == null) return
        startQueue(source, index)
    }

    /** Moves to [index], staying inside the current queue when it already holds that item. */
    fun jumpTo(source: Feed, index: Int) {
        val client = client ?: return
        val queued = client.mediaStatus?.takeIf { source === feed }?.queueItems?.firstOrNull {
            // After [playNext] the clip then playing keeps a number from the old order.
            seqOf(it) == index && generationOf(it) == generation
        }
        if (queued != null) client.queueJumpToItem(queued.itemId, null) else play(source, index)
    }

    /** A queue edit keeps the current item, which still carries its old sequence number. */
    private var retained: ReceiverItem? = null
    private var retainedSeq = -1
    private var editingTail = false

    private fun identity(item: MediaQueueItem): ReceiverItem? = item.customData?.let {
        ReceiverItem(it.optLong(KEY_GENERATION), item.itemId, it.optString(KEY_GIF_ID))
    }

    fun canQueueNext(): Boolean {
        val receiver = client ?: return true // The no-receiver test fixture checks the local queue.
        if (editingTail || pendingStart != null) return false
        val status = receiver.mediaStatus ?: return false
        val current = status.getQueueItemById(status.currentItemId) ?: return false
        return feed != null && (generationOf(current) == generation || retained?.let { it == identity(current) } == true)
    }

    /** Insert before removing, so a rejected insert cannot silently empty a playing queue. */
    fun playNext(source: Feed, index: Int) {
        val receiver = client ?: return
        val status = receiver.mediaStatus ?: return
        val playing = status.getQueueItemById(status.currentItemId) ?: return
        if (!canQueueNext()) return
        if (status.playerState == MediaStatus.PLAYER_STATE_IDLE) return startQueue(source, index + 1)
        val order = status.queueItems
        val at = order.indexOfFirst { it.itemId == playing.itemId }
        if (at < 0) return
        val before = order.getOrNull(at + 1)?.itemId ?: MediaQueueItem.INVALID_ITEM_ID
        val replace = order.filter { it.itemId != playing.itemId && queues.owns(generationOf(it)) }.map { it.itemId }
        val edit = maxOf(System.currentTimeMillis(), generation + 1)
        generation = edit
        val kept = identity(playing)
        retained = kept
        retainedSeq = index
        val selected = source.items.value.getOrNull(index + 1)
        feed = source
        topUpJob?.cancel()
        handledIdleSeq = -1
        failedInARow = 0
        _problem.value = null
        val items = queueItems(source, index + 1)
        lastSeq = index
        nextSeq = index + 1 + items.size
        if (items.isEmpty()) return
        editingTail = true
        watchWithdrawals(source, receiver)
        queues.sent(edit)
        fun current() = client === receiver && generation == edit && feed === source
        fun finish(success: Boolean) {
            if (!current()) return
            editingTail = false
            if (success) {
                onStatus()
                return
            }
            // Rebuild at the receiver's current position only if an edit failed
            // while it was still playing our queue. Never replace another sender.
            val latest = receiver.mediaStatus
            val active = latest?.getQueueItemById(latest.currentItemId)?.let(::identity)
            if (latest != null && active != null && queues.mayRecover(active)) {
                // If playback moved on during insertion, rebase at the new owned playhead.
                if (active != kept && active.generation != edit && selected != null) {
                    source.playNext(selected, active.gifId)
                }
                val resume = CastQueuePlan.afterFilter(source, active.gifId, receiver.approximateStreamPosition,
                    latest.playerState == MediaStatus.PLAYER_STATE_PAUSED)
                if (resume != null) {
                    startQueue(source, resume.index, resume.positionMs, resume.paused, replace = true)
                    return
                }
            }
            retained = null
            feed = null
            _problem.value = "The TV couldn't update the queue. Select the clip to play it."
        }
        receiver.queueInsertItems(items.toTypedArray(), before, null).setResultCallback { result ->
            if (!current()) return@setResultCallback
            val latest = receiver.mediaStatus
            val currentItem = latest?.getQueueItemById(latest.currentItemId)
            if (!result.status.isSuccess || !queues.canFinishEdit(currentItem?.let(::identity), kept, edit)) {
                finish(false)
            } else if (replace.isEmpty()) {
                finish(true)
            } else {
                receiver.queueRemoveItems(replace.toIntArray(), null).setResultCallback { finish(it.status.isSuccess) }
            }
        }
    }
    /** A retry can remove one provisional clip while leaving the rest of the page intact. */
    private fun watchWithdrawals(source: Feed, receiver: RemoteMediaClient) {
        watchRemoval?.cancel()
        if (source.source !is com.oak404.redcast.data.FeedSource.Similar) return
        var previous = source.items.value
        watchRemoval = scope.launch {
            source.items.collect { clips ->
                if (client !== receiver || feed !== source) return@collect
                val ids = clips.mapTo(hashSetOf()) { it.id }
                if (previous.any { it.id !in ids }) rebuild(source, receiver, previous, null)
                previous = clips
            }
        }
    }

    /** The receiver already has a copy of the next clips. Rebuild it if the list changed. */
    fun refilter(filter: ClipFilter) {
        val source = feed ?: return
        val remote = client ?: return
        if (source.filter.value == filter) return
        rebuild(source, remote, source.items.value, filter)
    }

    private fun rebuild(source: Feed, remote: RemoteMediaClient, before: List<Gif>, filter: ClipFilter?) {
        val status = remote.mediaStatus
        val current = status?.getQueueItemById(status.currentItemId)
        val data = current?.customData
        val active = data?.optLong(KEY_GENERATION)
        val pending = pendingStart
        // A status without a current item is normal between clips. A different sender's
        // item is not ours to replace.
        if (!queues.observe(current != null, active)) return
        val anchor = when {
            pending != null -> before.getOrNull(pending.index)?.id
            active == generation -> data.optString(KEY_GIF_ID)
            else -> _nowPlaying.value?.gifId ?: return
        }
        val position = pending?.positionMs ?: if (active == generation || (current != null && identity(current) == retained)) {
            remote.approximateStreamPosition
        } else 0L
        val paused = pending?.paused ?: (status?.playerState == MediaStatus.PLAYER_STATE_PAUSED || _nowPlaying.value?.paused == true)
        if (filter != null) source.setFilter(filter)
        if (before === source.items.value) return
        val start = CastQueuePlan.afterFilter(source, anchor, position, paused,
            previousIds = if (filter == null) before.map { it.id } else emptyList())
        if (start != null) {
            startQueue(source, start.index, start.positionMs, start.paused, replace = true)
        } else {
            discardFilteredQueue(remote)
        }
    }

    private fun discardFilteredQueue(remote: RemoteMediaClient) {
        watchRemoval?.cancel()
        editingTail = false
        retained = null
        queues.invalidate(generation)
        loadingQueue?.cancel()
        topUpJob?.cancel()
        pendingStart = null
        feed = null
        _nowPlaying.value = null
        val status = remote.mediaStatus ?: return
        val active = status.getQueueItemById(status.currentItemId)?.customData?.optLong(KEY_GENERATION)
        stopDiscarded(remote, active)
    }

    private fun stopDiscarded(remote: RemoteMediaClient, active: Long?) {
        if (!queues.shouldStop(active)) return
        remote.stop().setResultCallback { result ->
            val status = remote.mediaStatus
            if (!result.status.isSuccess && client === remote &&
                status?.getQueueItemById(status.currentItemId)?.customData?.optLong(KEY_GENERATION) == active
            ) _problem.value = "The TV couldn't stop the previous queue"
        }
    }

    /** For UI tests: acts as though a device called [name] were connected (null: none), with no receiver behind it. */
    @VisibleForTesting
    internal fun pretendConnectedForTests(name: String?) {
        _deviceName.value = name
    }

    /** Disconnects from the receiver, which stops playback on the TV. */
    fun endSession() {
        castContext?.sessionManager?.endCurrentSession(true)
    }

    /** A new login must never top up a previous account's queue. */
    fun discardAccountQueue() {
        if (feed?.accountBound == true) client?.let(::discardFilteredQueue)
    }

    fun togglePlayback() {
        client?.togglePlayback()
    }

    internal val timeline = ReceiverTimeline(
        read = ::receiverPosition,
        send = { options, complete ->
            val remote = client
            remote?.seek(options)?.setResultCallback { result ->
                if (client === remote) complete(result.status.isSuccess)
            }
        },
        report = { success ->
            if (!success && _problem.value == null) _problem.value = SEEK_FAILED
            if (success && _problem.value == SEEK_FAILED) _problem.value = null
        },
    )

    private fun receiverPosition(): ReceiverPosition? {
        val remote = client ?: return null
        val status = remote.mediaStatus ?: return null
        val item = status.getQueueItemById(status.currentItemId) ?: return null
        val key = identity(item) ?: return null
        if (feed == null || (key.generation != generation && key != retained)) return null
        return ReceiverPosition(
            key,
            remote.approximateStreamPosition,
            remote.streamDuration,
            status.isMediaCommandSupported(MediaStatus.COMMAND_SEEK),
        )
    }

    /** With autoscroll off the receiver loops the current clip, matching the phone. */
    fun syncRepeatMode() {
        if (feed == null) return
        queues.requestRepeat(generation)
        val remote = client ?: return
        if (receiverPosition() != null && queues.takeRepeat(generation)) remote.queueSetRepeatMode(repeatMode(), null)
    }

    // A queue can start from the gallery, before the player has ever been on screen.
    @VisibleForTesting
    internal fun repeatMode() =
        if (autoscroll()) MediaStatus.REPEAT_MODE_REPEAT_OFF else MediaStatus.REPEAT_MODE_REPEAT_SINGLE

    private fun attach(session: CastSession) {
        client?.unregisterCallback(mediaCallback)
        client = session.remoteMediaClient
        client?.registerCallback(mediaCallback)
        val device = session.castDevice?.friendlyName ?: "TV"
        _deviceName.value = device
        val address = networkAddress()
        if (address == null) {
            // Without the relay the TV asks the media host itself and is refused, which would
            // only show up later as clips that won't play.
            _problem.value = "Connect this phone to the same Wi-Fi as the TV to cast"
        } else {
            // A session picked up again after the Wi-Fi changed needs the relay at the new address.
            if (address != relayAddress) relay.stop()
            relayAddress = address
            runCatching { relay.start(address) }.onFailure { Log.w(TAG, "Relay failed to start", it) }
        }
        CastKeepAliveService.start(context, device)
        onStatus()
    }

    private fun detach() {
        watchRemoval?.cancel()
        retained = null
        editingTail = false
        client?.unregisterCallback(mediaCallback)
        client = null
        feed = null
        queues = ReceiverQueues()
        loadingQueue?.cancel()
        pendingStart = null
        topUpJob?.cancel()
        _deviceName.value = null
        _nowPlaying.value = null
        if (_problem.value == SEEK_FAILED) _problem.value = null
        relay.stop()
        CastKeepAliveService.stop(context)
    }

    private fun startQueue(source: Feed, seq: Int, positionMs: Long = 0, paused: Boolean = false, replace: Boolean = false) {
        watchRemoval?.cancel()
        val queueGeneration = maxOf(System.currentTimeMillis(), generation + 1)
        generation = queueGeneration
        retained = null
        editingTail = false
        feed = source
        handledIdleSeq = -1
        failedInARow = 0
        _problem.value = null
        topUpJob?.cancel()
        loadingQueue?.cancel()
        pendingStart = CastQueuePlan.Start(seq, positionMs, paused)
        loadingQueue = scope.launch {
            // Replace stale items immediately. The regular low-water callback fills the rest.
            if (!replace) source.ensureLoaded(seq + CastQueuePlan.BATCH_SIZE)
            if (generation != queueGeneration || feed !== source) return@launch
            val items = queueItems(source, seq, paused)
            if (items.isEmpty()) {
                pendingStart = null
                return@launch
            }
            nextSeq = seq + items.size
            lastSeq = seq
            val receiver = client ?: return@launch
            watchWithdrawals(source, receiver)
            queues.sent(queueGeneration)
            receiver.queueLoad(items.toTypedArray(), 0, repeatMode(), positionMs, null).setResultCallback { result ->
                if (generation == queueGeneration && feed === source && client === receiver && !result.status.isSuccess) {
                    pendingStart = null
                    _problem.value = "The TV couldn't load the queue"
                    if (replace) discardFilteredQueue(receiver)
                }
            }
        }
    }

    private fun onStatus() {
        val client = client ?: return
        val status = client.mediaStatus ?: return
        val current = status.getQueueItemById(status.currentItemId)
        val data = current?.customData
        val active = data?.optLong(KEY_GENERATION)
        if (!queues.observe(current != null, active)) {
            _nowPlaying.value = null
            topUpJob?.cancel()
            return
        }
        if (queues.invalid(active)) {
            stopDiscarded(client, active)
            return
        }
        val kept = current != null && retained != null && identity(current) == retained
        if (feed != null && data != null && active != generation && !kept) return
        if (pendingStart != null && data == null) return

        if (data != null) {
            if (_problem.value == SEEK_FAILED && _nowPlaying.value?.gifId != data.optString(KEY_GIF_ID)) {
                _problem.value = null
            }
            _nowPlaying.value = NowPlaying(
                data.optString(KEY_GIF_ID),
                status.playerState == MediaStatus.PLAYER_STATE_PAUSED,
            )
        }
        if (status.playerState == MediaStatus.PLAYER_STATE_PLAYING) failedInARow = 0
        val source = feed ?: return

        if (kept) {
            lastSeq = retainedSeq
            if (queues.takeRepeat(generation)) client.queueSetRepeatMode(repeatMode(), null)
        }
        if (data != null && active == generation) {
            if (retained != null && status.queueItems.none { identity(it) == retained }) retained = null
            pendingStart = null
            if (queues.takeRepeat(active)) client.queueSetRepeatMode(repeatMode(), null)
            lastSeq = data.optInt(KEY_SEQ)
            trimPlayed(client, status, lastSeq)
            if (!editingTail && CastQueuePlan.needsMore(lastSeq, nextSeq)) topUp(client, source)
        }

        if (status.playerState == MediaStatus.PLAYER_STATE_IDLE) onIdle(client, status, source, current)
    }

    /** The receiver stops on a broken clip or an empty queue; keep the show going. */
    private fun onIdle(
        client: RemoteMediaClient,
        status: MediaStatus,
        source: Feed,
        current: MediaQueueItem?,
    ) {
        val reason = status.idleReason
        if (reason != MediaStatus.IDLE_REASON_ERROR && reason != MediaStatus.IDLE_REASON_FINISHED) return
        val queueEnded = current == null
        val clipFailed = current != null && reason == MediaStatus.IDLE_REASON_ERROR
        if ((!queueEnded && !clipFailed) || handledIdleSeq == lastSeq) return

        // Status repeats while idle, so act once per clip.
        handledIdleSeq = lastSeq
        if (clipFailed) {
            Log.w(TAG, "Receiver failed clip $lastSeq")
            failedInARow++
            if (failedInARow >= MAX_FAILURES_IN_A_ROW) {
                // Something is wrong with every clip, so stop rather than race through the feed.
                feed = null
                _problem.value = "The TV couldn't play these videos"
                return
            }
        }
        if (queueEnded) startQueue(source, lastSeq + 1) else client.queueNext(null)
    }

    private fun topUp(client: RemoteMediaClient, source: Feed) {
        if (topUpJob?.isActive == true) return
        val queueGeneration = generation
        topUpJob = scope.launch {
            val from = nextSeq
            source.ensureLoaded(from + CastQueuePlan.BATCH_SIZE)
            val items = queueItems(source, from)
            if (items.isEmpty() || generation != queueGeneration) return@launch
            nextSeq = from + items.size
            client.queueInsertItems(items.toTypedArray(), MediaQueueItem.INVALID_ITEM_ID, null)
        }
    }

    private fun trimPlayed(client: RemoteMediaClient, status: MediaStatus, currentSeq: Int) {
        val queued = status.queueItems.filter { it.customData?.optLong(KEY_GENERATION) == generation }
        val stale = CastQueuePlan.staleSeqs(queued.map(::seqOf), currentSeq).toSet()
        val ids = queued.filter { seqOf(it) in stale }.map { it.itemId }.toMutableList()
        val previous = retained
        if (previous != null && CastQueuePlan.staleSeqs(listOf(retainedSeq), currentSeq).isNotEmpty()) {
            ids += previous.itemId
        }
        if (ids.isNotEmpty()) client.queueRemoveItems(ids.toIntArray(), null)
    }

    private fun queueItems(source: Feed, fromSeq: Int, paused: Boolean = false): List<MediaQueueItem> {
        val gifs = source.items.value
        val indices = CastQueuePlan.nextIndices(fromSeq, gifs.size, source.exhausted.value)
        return indices.mapIndexed { offset, index -> queueItem(gifs[index], fromSeq + offset, !paused || offset != 0) }
    }

    private fun queueItem(gif: Gif, seq: Int, autoplay: Boolean): MediaQueueItem {
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, gif.userName)
            if (gif.posterUrl.isNotEmpty()) addImage(WebImage(Uri.parse(relayed(gif.posterUrl))))
        }
        val info = MediaInfo.Builder(relayed(gif.hdUrl))
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType("video/mp4")
            .setMetadata(metadata)
            .build()
        val custom = JSONObject()
            .put(KEY_GIF_ID, gif.id)
            .put(KEY_SEQ, seq)
            .put(KEY_GENERATION, generation)
        return MediaQueueItem.Builder(info)
            .setAutoplay(autoplay)
            .setPreloadTime(PRELOAD_SECONDS)
            .setCustomData(custom)
            .build()
    }

    private fun relayed(url: String) = relay.relayUrl(url) ?: url

    /**
     * This phone's address on its local network, which is where the receiver has to reach it.
     * Wi-Fi itself comes first: with a VPN up the active network is the tunnel, whose address the
     * receiver can't reach, and a mobile network can hand out a local-looking address too.
     */
    @Suppress("DEPRECATION") // allNetworks: a one-off read, no callback to keep registered.
    private fun networkAddress(): InetAddress? {
        val network = context.getSystemService(ConnectivityManager::class.java)
        fun local(candidate: android.net.Network): Boolean {
            val caps = network.getNetworkCapabilities(candidate) ?: return false
            return !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
        val all = (listOfNotNull(network.activeNetwork) + network.allNetworks).distinct()
        return (all.filter(::local) + all.filterNot(::local)).asSequence()
            .mapNotNull { network.getLinkProperties(it) }

            .flatMap { links -> links.linkAddresses.map { it.address } }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
    }

    private fun seqOf(item: MediaQueueItem) = item.customData?.optInt(KEY_SEQ, -1) ?: -1

    private fun generationOf(item: MediaQueueItem) = item.customData?.optLong(KEY_GENERATION) ?: 0L

    private companion object {
        const val KEY_GIF_ID = "gifId"
        const val KEY_SEQ = "seq"
        const val SEEK_FAILED = "The TV couldn't seek. Try again."
        const val KEY_GENERATION = "generation"
        const val PRELOAD_SECONDS = 8.0
        const val MAX_FAILURES_IN_A_ROW = 3
        const val TAG = "RedcastCast"
    }
}

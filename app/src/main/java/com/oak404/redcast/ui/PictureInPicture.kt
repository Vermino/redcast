package com.oak404.redcast.ui

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.activity.compose.BackHandler
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon as ComposeIcon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.oak404.redcast.data.Gif
import androidx.media3.ui.R as PlayerIcons

/*
 * Picture in picture: leaving the app while a clip plays shrinks the player into a floating window
 * the shape of the clip, with buttons for play/pause and next. The activity stays started in the
 * window, so playback and autoscroll carry on as they do full screen, and closing the window stops
 * the activity, which stops them.
 */

/** What the player is doing, as far as its window is concerned. */
internal data class PipState(
    /** The setting. */
    val allowed: Boolean,
    val casting: Boolean,
    /** The update dialog is up, and may be about to open the installer over the player. */
    val updateOffered: Boolean,
    val clip: Gif?,
    val playing: Boolean,
    val hasNext: Boolean,
) {
    /**
     * Whether leaving now should shrink the player into a window. The app lock needs no say here:
     * a locked app has no player on screen, so nothing is offered at all.
     */
    val mayEnter: Boolean
        get() = allowed && !casting && !updateOffered && clip != null && playing
}

/**
 * The window's shape for a clip this size. Android takes nothing narrower or wider than about
 * 1:2.39, and a clip whose size isn't known is taken to be upright.
 */
internal fun windowShape(width: Int, height: Int): Rational = when {
    width <= 0 || height <= 0 -> Rational(9, 16)
    width * 100L > height * LONGEST_SIDE_PERCENT -> Rational(LONGEST_SIDE_PERCENT, 100)
    height * 100L > width * LONGEST_SIDE_PERCENT -> Rational(100, LONGEST_SIDE_PERCENT)
    else -> Rational(width, height)
}

/** Where a clip of [shape] sits when fitted into a screen this size, which the window grows out of. */
internal fun fittedBounds(width: Int, height: Int, shape: Rational): Rect {
    val w = minOf(width.toLong(), height.toLong() * shape.numerator / shape.denominator).toInt()
    val h = minOf(height.toLong(), width.toLong() * shape.denominator / shape.numerator).toInt()
    val left = (width - w) / 2
    val top = (height - h) / 2
    return Rect(left, top, left + w, top + h)
}

/** The activity's picture in picture: what the player offers it, and whether it is in the window. */
class PictureInPicture(private val activity: AppCompatActivity) {

    internal val supported =
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    var inWindow by mutableStateOf(false)
        private set

    /** What the player last offered; null with no player on screen. */
    internal var offered: PipState? = null
        private set
    private var params = PictureInPictureParams.Builder().build()

    init {
        activity.addOnPictureInPictureModeChangedListener { info ->
            inWindow = info.isInPictureInPictureMode
            // The Cast picker, say, would otherwise cover the clip.
            if (inWindow) {
                activity.supportFragmentManager.fragments.filterIsInstance<DialogFragment>()
                    .forEach { it.dismissAllowingStateLoss() }
            }
        }
        // Where the clip sits on screen is only right once the screen has been laid out again,
        // after the phone turns or the window opens back out.
        activity.window.decorView.addOnLayoutChangeListener { _, left, top, right, bottom, wasLeft, wasTop, wasRight, wasBottom ->
            val resized = right - left != wasRight - wasLeft || bottom - top != wasBottom - wasTop
            if (resized && !inWindow) offer(offered)
        }
        // From Android 12 the system shrinks the app itself, as the params ask it to.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) activity.addOnUserLeaveHintListener { enter() }
    }

    internal fun offer(state: PipState?) {
        offered = state
        if (!supported) return
        val builder = PictureInPictureParams.Builder().setActions(state?.let(::actions).orEmpty())
        state?.clip?.let { clip ->
            val shape = windowShape(clip.width, clip.height)
            builder.setAspectRatio(shape)
            val screen = activity.window.decorView
            if (!inWindow && screen.width > 0 && screen.height > 0) {
                builder.setSourceRectHint(fittedBounds(screen.width, screen.height, shape))
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAutoEnterEnabled(state?.mayEnter == true)
        params = builder.build()
        runCatching { activity.setPictureInPictureParams(params) }
        // A Cast session that starts while the window is up closes it.
        if (inWindow && state?.casting == true) activity.moveTaskToBack(true)
    }

    /** Shrinks into the window if the player is offering one; false if it stayed as it was. */
    fun enter(): Boolean {
        if (!supported || offered?.mayEnter != true) return false
        // Refused when picture in picture is switched off for Redcast in Android's settings.
        return runCatching { activity.enterPictureInPictureMode(params) }.getOrDefault(false)
    }

    private fun actions(state: PipState): List<RemoteAction> = listOf(
        action(
            if (state.playing) PlayerIcons.drawable.exo_styled_controls_pause else PlayerIcons.drawable.exo_styled_controls_play,
            if (state.playing) "Pause" else "Play",
            ACTION_PLAY_PAUSE,
        ),
        action(PlayerIcons.drawable.exo_styled_controls_next, "Next", ACTION_NEXT)
            .apply { isEnabled = state.hasNext },
    )

    private fun action(icon: Int, label: String, name: String): RemoteAction = RemoteAction(
        Icon.createWithResource(activity, icon),
        label,
        label,
        PendingIntent.getBroadcast(
            activity,
            0,
            Intent(name).setPackage(activity.packageName),
            PendingIntent.FLAG_IMMUTABLE,
        ),
    )

    internal companion object {
        const val ACTION_PLAY_PAUSE = "com.oak404.redcast.PIP_PLAY_PAUSE"
        const val ACTION_NEXT = "com.oak404.redcast.PIP_NEXT"
    }
}

val LocalPictureInPicture = staticCompositionLocalOf<PictureInPicture?> { null }

/**
 * The player's side of picture in picture: keeps the window's shape and buttons in step with the
 * clip, answers the buttons, and takes the back gesture while a clip plays. True while the player
 * is in the window, when only the clip should be drawn.
 */
@Composable
fun playerInWindow(
    viewModel: MainViewModel,
    clip: Gif?,
    playing: Boolean,
    hasNext: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
): Boolean {
    val pip = LocalPictureInPicture.current ?: return false
    val context = LocalContext.current
    val settings by viewModel.library.settings.collectAsStateWithLifecycle()
    val deviceName by viewModel.cast.deviceName.collectAsStateWithLifecycle()
    val state = PipState(
        allowed = settings.pictureInPicture,
        casting = deviceName != null,
        updateOffered = viewModel.update != null,
        clip = clip,
        playing = playing,
        hasNext = hasNext,
    )
    val playPause by rememberUpdatedState(onPlayPause)
    val next by rememberUpdatedState(onNext)

    DisposableEffect(pip) {
        val buttons = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    PictureInPicture.ACTION_PLAY_PAUSE -> playPause()
                    PictureInPicture.ACTION_NEXT -> next()
                }
            }
        }
        val wanted = IntentFilter().apply {
            addAction(PictureInPicture.ACTION_PLAY_PAUSE)
            addAction(PictureInPicture.ACTION_NEXT)
        }
        ContextCompat.registerReceiver(context, buttons, wanted, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            context.unregisterReceiver(buttons)
            pip.offer(null)
        }
    }
    LaunchedEffect(pip, state, pip.inWindow) { pip.offer(state) }

    // The back arrow on screen still goes back to the list, as does the gesture while paused.
    BackHandler(enabled = pip.supported && state.mayEnter && !pip.inWindow) {
        if (!pip.enter()) viewModel.back()
    }
    return pip.inWindow
}

/**
 * The window is the shape of the clip, which says nothing about how the phone is held. Inside
 * [content] the configuration stays as it was full screen, so matching clips to the screen doesn't
 * change the feed because the app shrank.
 */
@Composable
fun KeepScreenShape(content: @Composable () -> Unit) {
    val pip = LocalPictureInPicture.current
    val now = LocalConfiguration.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    // Resumed as well as full screen: Android can resize the window before saying it has one.
    val fullScreen = pip?.inWindow != true && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val last = remember { arrayOf(Configuration(now)) }
    if (fullScreen && last[0] != now) last[0] = Configuration(now)
    CompositionLocalProvider(LocalConfiguration provides if (fullScreen) now else last[0], content = content)
}

/** What a locked app shows in its window: no clip, and too small for words. */
@Composable
fun LockedWindow() {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        ComposeIcon(Icons.Default.Lock, contentDescription = "Redcast is locked", tint = Color.White)
    }
}

/** Android's widest window is 2.39:1, and its tallest the same turned on its side. */
private const val LONGEST_SIDE_PERCENT = 238

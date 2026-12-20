package com.oak404.redcast.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import com.oak404.redcast.RedcastApp
import com.oak404.redcast.data.AppTheme
import com.oak404.redcast.data.FeedLayout
import com.oak404.redcast.data.Settings
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/**
 * Draws the gallery in each layout, upright and on its side, to `build/screens/gallery`, so a
 * layout change can be looked at (and upright compared picture for picture) without a phone. Each
 * clip's thumbnail is a made-up picture of the clip's own shape: a numbered colour with a ring in
 * the middle and a frame at its edges, which shows how much of it a tile crops.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryShotsTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val fake = FakeRedgifs()
    private val pictures = Pictures()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val app get() = ApplicationProvider.getApplicationContext<RedcastApp>()
    private val out = File("build/screens/gallery").apply { mkdirs() }

    @Before
    fun launch() {
        fake.clips = List(60) { i ->
            val wide = i % 3 == 0
            FakeRedgifs.Clip(
                id = "clip$i",
                user = "u$i",
                tags = listOf("Asian"),
                created = FakeRedgifs.NOW - i,
                width = if (wide) 1920 else 1080,
                height = if (wide) 1080 else 1920,
                duration = 12.0,
            )
        }
        val http = OkHttpClient.Builder().addInterceptor(pictures).addInterceptor(fake).build()
        RedcastApp.httpForTests = http
        // Software bitmaps, which a screen capture can draw.
        Coil.setImageLoader(ImageLoader.Builder(app).okHttpClient(http).allowHardware(false).build())
        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
            .putBoolean("age_confirmed", true)
            .putBoolean("swipe_hint_seen", true)
            .putBoolean("sort_hint_seen", true)
            .putString("settings", Settings(checkForUpdates = false, theme = AppTheme.Dark).toJson().toString())
            .commit()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun close() {
        scenario.close()
        RedcastApp.httpForTests = null
        // The image loader is one per process; the next test gets its own again.
        Coil.reset()
    }

    @Test
    fun upright() = draw("portrait")

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-420dpi")
    fun onItsSide() = draw("landscape")

    private fun draw(name: String) {
        compose.onNodeWithText("Trending").performClick()
        FeedLayout.entries.forEach { layout ->
            app.library.updateSettings { it.copy(layout = layout) }
            shot("$name-${layout.name.lowercase()}")
        }
        // A creator's page, reached from a list card's caption, then the grid scrolled down.
        compose.onNodeWithText("u0 · 12s").performClick()
        app.library.updateSettings { it.copy(layout = FeedLayout.Grid) }
        shot("$name-creator")
        compose.onNodeWithContentDescription("Back").performClick()
        settle()
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp(durationMillis = 400) }
        shot("$name-grid-scrolled")
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown(durationMillis = 400) }
        compose.onNodeWithText("My Mix").performClick()
        shot("$name-my-mix")
        compose.onNodeWithText("Library").performClick()
        shot("$name-library")
        compose.onNodeWithText("Explore").performClick()
        shot("$name-explore")
        compose.onNodeWithContentDescription("Account").performClick()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Appearance").performClick()
        shot("$name-settings-appearance")
    }

    private fun shot(name: String) {
        settle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Runs the app until no more pictures are arriving, so every tile in view has one. */
    private fun settle() {
        var served = -1
        var quiet = 0
        val deadline = System.currentTimeMillis() + 20_000
        while (quiet < 25 && System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
            val now = pictures.served.get()
            quiet = if (now == served) quiet + 1 else 0
            served = now
        }
    }

    /** Answers thumbnail and poster requests; everything else goes on to the next interceptor. */
    private class Pictures : Interceptor {
        val served = AtomicInteger()

        override fun intercept(chain: Interceptor.Chain): Response {
            val url = chain.request().url
            val file = url.pathSegments.last()
            if (url.host != "media.redgifs.com" || !file.endsWith(".jpg")) return chain.proceed(chain.request())
            val number = file.removePrefix("clip").substringBefore('-').toInt()
            val wide = number % 3 == 0
            val bytes = picture(number, if (wide) 640 else 360, if (wide) 360 else 640)
            served.incrementAndGet()
            return Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(bytes.toResponseBody("image/png".toMediaType()))
                .build()
        }

        private fun picture(number: Int, width: Int, height: Int): ByteArray {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.HSVToColor(floatArrayOf(number * 47f % 360f, 0.55f, 0.65f)))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 10f
            }
            canvas.drawRect(10f, 10f, width - 10f, height - 10f, paint)
            canvas.drawCircle(width / 2f, height / 2f, 130f, paint)
            paint.style = Paint.Style.FILL
            paint.textSize = 120f
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("$number", width / 2f, height / 2f + 42f, paint)
            return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
    }
}

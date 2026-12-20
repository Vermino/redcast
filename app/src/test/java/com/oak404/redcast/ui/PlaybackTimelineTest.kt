package com.oak404.redcast.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp")
class PlaybackTimelineTest {
    @get:Rule
    val compose = createComposeRule()
    private val seeks = mutableListOf<Long>()
    private fun bar() = compose.onNodeWithContentDescription("Clip timeline")

    @Test
    fun previewsDuringADragAndSeeksOnceOnRelease() {
        compose.setContent { SeekBar(0, 90_000) { seeks.add(it) } }
        bar().performTouchInput { down(centerLeft); moveTo(center) }
        compose.onNodeWithText("0:45").assertIsDisplayed()
        compose.onNodeWithText("−0:45").assertIsDisplayed()
        assertEquals(emptyList<Long>(), seeks)
        bar().performTouchInput { up() }
        assertEquals(listOf(45_000L), seeks)
        bar().performTouchInput { click(Offset(width - 1f, centerY)) }
        assertEquals(89_999L, seeks.last())
    }

    @Test
    fun cancelAndClipChangeDiscardAnUnfinishedDrag() {
        val id = mutableStateOf("first")
        compose.setContent { key(id.value) { SeekBar(1_000, 30_000) { seeks.add(it) } } }
        bar().performTouchInput { down(center); cancel() }
        bar().performTouchInput { swipeUp() }
        bar().performTouchInput { down(center) }
        compose.runOnIdle { id.value = "second" }
        bar().performTouchInput { up() }
        assertEquals(emptyList<Long>(), seeks)
        compose.onNodeWithText("0:01").assertIsDisplayed()
    }

    @Test
    fun accessibilityAndKeyboardSeekOnlyWhenDurationIsKnown() {
        val duration = mutableStateOf(-1L)
        compose.setContent { SeekBar(5_000, duration.value) { seeks.add(it) } }
        bar().performTouchInput { click(center) }
        assertFalse(bar().fetchSemanticsNode().config.contains(SemanticsActions.SetProgress))
        compose.runOnIdle { duration.value = 20_000L }
        bar().performSemanticsAction(SemanticsActions.SetProgress) { it(.75f) }
        bar().performSemanticsAction(SemanticsActions.RequestFocus)
        bar().performKeyInput { repeat(3) { pressKey(Key.DirectionLeft) } }
        assertEquals(listOf(15_000L, 4_000L, 3_000L, 2_000L), seeks)
    }

    @Test
    fun rtlStartsOnTheRightAndLeftMovesForward() {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                SeekBar(5_000, 20_000) { seeks.add(it) }
            }
        }
        bar().performTouchInput { click(Offset(width - 1f, centerY)) }
        bar().performSemanticsAction(SemanticsActions.RequestFocus)
        bar().performKeyInput { pressKey(Key.DirectionLeft) }
        assertEquals(listOf(0L, 6_000L), seeks)
    }
}

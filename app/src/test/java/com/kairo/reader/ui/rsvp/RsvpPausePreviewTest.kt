package com.kairo.reader.ui.rsvp

import org.junit.Assert.assertEquals
import org.junit.Test

class RsvpPausePreviewTest {
    @Test
    fun pausePreviewOnlyShowsForPausedControls() {
        assertEquals(
            true,
            shouldShowPausePreview(
                isPlaying = false,
                showControls = true,
                showQuickSettings = false,
                isExiting = false,
            ),
        )
        assertEquals(
            false,
            shouldShowPausePreview(
                isPlaying = true,
                showControls = true,
                showQuickSettings = false,
                isExiting = false,
            ),
        )
        assertEquals(
            false,
            shouldShowPausePreview(
                isPlaying = false,
                showControls = false,
                showQuickSettings = false,
                isExiting = false,
            ),
        )
        assertEquals(
            false,
            shouldShowPausePreview(
                isPlaying = false,
                showControls = true,
                showQuickSettings = true,
                isExiting = false,
            ),
        )
        assertEquals(
            false,
            shouldShowPausePreview(
                isPlaying = false,
                showControls = true,
                showQuickSettings = false,
                isExiting = true,
            ),
        )
    }

    @Test
    fun largeWordEndsAboveTheMeasuredPanel() {
        assertEquals(238, resolveFocusTop(viewport = 800, controls = 424, word = 120, bias = 0.25f, clearance = 18))
    }

    @Test
    fun pausingDoesNotMoveAWordAlreadyClearOfTheControls() {
        val playing = resolveFocusTop(viewport = 800, controls = 0, word = 96, bias = -0.3f, clearance = 18)
        assertEquals(246, playing)
        assertEquals(playing, resolveFocusTop(viewport = 800, controls = 424, word = 96, bias = -0.3f, clearance = 18))
    }

    @Test
    fun shortLandscapeNeverMovesTheWordPastTheTop() {
        assertEquals(0, resolveFocusTop(viewport = 320, controls = 244, word = 84, bias = -0.15f, clearance = 18))
    }

    @Test
    fun lowerPositionMovesOnlyEnoughToClearTheControls() {
        val top = resolveFocusTop(viewport = 800, controls = 424, word = 96, bias = 0.25f, clearance = 18)
        assertEquals(800 - 424 - 18, top + 96)
    }
}

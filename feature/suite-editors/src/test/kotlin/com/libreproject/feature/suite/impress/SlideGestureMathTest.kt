package com.libreproject.feature.suite.impress

import android.view.KeyEvent
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.feature.suite.inspectorDecksFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlideGestureMathTest {

    @Test
    fun stageGestureStep_swipesAndTapsLikeAClicker() {
        // Swipe left -> next, swipe right -> previous.
        assertEquals(1, SlideGestureMath.stageGestureStep(true, -200f, 10f, 100f, 1000, 96f))
        assertEquals(-1, SlideGestureMath.stageGestureStep(true, 200f, -10f, 900f, 1000, 96f))
        // Too short, or mostly vertical: no step.
        assertEquals(0, SlideGestureMath.stageGestureStep(true, -50f, 0f, 500f, 1000, 96f))
        assertEquals(0, SlideGestureMath.stageGestureStep(true, -120f, 400f, 500f, 1000, 96f))
        // Taps: left third goes back, the rest forward.
        assertEquals(-1, SlideGestureMath.stageGestureStep(false, 0f, 0f, 200f, 1000, 96f))
        assertEquals(1, SlideGestureMath.stageGestureStep(false, 0f, 0f, 600f, 1000, 96f))
    }

    @Test
    fun steppedIndex_staysInsideTheDeck() {
        assertEquals(0, SlideGestureMath.steppedIndex(0, -1, 4))
        assertEquals(4, SlideGestureMath.steppedIndex(4, 1, 4))
        assertEquals(3, SlideGestureMath.steppedIndex(2, 1, 4))
        assertEquals(0, SlideGestureMath.steppedIndex(0, 1, -1))
    }

    @Test
    fun reorderTarget_picksTheItemNearestTheDraggedCentre() {
        // Three 100px items with 10px gaps.
        val spans = listOf(Triple(0, 0f, 100f), Triple(1, 110f, 210f), Triple(2, 220f, 320f))
        assertEquals(0, SlideGestureMath.reorderTarget(0, 50f, spans))
        assertEquals(2, SlideGestureMath.reorderTarget(0, 50f + 230f, spans))
        // In a gap: the closer centre wins.
        assertEquals(1, SlideGestureMath.reorderTarget(2, 212f, spans))
        // Dragged past the ends.
        assertEquals(0, SlideGestureMath.reorderTarget(2, -400f, spans))
        assertEquals(2, SlideGestureMath.reorderTarget(0, 2000f, spans))
        assertEquals(5, SlideGestureMath.reorderTarget(5, 10f, emptyList()))
    }

    @Test
    fun edgeScrollStep_scrollsOnlyWhileTheDraggedSlideCrossesAnEdge() {
        assertEquals(0f, SlideGestureMath.edgeScrollStep(0f, 100f, 500f, 12f), 0f)
        assertEquals(0f, SlideGestureMath.edgeScrollStep(400f, 500f, 500f, 12f), 0f)
        // Half over the edge: half speed; far beyond it: never faster than the limit.
        assertEquals(6f, SlideGestureMath.edgeScrollStep(450f, 550f, 500f, 12f), 0.01f)
        assertEquals(-6f, SlideGestureMath.edgeScrollStep(-50f, 50f, 500f, 12f), 0.01f)
        assertEquals(12f, SlideGestureMath.edgeScrollStep(900f, 1000f, 500f, 12f), 0f)
        assertEquals(-12f, SlideGestureMath.edgeScrollStep(-900f, -800f, 500f, 12f), 0f)
    }

    @Test
    fun stackedStageHeight_leavesRoomForTheConsole() {
        // Upright phone: the slide is as wide as the screen.
        assertEquals(202.5f, SlideGestureMath.stackedStageHeight(360f, 600f, 16f / 9f), 0.1f)
        // Keyboard open, or a square slide: the console keeps its share.
        assertEquals(137.5f, SlideGestureMath.stackedStageHeight(360f, 250f, 16f / 9f), 0.1f)
        assertEquals(330f, SlideGestureMath.stackedStageHeight(360f, 600f, 1f), 0.1f)
    }

    @Test
    fun deletableSlideCount_alwaysLeavesOneSlide() {
        assertEquals(2, deletableSlideCount(selected = 2, total = 5))
        assertEquals(4, deletableSlideCount(selected = 5, total = 5))
        assertEquals(0, deletableSlideCount(selected = 1, total = 1))
    }

    @Test
    fun slideImages_renderAgainOnlyForALargerScreen() {
        assertTrue(SlideImages.needsRender(renderedWidthPx = null, wantedWidthPx = 800))
        assertTrue(SlideImages.needsRender(renderedWidthPx = 800, wantedWidthPx = 1920))
        // Keyboard opened: the picture on show is still good enough.
        assertFalse(SlideImages.needsRender(renderedWidthPx = 800, wantedWidthPx = 500))
        assertFalse(SlideImages.needsRender(renderedWidthPx = null, wantedWidthPx = 0))
    }

    @Test
    fun audienceDisplay_isNeitherTheAppsOwnNorOneThePresenterClosed() {
        assertEquals(2, ExternalSlideOutput.audienceDisplayId(listOf(2, 3), ownDisplayId = 0, closedByUserDisplayId = null))
        // DeX: the presenter console itself is on the monitor.
        assertNull(ExternalSlideOutput.audienceDisplayId(listOf(2), ownDisplayId = 2, closedByUserDisplayId = null))
        assertEquals(3, ExternalSlideOutput.audienceDisplayId(listOf(2, 3), ownDisplayId = 2, closedByUserDisplayId = null))
        assertNull(ExternalSlideOutput.audienceDisplayId(listOf(2), ownDisplayId = 0, closedByUserDisplayId = 2))
        assertNull(ExternalSlideOutput.audienceDisplayId(emptyList(), ownDisplayId = 0, closedByUserDisplayId = null))
    }

    @Test
    fun thumbnails_areRenderedForTheCardWithinLimits() {
        assertEquals(0, SlideThumbnailCache.renderWidthPx(0))
        assertEquals(240, SlideThumbnailCache.renderWidthPx(100))
        assertEquals(480, SlideThumbnailCache.renderWidthPx(401))
        assertEquals(480, SlideThumbnailCache.renderWidthPx(480))
        assertEquals(640, SlideThumbnailCache.renderWidthPx(1400))
    }

    @Test
    fun annotationScale_keepsInkAsWideOnTheExternalDisplayAsOnTheStage() {
        // A 3dp line on a 360dp wide stage covers 1/120 of the slide, whatever the display.
        assertEquals(16f, 3f * annotationPxPerDp(1920f, 360f), 0.01f)
        assertEquals(32f, 3f * annotationPxPerDp(3840f, 360f), 0.01f)
        assertEquals(3f, annotationPxPerDp(1920f, 0f), 0.01f)
    }

    @Test
    fun externalDisplayLetterbox_mapsLaserAndInkInsideCenteredSlideRect() {
        // 4:3 slide projected onto 16:9 display (1920x1080) -> pillarboxed to 1440x1080 centered at x=240..1680
        val pillarboxed = computeLetterboxedSlideBounds(1920f, 1080f, 4f / 3f)
        assertEquals(240f, pillarboxed.left, 0.5f)
        assertEquals(0f, pillarboxed.top, 0.5f)
        assertEquals(1680f, pillarboxed.right, 0.5f)
        assertEquals(1080f, pillarboxed.bottom, 0.5f)

        val (p0x, p0y) = mapNormalizedPointToSlideBounds(0f, 0f, pillarboxed)
        assertEquals(240f, p0x, 0.5f)
        assertEquals(0f, p0y, 0.5f)
        val (pMidX, pMidY) = mapNormalizedPointToSlideBounds(0.5f, 0.5f, pillarboxed)
        assertEquals(960f, pMidX, 0.5f)
        assertEquals(540f, pMidY, 0.5f)
        val (p1x, p1y) = mapNormalizedPointToSlideBounds(1f, 1f, pillarboxed)
        assertEquals(1680f, p1x, 0.5f)
        assertEquals(1080f, p1y, 0.5f)

        // 16:9 slide projected onto 4:3 display (1600x1200) -> letterboxed to 1600x900 centered at y=150..1050
        val letterboxed = computeLetterboxedSlideBounds(1600f, 1200f, 16f / 9f)
        assertEquals(0f, letterboxed.left, 0.5f)
        assertEquals(150f, letterboxed.top, 0.5f)
        assertEquals(1600f, letterboxed.right, 0.5f)
        assertEquals(1050f, letterboxed.bottom, 0.5f)
        val (l0x, l0y) = mapNormalizedPointToSlideBounds(0f, 0f, letterboxed)
        assertEquals(0f, l0x, 0.5f)
        assertEquals(150f, l0y, 0.5f)
    }

    @Test
    fun inspectorTabs_areOnlyThoseWithSomethingInThem() {
        assertEquals(InspectorDeckType.entries, inspectorDecksFor(DocumentFamily.WRITER))
        assertEquals(
            InspectorDeckType.entries - InspectorDeckType.TRACK_CHANGES,
            inspectorDecksFor(DocumentFamily.CALC),
        )
        listOf(DocumentFamily.IMPRESS, DocumentFamily.DRAW).forEach { family ->
            assertEquals(
                InspectorDeckType.entries - setOf(InspectorDeckType.TRACK_CHANGES, InspectorDeckType.STYLES),
                inspectorDecksFor(family),
            )
        }
    }

    @Test
    fun remoteKeyAction_handlesBluetoothClickerKeysAndRespectsSpeakerNotesFocus() {
        // Dedicated clicker & volume keys work even while speaker notes are focused
        assertEquals(SlideshowRemoteAction.NEXT_SLIDE, SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_PAGE_DOWN, true))
        assertEquals(SlideshowRemoteAction.PREVIOUS_SLIDE, SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_PAGE_UP, true))
        assertEquals(SlideshowRemoteAction.NEXT_SLIDE, SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_VOLUME_DOWN, true))
        assertEquals(SlideshowRemoteAction.PREVIOUS_SLIDE, SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_VOLUME_UP, true))
        assertEquals(SlideshowRemoteAction.EXIT_SLIDESHOW, SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_ESCAPE, true))

        // Keyboard/D-pad keys navigate slides when notes are unfocused
        assertEquals(SlideshowRemoteAction.NEXT_SLIDE, SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_DPAD_RIGHT, false))
        assertEquals(SlideshowRemoteAction.NEXT_SLIDE, SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_SPACE, false))
        assertEquals(SlideshowRemoteAction.NEXT_SLIDE, SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_ENTER, false))
        assertEquals(SlideshowRemoteAction.PREVIOUS_SLIDE, SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_DPAD_LEFT, false))
        assertEquals(SlideshowRemoteAction.PREVIOUS_SLIDE, SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_DEL, false))

        assertEquals(SlideshowRemoteAction.TOGGLE_COVER, SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_PERIOD, false))
        assertEquals(SlideshowRemoteAction.TOGGLE_COVER, SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_B, false))

        // Typing keys are yielded back to the speaker notes field while focused
        assertNull(SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_B, true))
        assertNull(SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_SPACE, true))
        assertNull(SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_ENTER, true))
        assertNull(SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_DPAD_RIGHT, true))
        assertNull(SlideGestureMath.remoteKeyAction(KeyEvent.KEYCODE_DEL, true))
    }
}

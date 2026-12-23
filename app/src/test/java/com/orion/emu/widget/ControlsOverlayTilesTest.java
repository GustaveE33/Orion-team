package com.orion.emu.widget;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ControlsOverlayTilesTest {
    @Test
    public void noControlsMeansNoTiles() {
        assertEquals(0, ControlsOverlay.tiles(new int[0], 2400, 1080).length);
    }

    @Test
    public void aBoxBecomesAPositionAndASize() {
        assertArrayEquals(new int[] { 100, 200, 300, 150 }, ControlsOverlay.tiles(new int[] { 100, 200, 400, 350 }, 2400, 1080));
    }

    @Test
    public void boxesAreClippedToThePictureAndEmptyOnesGo() {
        assertArrayEquals(new int[] { 0, 0, 50, 40 }, ControlsOverlay.tiles(new int[] { -30, -20, 50, 40, 3000, 10, 3100, 90, 10, 10, 10, 90 }, 2400, 1080));
    }

    @Test
    public void overlappingBoxesJoinIntoOne() {
        // three boxes in a chain: the first meets the second, the second meets the third
        int[] t = ControlsOverlay.tiles(new int[] { 0, 0, 100, 100, 90, 90, 200, 200, 190, 0, 300, 95 }, 2400, 1080);
        assertArrayEquals(new int[] { 0, 0, 300, 200 }, t);
    }

    @Test
    public void farApartBoxesStayApartInAFixedOrder() {
        int[] a = ControlsOverlay.tiles(new int[] { 2000, 800, 2200, 1000, 100, 700, 300, 900 }, 2400, 1080);
        int[] b = ControlsOverlay.tiles(new int[] { 100, 700, 300, 900, 2000, 800, 2200, 1000 }, 2400, 1080);
        assertArrayEquals(new int[] { 100, 700, 200, 200, 2000, 800, 200, 200 }, a);
        assertArrayEquals(a, b);
    }

    @Test
    public void movingRedrawsAreThrottledButUrgentFeedbackIsNot() {
        assertTrue(ControlsOverlay.shouldThrottle(20, false));
        assertFalse(ControlsOverlay.shouldThrottle(20, true));
        assertFalse(ControlsOverlay.shouldThrottle(33, false));
    }
}

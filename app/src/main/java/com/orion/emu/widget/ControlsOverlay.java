package com.orion.emu.widget;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.os.SystemClock;

/**
 * The picture of the touch controls, drawn by the CPU into a bitmap that the renderer shows over the game in its own pass.
 *
 * Drawn as a layer of the window, or into a surface of their own over the game, the controls cost the game a quarter
 * of its speed on a Mali as soon as they moved: every change of such a layer makes the compositor take a frame of its
 * own from the same GPU. Here there is no layer: only the rows that changed go to the renderer, which has the whole
 * picture as a texture and lays it on the frame it is drawing anyway.
 *
 * Nor is the whole display covered: the renderer blends only the places where a control is, each as a small texture of
 * its own ({@link #tiles}), so a frame pays for a few hundred pixels per control and nothing where there is none.
 *
 * {@link InputControlsView} still takes the touches and decides what is shown; it asks for the redraw here, and this
 * draws moving controls at most thirty times a second, while press/release feedback stays prompt, and only the part
 * that changed.
 */
public class ControlsOverlay {
    private static final long URGENT_INTERVAL_MS = 15;
    private static final long MOTION_INTERVAL_MS = 33;
    /** A game that is not drawing takes no frame to carry the change: the renderer is asked for one after this. */
    private static final long NUDGE_MS = 50;

    private final InputControlsView controls;
    private final XServerView game;
    private final Rect dirty = new Rect();
    private final Runnable drawNow = this::drawNow;
    private final Runnable nudge;
    private Bitmap bitmap;
    private Canvas canvas;
    private int[] cachedPlaces;
    private int[] cachedTiles;
    private int cachedWidth = -1, cachedHeight = -1;
    private boolean hasDirty, dirtyAll = true, scheduled, shown, urgentUpdatePending;
    private long lastDraw;

    public ControlsOverlay(InputControlsView controls, XServerView game) {
        this.controls = controls;
        this.game = game;
        this.nudge = game::nativeNudgeControls;
    }

    /**
     * The places to show, as x, y, width, height for each: the controls' boxes clipped to the picture, and those that
     * overlap or touch joined, so that a pad of buttons is one tile and nothing is drawn twice.
     */
    static int[] tiles(int[] boxes, int width, int height) {
        int count = boxes.length / 4;
        int[] r = new int[count * 4];
        int n = 0;
        for (int i = 0; i < count; i++) {
            int left = Math.max(0, boxes[i * 4]), top = Math.max(0, boxes[i * 4 + 1]);
            int right = Math.min(width, boxes[i * 4 + 2]), bottom = Math.min(height, boxes[i * 4 + 3]);
            if (right <= left || bottom <= top) continue;
            r[n++] = left; r[n++] = top; r[n++] = right; r[n++] = bottom;
        }
        boolean joined = true;
        while (joined) {
            joined = false;
            for (int i = 0; i < n; i += 4) {
                for (int j = i + 4; j < n; j += 4) {
                    if (r[j] > r[i + 2] || r[j + 2] < r[i] || r[j + 1] > r[i + 3] || r[j + 3] < r[i + 1]) continue;
                    r[i] = Math.min(r[i], r[j]); r[i + 1] = Math.min(r[i + 1], r[j + 1]);
                    r[i + 2] = Math.max(r[i + 2], r[j + 2]); r[i + 3] = Math.max(r[i + 3], r[j + 3]);
                    System.arraycopy(r, n - 4, r, j, 4);
                    n -= 4;
                    j -= 4;
                    joined = true;
                }
            }
        }
        // to x, y, width, height, in a steady order so that the same layout is the same list
        int[][] sorted = new int[n / 4][];
        for (int i = 0; i < n; i += 4) sorted[i / 4] = new int[] { r[i], r[i + 1], r[i + 2] - r[i], r[i + 3] - r[i + 1] };
        java.util.Arrays.sort(sorted, (a, b) -> a[1] != b[1] ? Integer.compare(a[1], b[1]) : Integer.compare(a[0], b[0]));
        int[] out = new int[n];
        for (int i = 0; i < sorted.length; i++) System.arraycopy(sorted[i], 0, out, i * 4, 4);
        return out;
    }

    /** Whether there is a size to draw for; until there is, the controls draw themselves as a layer of the window. */
    public boolean isReady() {
        return controls.getWidth() > 0 && controls.getHeight() > 0;
    }

    /** Shows the controls, or takes them away (hidden, suppressed or being edited, when the view draws them itself). */
    public void setShown(boolean on) {
        synchronized (this) {
            if (shown == on) return;
            shown = on;
            if (on) dirtyAll = true;
        }
        game.nativeShowControls(on);
        if (on) request(null);
    }

    /** Positions the moving stick thumb for the renderer, outside the bitmap uploaded for the controls. */
    public void setStickThumb(float x, float y, float radius, float alpha, boolean visible) {
        game.nativeSetControlsThumb(x, y, radius, alpha, visible);
    }

    /** Redraw this much at the next display frame; no area means all of it. */
    public void request(Rect area) {
        request(area, true);
    }

    /** Redraw moving controls less often; gameplay input is handled separately and remains immediate. */
    public void requestMotion(Rect area) {
        request(area, false);
    }

    private void request(Rect area, boolean urgent) {
        synchronized (this) {
            if (area == null) dirtyAll = true;
            else if (!dirtyAll) {
                if (hasDirty) dirty.union(area);
                else dirty.set(area);
                hasDirty = true;
            }
            if (urgent) urgentUpdatePending = true;
            if (scheduled) return;
            scheduled = true;
        }
        controls.postOnAnimation(drawNow);
    }

    static boolean shouldThrottle(long elapsedMillis, boolean urgent) {
        return elapsedMillis < (urgent ? URGENT_INTERVAL_MS : MOTION_INTERVAL_MS);
    }

    /** The view is going away: the renderer lets go of the bitmap. */
    public void release() {
        controls.removeCallbacks(drawNow);
        controls.removeCallbacks(nudge);
        synchronized (this) {
            shown = false;
            scheduled = false;
            dirtyAll = true;
            hasDirty = false;
            urgentUpdatePending = false;
            cachedPlaces = null;
            cachedTiles = null;
            cachedWidth = cachedHeight = -1;
        }
        game.nativeShowControls(false);
        game.nativeSetControlsBitmap(null);
        bitmap = null;
        canvas = null;
    }

    private void drawNow() {
        final int width = controls.getWidth(), height = controls.getHeight();
        Rect area;
        synchronized (this) {
            if (!shown || width <= 0 || height <= 0) {
                scheduled = false;
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (shouldThrottle(now - lastDraw, urgentUpdatePending)) {
                // too soon after the last one: keep what has changed and draw it at the next display frame
                controls.postOnAnimation(drawNow);
                return;
            }
            lastDraw = now;
            scheduled = false;
            area = dirtyAll || !hasDirty ? null : new Rect(dirty);
            dirtyAll = false;
            hasDirty = false;
            urgentUpdatePending = false;
        }
        if (bitmap == null || bitmap.getWidth() != width || bitmap.getHeight() != height) {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            canvas = new Canvas(bitmap);
            game.nativeSetControlsBitmap(bitmap);
            area = null;
        }
        canvas.save();
        if (area != null) canvas.clipRect(area);
        canvas.drawColor(0, PorterDuff.Mode.CLEAR);
        controls.drawControls(canvas);
        canvas.restore();
        int[] places = controls.overlayPlaces();
        if (places != cachedPlaces || width != cachedWidth || height != cachedHeight) {
            cachedPlaces = places;
            cachedTiles = tiles(places, width, height);
            cachedWidth = width;
            cachedHeight = height;
        }
        game.nativeUpdateControls(
            cachedTiles,
            area == null ? 0 : Math.max(0, area.left), area == null ? 0 : Math.max(0, area.top),
            area == null ? width : Math.min(width, area.right), area == null ? height : Math.min(height, area.bottom));
        controls.removeCallbacks(nudge);
        controls.postDelayed(nudge, NUDGE_MS);
    }
}

package com.orion.emu.inputcontrols;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.RectF;

import androidx.core.graphics.ColorUtils;

import com.orion.emu.core.CubicBezierInterpolator;
import com.orion.emu.math.Mathf;
import com.orion.emu.widget.InputControlsView;
import com.orion.emu.widget.TouchpadView;
import com.orion.emu.winhandler.MouseEventFlags;
import com.orion.emu.xserver.XServer;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;

public class ControlElement {
    public static final float STICK_DEAD_ZONE = 0.15f;
    public static final float DPAD_DEAD_ZONE = 0.3f;
    public static final float STICK_SENSITIVITY = 2.0f;
    public static final float TRACKPAD_MIN_SPEED = 0.8f;
    public static final float TRACKPAD_MAX_SPEED = 20.0f;
    public static final byte TRACKPAD_ACCELERATION_THRESHOLD = 4;
    public static final short BUTTON_MIN_TIME_TO_KEEP_PRESSED = 300;
    public enum Type {
        BUTTON, D_PAD, RANGE_BUTTON, STICK, TRACKPAD;

        public static String[] names() {
            Type[] types = values();
            String[] names = new String[types.length];
            for (int i = 0; i < types.length; i++) names[i] = types[i].name().replace("_", "-");
            return names;
        }
    }
    public enum Shape {
        CIRCLE, RECT, ROUND_RECT, SQUARE;

        public static String[] names() {
            Shape[] shapes = values();
            String[] names = new String[shapes.length];
            for (int i = 0; i < shapes.length; i++) names[i] = shapes[i].name().replace("_", " ");
            return names;
        }
    }
    public enum Range {
        FROM_A_TO_Z(26), FROM_0_TO_9(10), FROM_F1_TO_F12(12), FROM_NP0_TO_NP9(10);
        public final byte max;

        Range(int max) {
            this.max = (byte)max;
        }

        public static String[] names() {
            Range[] ranges = values();
            String[] names = new String[ranges.length];
            for (int i = 0; i < ranges.length; i++) names[i] = ranges[i].name().replace("_", " ");
            return names;
        }
    }
    private final InputControlsView inputControlsView;
    private Type type = Type.BUTTON;
    private Shape shape = Shape.CIRCLE;
    private Binding[] bindings = {Binding.NONE, Binding.NONE, Binding.NONE, Binding.NONE};
    private float scale = 1.0f;
    // Dynamic joysticks: a stick centres under the first touch and returns to its home spot on release
    private boolean dynamicActive;
    private float anchorX, anchorY; // where the finger came down on a floating stick
    private short homeX, homeY;
    private short x;
    private short y;
    private boolean selected = false;
    private boolean toggleSwitch = false;
    private int currentPointerId = -1;
    private final Rect boundingBox = new Rect();
    private boolean[] states = new boolean[4];
    private boolean boundingBoxNeedsUpdate = true;
    private String text = "";
    private byte iconId;
    private Range range;
    private byte orientation;
    private PointF currentPosition;
    /** Where the thumb was last asked to be drawn, so that a move redraws only what it left and what it covers. */
    private Rect lastThumb;
    private RangeScroller scroller;
    private CubicBezierInterpolator interpolator;
    private Object touchTime;

    public ControlElement(InputControlsView inputControlsView) {
        this.inputControlsView = inputControlsView;
    }

    private void reset() {
        setBinding(Binding.NONE);
        scroller = null;

        if (type == Type.STICK) {
            bindings[0] = Binding.KEY_W;
            bindings[1] = Binding.KEY_D;
            bindings[2] = Binding.KEY_S;
            bindings[3] = Binding.KEY_A;
        }
        else if(type == Type.D_PAD){
            bindings[0] = Binding.GAMEPAD_DPAD_UP;
            bindings[1] = Binding.GAMEPAD_DPAD_RIGHT;
            bindings[2] = Binding.GAMEPAD_DPAD_DOWN;
            bindings[3] = Binding.GAMEPAD_DPAD_LEFT;
        }
        else if (type == Type.TRACKPAD) {
            bindings[0] = Binding.GAMEPAD_RIGHT_THUMB_UP;
            bindings[1] = Binding.GAMEPAD_RIGHT_THUMB_RIGHT;
            bindings[2] = Binding.GAMEPAD_RIGHT_THUMB_DOWN;
            bindings[3] = Binding.GAMEPAD_RIGHT_THUMB_LEFT;
        }
        else if (type == Type.RANGE_BUTTON) {
            scroller = new RangeScroller(inputControlsView, this);
        }

        text = "";
        iconId = 0;
        range = null;
        boundingBoxNeedsUpdate = true;
    }

    public Type getType() {
        return type;
    }

    public void setType(Type type) {
        this.type = type;
        reset();
    }

    public int getBindingCount() {
        return bindings.length;
    }

    public void setBindingCount(int bindingCount) {
        bindings = new Binding[bindingCount];
        setBinding(Binding.NONE);
        states = new boolean[bindingCount];
        boundingBoxNeedsUpdate = true;
    }

    public Shape getShape() {
        return shape;
    }

    public void setShape(Shape shape) {
        this.shape = shape;
        boundingBoxNeedsUpdate = true;
    }

    public Range getRange() {
        return range != null ? range : Range.FROM_A_TO_Z;
    }

    public void setRange(Range range) {
        this.range = range;
    }

    public byte getOrientation() {
        return orientation;
    }

    public void setOrientation(byte orientation) {
        this.orientation = orientation;
        boundingBoxNeedsUpdate = true;
    }

    public boolean isToggleSwitch() {
        return toggleSwitch;
    }

    public void setToggleSwitch(boolean toggleSwitch) {
        this.toggleSwitch = toggleSwitch;
    }

    public Binding getBindingAt(int index) {
        return index < bindings.length ? bindings[index] : Binding.NONE;
    }

    public void setBindingAt(int index, Binding binding) {
        if (index >= bindings.length) {
            int oldLength = bindings.length;
            bindings = Arrays.copyOf(bindings, index+1);
            Arrays.fill(bindings, oldLength-1, bindings.length, Binding.NONE);
            states = new boolean[bindings.length];
            boundingBoxNeedsUpdate = true;
        }
        bindings[index] = binding;
    }

    public void setBinding(Binding binding) {
        Arrays.fill(bindings, binding);
    }

    public float getScale() {
        return scale;
    }

    public void setScale(float scale) {
        this.scale = scale;
        boundingBoxNeedsUpdate = true;
    }

    public short getX() {
        return x;
    }

    public void setX(int x) {
        this.x = (short)x;
        boundingBoxNeedsUpdate = true;
        forgetThumb();
    }

    public short getY() {
        return y;
    }

    public void setY(int y) {
        this.y = (short)y;
        boundingBoxNeedsUpdate = true;
        forgetThumb();
    }

    /** A stick thumb that nobody is holding follows its control, so a move, mirror or undo cannot leave it behind. */
    private void forgetThumb() {
        if (currentPointerId != -1) return;
        currentPosition = null;
        lastThumb = null;
    }

    public boolean isSelected() {
        return selected;
    }

    public void setSelected(boolean selected) {
        this.selected = selected;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text != null ? text : "";
    }

    public byte getIconId() {
        return iconId;
    }

    public void setIconId(int iconId) {
        this.iconId = (byte)iconId;
    }

    /** Another control just like this one, for the editor to place beside it. */
    public ControlElement duplicate() {
        ControlElement copy = new ControlElement(inputControlsView);
        copy.setType(type);
        copy.setShape(shape);
        copy.setRange(range);
        copy.setBindingCount(bindings.length);
        for (int i = 0; i < bindings.length; i++) copy.setBindingAt(i, bindings[i]);
        copy.setOrientation(orientation);
        copy.setToggleSwitch(toggleSwitch);
        copy.setScale(scale);
        copy.setText(text);
        copy.setIconId(iconId);
        copy.setX(x);
        copy.setY(y);
        return copy;
    }

    /**
     * For a stick being dragged: the area to redraw now, the thumb's last place and its new one. Null when the whole control
     * is to be redrawn (the first move, or not a stick); an empty area when the thumb has not moved.
     */
    public Rect thumbMoved() {
        if (type != Type.STICK || currentPointerId == -1 || currentPosition == null) {
            lastThumb = null;
            return null;
        }
        float r = getBoundingBox().height() * 0.21f + 3;
        Rect now = new Rect((int) Math.floor(currentPosition.x - r), (int) Math.floor(currentPosition.y - r), (int) Math.ceil(currentPosition.x + r), (int) Math.ceil(currentPosition.y + r));
        if (lastThumb == null) {
            lastThumb = now;
            return null;
        }
        if (now.equals(lastThumb)) return new Rect();
        Rect area = new Rect(lastThumb);
        area.union(now);
        lastThumb = now;
        return area;
    }

    public Rect getBoundingBox() {
        if (boundingBoxNeedsUpdate) computeBoundingBox();
        return boundingBox;
    }

    private Rect computeBoundingBox() {
        int snappingSize = inputControlsView.getSnappingSize();
        int halfWidth = 0;
        int halfHeight = 0;

        switch (type) {
            case BUTTON:
                switch (shape) {
                    case RECT:
                    case ROUND_RECT:
                        halfWidth = snappingSize * 4;
                        halfHeight = snappingSize * 2;
                        break;
                    case SQUARE:
                        halfWidth = (int)(snappingSize * 2.5f);
                        halfHeight = (int)(snappingSize * 2.5f);
                        break;
                    case CIRCLE:
                        halfWidth = snappingSize * 3;
                        halfHeight = snappingSize * 3;
                        break;
                }
                break;
            case D_PAD: {
                halfWidth = snappingSize * 7;
                halfHeight = snappingSize * 7;
                break;
            }
            case TRACKPAD:
            case STICK: {
                halfWidth = snappingSize * 6;
                halfHeight = snappingSize * 6;
                break;
            }
            case RANGE_BUTTON: {
                halfWidth = snappingSize * ((bindings.length * 4) / 2);
                halfHeight = snappingSize * 2;

                if (orientation == 1) {
                    int tmp = halfWidth;
                    halfWidth = halfHeight;
                    halfHeight = tmp;
                }
                break;
            }
        }

        halfWidth *= scale;
        halfHeight *= scale;
        boundingBox.set(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight);
        boundingBoxNeedsUpdate = false;
        return boundingBox;
    }



    // The label only changes with the text or the first binding, so it is built once, not on every frame
    private String dtCache, dtUpper, dtSrcText;
    private Binding dtSrcBinding;

    private String getDisplayText() {
        Binding b = getBindingAt(0);
        if (dtCache == null || dtSrcText != text || dtSrcBinding != b) {
            dtSrcText = text;
            dtSrcBinding = b;
            dtCache = computeDisplayText();
            dtUpper = dtCache.toUpperCase();
        }
        return dtCache;
    }

    private String getDisplayUpper() {
        getDisplayText();
        return dtUpper;
    }

    private String computeDisplayText() {
        if (text != null && !text.isEmpty()) {
            // Madeira's labels: Xbox shoulder names, stick clicks L3/R3, START/SELECT.
            if (text.equalsIgnoreCase("L1")) return "LB";
            if (text.equalsIgnoreCase("R1")) return "RB";
            if (text.equalsIgnoreCase("L2")) return "LT";
            if (text.equalsIgnoreCase("R2")) return "RT";
            if (text.equalsIgnoreCase("LS")) return "L3";
            if (text.equalsIgnoreCase("RS")) return "R3";
            if (text.equalsIgnoreCase("BACK") || text.equalsIgnoreCase("VIEW") || text.equalsIgnoreCase("SHARE")) return "SELECT";
            if (text.equalsIgnoreCase("MENU") || text.equalsIgnoreCase("OPTIONS")) return "START";
            return text;
        }
        else {
            Binding binding = getBindingAt(0);
            switch (binding) {
                case GAMEPAD_BUTTON_L1: return "LB";
                case GAMEPAD_BUTTON_R1: return "RB";
                case GAMEPAD_BUTTON_L2: return "LT";
                case GAMEPAD_BUTTON_R2: return "RT";
                case GAMEPAD_BUTTON_L3: return "L3";
                case GAMEPAD_BUTTON_R3: return "R3";
                case GAMEPAD_BUTTON_SELECT: return "SELECT";
                case GAMEPAD_BUTTON_START: return "START";
                default: break;
            }
            String text = binding.toString().replace("NUMPAD ", "NP").replace("BUTTON ", "");
            if (text.length() > 7) {
                String[] parts = text.split(" ");
                StringBuilder sb = new StringBuilder();
                for (String part : parts) sb.append(part.charAt(0));
                return (binding.isMouse() ? "M" : "")+ sb;
            }
            else return text;
        }
    }

    private static String getRangeTextForIndex(Range range, int index) {
        String text = "";
        switch (range) {
            case FROM_A_TO_Z:
                text = String.valueOf((char)(65 + index));
                break;
            case FROM_0_TO_9:
                text = String.valueOf((index + 1) % 10);
                break;
            case FROM_F1_TO_F12:
                text = "F"+(index + 1);
                break;
            case FROM_NP0_TO_NP9:
                text = "NP"+((index + 1) % 10);
                break;
        }
        return text;
    }

    // ---- Glass (after Madeira's touch controls, iOS Liquid Glass) ---------------------------------------------------
    // Glass whose edge catches the light (bright at the upper left, softer at the lower right), brighter toward its rim
    // as a lens is, with a soft highlight near the top, a faint glow inside the rim and a soft shadow under it; the face
    // buttons tinted in Xbox colours, wide rounded shoulders, pill Start/Back, round buttons, a soft knob on the sticks,
    // a D-pad of four round arrow buttons. Each control's glass is drawn once into a bitmap (normal and pressed) and
    // only that bitmap is drawn per frame, so the gradients and blurs cost nothing while playing; there is no live
    // backdrop blur, which would cost GPU time on every frame.
    private static final int[] GLASS_FACE_TINTS = {0xFF5CC24D, 0xFFE0473D, 0xFF3D87EB, 0xFFF5C229};  // A B X Y
    private static Typeface glassTypeface;
    private static final java.util.regex.Pattern WIDE_LABEL = java.util.regex.Pattern.compile("LB|RB|LT|RT|L1|R1|L2|R2");
    private static final java.util.regex.Pattern PILL_LABEL = java.util.regex.Pattern.compile("START|SELECT|MENU|VIEW|BACK|OPTIONS|SHARE");
    private static final java.util.regex.Pattern SMALL_LABEL = java.util.regex.Pattern.compile("L3|R3|LS|RS");
    private static final Paint glassBitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final RectF glassRect = new RectF();
    private final RectF glassInner = new RectF();
    private final Bitmap[] glassCache = new Bitmap[2];  // normal, pressed
    private String glassCacheKey;
    private String shapeLabel;      // the label the three flags below were worked out for
    private boolean labelWide, labelPill, labelSmall;
    private boolean glassSoft;      // what the cache holds: bitmaps for a software canvas, or on the GPU

    private static int glassWhite(float alpha) {
        return ColorUtils.setAlphaComponent(Color.WHITE, (int) Math.min(255, Math.max(0, alpha)));
    }

    // Compares what the glass depends on with what the cache was made for; false means the cache still fits
    private int gk0, gk1, gk2, gk3, gk4;
    private int gkAppearanceVersion = -1;
    private boolean gkSel;
    private String gkText;

    private boolean glassChanged(int k0, int k1, int k2, int k3, int k4, boolean sel, String kText) {
        int appearance = com.orion.emu.widget.GlassPainter.appearanceVersion();
        if (gkAppearanceVersion == appearance && gk0 == k0 && gk1 == k1 && gk2 == k2 && gk3 == k3 && gk4 == k4 && gkSel == sel && (gkText == kText || (gkText != null && gkText.equals(kText))))
            return false;
        gk0 = k0; gk1 = k1; gk2 = k2; gk3 = k3; gk4 = k4; gkSel = sel; gkText = kText; gkAppearanceVersion = appearance;
        return true;
    }

    private void drawGlass(Canvas canvas, Paint paint, boolean pressed, float alpha, Binding b0, String label, boolean drawHeldStickThumb, boolean drawInputState) {
        boolean button = type == Type.BUTTON;
        // a software canvas (the controls' own surface) cannot draw a bitmap that lives on the GPU
        boolean soft = !canvas.isHardwareAccelerated();
        if (soft != glassSoft) {
            glassSoft = soft;
            recycleGlassCache();
        }

        Rect box = getBoundingBox();
        float cx = box.centerX(), cy = box.centerY();
        boolean visualSelected = drawInputState && selected;
        float rim = Math.max(1.5f, inputControlsView.getSnappingSize() * 0.06f * scale);
        if (glassTypeface == null)
            glassTypeface = com.orion.emu.widget.GlassPainter.typeface(inputControlsView.getContext().getAssets());
        paint.clearShadowLayer();
        paint.setAntiAlias(true);
        paint.setStrokeCap(Paint.Cap.ROUND);

        if (button) {
            int tint = 0;
            // by what the button presses, not by its letter: a keyboard A is not the pad's green one
            if (b0 == Binding.GAMEPAD_BUTTON_A) tint = GLASS_FACE_TINTS[0];
            else if (b0 == Binding.GAMEPAD_BUTTON_B) tint = GLASS_FACE_TINTS[1];
            else if (b0 == Binding.GAMEPAD_BUTTON_X) tint = GLASS_FACE_TINTS[2];
            else if (b0 == Binding.GAMEPAD_BUTTON_Y) tint = GLASS_FACE_TINTS[3];

            // Madeira's shapes by what the button is: shoulders wide (1.6 x 0.74), Start/Select small pills (1.2 x 0.5),
            // stick clicks small circles (0.8), the rest round; each fitted inside the control's own box. A button
            // that is none of these and drawn wide in the profile (a Space key) keeps its box with rounded corners.
            if (!label.equals(shapeLabel)) {
                shapeLabel = label;
                labelWide = WIDE_LABEL.matcher(label).matches();
                labelPill = PILL_LABEL.matcher(label).matches();
                labelSmall = SMALL_LABEL.matcher(label).matches();
            }
            boolean wide = labelWide;
            boolean pill = labelPill || b0 == Binding.GAMEPAD_BUTTON_START || b0 == Binding.GAMEPAD_BUTTON_SELECT;
            boolean small = labelSmall || b0 == Binding.GAMEPAD_BUTTON_L3 || b0 == Binding.GAMEPAD_BUTTON_R3;
            int bw = box.width(), bh = box.height();
            int w, h;
            float radius;
            if (wide || pill) {
                float aspect = wide ? 1.6f / 0.74f : 1.2f / 0.5f;
                w = Math.round(Math.min(bw, bh * aspect));
                h = Math.round(w / aspect);
                radius = wide ? h * 0.30f : h * 0.5f;
            } else if (small || Math.abs(bw - bh) <= Math.max(bw, bh) * 0.15f) {
                w = h = Math.round(Math.min(bw, bh) * (small ? 0.8f : 1f));
                radius = w * 0.5f;
            } else {
                w = bw;
                h = bh;
                radius = h * (shape == Shape.ROUND_RECT ? 0.5f : 0.30f);
            }
            // Madeira labels every button with text (START / SELECT, LB, A ...).
            String text = getDisplayText();
            if (glassChanged(w, h, (int) radius, tint, (int) alpha * 2 + (pill ? 1 : 0), visualSelected, text))
                recycleGlassCache();
            int state = pressed ? 1 : 0;
            if (glassCache[state] == null)
                glassCache[state] = keep(makeGlass(w, h, radius, tint, pressed, alpha, text, pill, visualSelected));
            drawGlassBitmap(canvas, glassCache[state], cx, cy);
            return;
        }

        if (type == Type.RANGE_BUTTON) {
            drawGlassKeys(canvas, paint, alpha, box, drawInputState);
            return;
        }

        if (type == Type.TRACKPAD) {
            if (glassChanged(box.width(), box.height(), 0, 0, (int) alpha, visualSelected, "trackpad"))
                recycleGlassCache();
            if (glassCache[0] == null)
                glassCache[0] = keep(makeGlass(box.width(), box.height(), box.height() * 0.18f, 0, false, alpha, null, false, visualSelected));
            drawGlassBitmap(canvas, glassCache[0], cx, cy);
            return;
        }

        if (type == Type.STICK) {
            int d = box.height();
            if (glassChanged(d, -1, 0, 0, (int) alpha, visualSelected, "stick"))
                recycleGlassCache();
            if (glassCache[0] == null)
                glassCache[0] = keep(makeGlass(d, d, d * 0.5f, 0, false, alpha, null, false, visualSelected));
            drawGlassBitmap(canvas, glassCache[0], cx, cy);
            boolean held = drawInputState && currentPointerId != -1;
            if (!held || drawHeldStickThumb) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(glassWhite(alpha * (held ? 0.65f : 0.38f)));
                canvas.drawCircle(drawInputState ? getCurrentPosition().x : cx, drawInputState ? getCurrentPosition().y : cy, d * 0.21f, paint);
            }
            return;
        }

        // D-pad: four round buttons with an arrow each (up, right, down, left, as its states).
        float r = Math.min(box.width(), box.height()) * 0.19f;
        int d = Math.round(r * 2);
        if (glassChanged(d, -2, 0, 0, (int) alpha, visualSelected, "dpad"))
            recycleGlassCache();
        for (int i = 0; i < 4; i++) {
            float px = i == 1 ? box.right - r : (i == 3 ? box.left + r : cx);
            float py = i == 0 ? box.top + r : (i == 2 ? box.bottom - r : cy);
            boolean down = drawInputState && states[i];
            int state = down ? 1 : 0;
            if (glassCache[state] == null)
                glassCache[state] = keep(makeGlass(d, d, d * 0.5f, 0, down, alpha, null, false, visualSelected));
            drawGlassBitmap(canvas, glassCache[state], px, py);
            // Madeira's filled triangle (arrowtriangle.*.fill), about 40 % of the button.
            canvas.save();
            if (down) canvas.scale(0.92f, 0.92f, px, py);
            canvas.rotate(90 * i, px, py);
            float a = r * 0.40f;
            Path arrow = inputControlsView.getPath();
            arrow.reset();
            arrow.moveTo(px, py - a * 0.62f);
            arrow.lineTo(px + a * 0.62f, py + a * 0.45f);
            arrow.lineTo(px - a * 0.62f, py + a * 0.45f);
            arrow.close();
            paint.setStyle(Paint.Style.FILL);
            paint.setPathEffect(null);
            paint.setColor(glassWhite(alpha * (down ? 1.0f : 0.92f)));
            canvas.drawPath(arrow, paint);
            canvas.restore();
        }
    }

    /** A row of keys: one round glass button for each key in sight; the one at the end fades as it scrolls away. */
    private void drawGlassKeys(Canvas canvas, Paint paint, float alpha, Rect box, boolean drawInputState) {
        boolean across = orientation == 0;
        float step = scroller.getElementSize();
        int d = Math.round(Math.min(step, across ? box.height() : box.width()) * 0.9f);
        boolean visualSelected = drawInputState && selected;
        if (glassChanged(d, -3, 0, 0, (int) alpha, visualSelected, "keys"))
            recycleGlassCache();
        Range range = getRange();
        byte[] shown = drawInputState ? scroller.getRangeIndex() : new byte[] { 0, (byte) (getBindingCount() + 1) };
        float start = (across ? box.left : box.top) - (drawInputState ? scroller.getScrollOffset() % step : 0);
        for (int i = shown[0]; i < shown[1]; i++, start += step) {
            float from = across ? box.left : box.top, to = across ? box.right : box.bottom;
            float visible = (Math.min(to, start + step) - Math.max(from, start)) / step;
            if (visible <= 0.02f) continue;
            visible = Math.min(1f, visible);
            int index = i % range.max;
            if (index < 0) index += range.max;
            boolean down = drawInputState && scroller.getPressedKey() == index;
            int state = down ? 1 : 0;
            if (glassCache[state] == null)
                glassCache[state] = keep(makeGlass(d, d, d * 0.5f, 0, down, alpha, null, false, visualSelected));
            float kx = across ? start + step * 0.5f : box.centerX();
            float ky = across ? box.centerY() : start + step * 0.5f;
            canvas.save();
            float size = 0.6f + 0.4f * visible;
            canvas.scale(size, size, kx, ky);
            glassBitmapPaint.setAlpha((int) (255 * visible));
            drawGlassBitmap(canvas, glassCache[state], kx, ky);
            glassBitmapPaint.setAlpha(255);
            if (down) canvas.scale(0.92f, 0.92f, kx, ky);
            glassRect.set(kx - d * 0.5f, ky - d * 0.5f, kx + d * 0.5f, ky + d * 0.5f);
            drawGlassLabel(canvas, paint, getRangeTextForIndex(range, index), glassRect, down, alpha * visible, false);
            canvas.restore();
        }
    }

    private void recycleGlassCache() {
        for (int i = 0; i < glassCache.length; i++) {
            if (glassCache[i] != null) glassCache[i].recycle();
            glassCache[i] = null;
        }
    }

    // The margin around a glass bitmap for its shadow.
    private static int glassMargin(int w, int h) {
        return Math.max(2, (int) (Math.min(w, h) * 0.12f));
    }

    private static void drawGlassBitmap(Canvas canvas, Bitmap bitmap, float cx, float cy) {
        if (bitmap.getConfig() == Bitmap.Config.HARDWARE && !canvas.isHardwareAccelerated()) {
            Bitmap soft = bitmap.copy(Bitmap.Config.ARGB_8888, false);
            if (soft == null) return;
            canvas.drawBitmap(soft, cx - soft.getWidth() * 0.5f, cy - soft.getHeight() * 0.5f, glassBitmapPaint);
            return;
        }
        canvas.drawBitmap(bitmap, cx - bitmap.getWidth() * 0.5f, cy - bitmap.getHeight() * 0.5f, glassBitmapPaint);
    }

    // A finished glass bitmap lives on the GPU as an immutable texture, so drawing it each frame copies nothing; for a
    // software canvas it stays as it is
    private Bitmap keep(Bitmap soft) {
        if (glassSoft) return soft;
        try {
            Bitmap hw = soft.copy(Bitmap.Config.HARDWARE, false);
            if (hw != null) { soft.recycle(); return hw; }
        } catch (Exception ignored) {}
        return soft;
    }

    // One control's glass, w x h with a margin for its shadow; pressed: 92 % of the size, a little brighter.
    private Bitmap makeGlass(int w, int h, float radius, int tint, boolean pressed, float alpha, String text, boolean pill) {
        return makeGlass(w, h, radius, tint, pressed, alpha, text, pill, selected);
    }

    private Bitmap makeGlass(int w, int h, float radius, int tint, boolean pressed, float alpha, String text, boolean pill, boolean visualSelected) {
        int m = glassMargin(w, h);
        Bitmap bitmap = Bitmap.createBitmap(Math.max(1, w + m * 2), Math.max(1, h + m * 2), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bitmap);
        float cx = m + w * 0.5f, cy = m + h * 0.5f;
        if (pressed) c.scale(0.92f, 0.92f, cx, cy);
        RectF rect = new RectF(m, m, m + w, m + h);
        com.orion.emu.widget.GlassPainter.paint(c, rect, radius, tint, alpha, pressed, visualSelected);

        if (text != null && !text.isEmpty())
            drawGlassLabel(c, new Paint(Paint.ANTI_ALIAS_FLAG), text, rect, pressed, alpha, pill);
        return bitmap;
    }

    private void drawGlassLabel(Canvas canvas, Paint paint, String text, RectF rect, boolean pressed, float alpha, boolean pill) {
        paint.setTypeface(glassTypeface);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(glassWhite(alpha));
        // A faint shadow keeps white labels readable over bright scenes (drawn once, into the cached bitmap).
        if (!com.orion.emu.widget.GlassPainter.isExpressiveTheme())
            paint.setShadowLayer(Math.max(1f, rect.height() * 0.03f), 0, rect.height() * 0.01f, Color.argb((int) (alpha * 0.45f), 0, 0, 0));
        if (pill) paint.setLetterSpacing(0.06f);
        float size = rect.height() * (pill || text.length() <= 2 ? 0.40f : 0.26f);
        paint.setTextSize(size);
        float maxWidth = rect.width() * 0.78f, width = paint.measureText(text);
        if (width > maxWidth) paint.setTextSize(size * maxWidth / width);
        canvas.drawText(text, rect.centerX(), rect.centerY() - (paint.descent() + paint.ascent()) * 0.5f, paint);
        paint.setLetterSpacing(0);
        paint.clearShadowLayer();
        paint.setTypeface(Typeface.DEFAULT);
    }


    public void draw(Canvas canvas) {
        draw(canvas, true, true);
    }

    public void draw(Canvas canvas, boolean drawHeldStickThumb) {
        draw(canvas, drawHeldStickThumb, true);
    }

    public void draw(Canvas canvas, boolean drawHeldStickThumb, boolean drawInputState) {
        boolean pressed = false;
        for (boolean state : states) {
            if (!drawInputState) break;
            if (state) {
                pressed = true;
                break;
            }
        }

        // the whole look follows the player's opacity; only a tenth stays, so that a button is never lost
        float alpha = Math.max(inputControlsView.getOverlayOpacity(), 0.1f) * 255.0f;
        drawGlass(canvas, inputControlsView.getPaint(), pressed, alpha, getBindingAt(0), type == Type.BUTTON ? getDisplayUpper() : "", drawHeldStickThumb, drawInputState);
    }

    public JSONObject toJSONObject() {
        try {
            JSONObject elementJSONObject = new JSONObject();
            elementJSONObject.put("type", type.name());
            elementJSONObject.put("shape", shape.name());

            JSONArray bindingsJSONArray = new JSONArray();
            for (Binding binding : bindings) bindingsJSONArray.put(binding.name());

            elementJSONObject.put("bindings", bindingsJSONArray);
            elementJSONObject.put("scale", Float.valueOf(scale));
            elementJSONObject.put("x", (float)x / inputControlsView.getMaxWidth());
            elementJSONObject.put("y", (float)y / inputControlsView.getMaxHeight());
            elementJSONObject.put("toggleSwitch", toggleSwitch);
            elementJSONObject.put("text", text);
            elementJSONObject.put("iconId", iconId);

            if (type == Type.RANGE_BUTTON && range != null) {
                elementJSONObject.put("range", range.name());
                if (orientation != 0) elementJSONObject.put("orientation", orientation);
            }
            return elementJSONObject;
        }
        catch (JSONException e) {
            return null;
        }
    }

    public boolean containsPoint(float x, float y) {
        return getBoundingBox().contains((int)(x + 0.5f), (int)(y + 0.5f));
    }

    private boolean isKeepButtonPressedAfterMinTime() {
        Binding binding = getBindingAt(0);
        return !toggleSwitch && (binding == Binding.GAMEPAD_BUTTON_L3 || binding == Binding.GAMEPAD_BUTTON_R3);
    }

    // In dynamic mode a stick claims touches from its half of the screen, wherever its whole circle fits clear of the
    // other controls: a stick that stood on a button would press it as well and cover it
    private boolean claimsDynamicTouch(float x, float y) {
        if (type != Type.STICK || !inputControlsView.isDynamicJoysticks()) return false;
        int w = inputControlsView.getWidth(), h = inputControlsView.getHeight();
        if (w <= 0 || h <= 0) return false;
        if (!containsPoint(x, y)) {
            if (y < h * 0.3f) return false;
            boolean leftHalf = this.x < w * 0.5f;
            if (leftHalf != (x < w * 0.5f)) return false;
            // keep the middle band free so touch-cursor taps and relative-mouse drags still reach the game
            if (x > w * 0.35f && x < w * 0.65f) return false;
        }
        return inputControlsView.floatingSpot(this, x, y, getBoundingBox().width() * 0.5f) != null;
    }

    private void startDynamic(float touchX, float touchY) {
        float r = getBoundingBox().width() * 0.5f;
        PointF spot = inputControlsView.floatingSpot(this, touchX, touchY, r);
        inputControlsView.invalidateElement(this);
        homeX = this.x;
        homeY = this.y;
        // the circle stands clear of the other controls, but the stick's neutral point is where the finger came down
        anchorX = touchX;
        anchorY = touchY;
        setX((int)(spot != null ? spot.x : touchX));
        setY((int)(spot != null ? spot.y : touchY));
        currentPosition = null;
        dynamicActive = true;
    }

    public boolean handleTouchDown(int pointerId, float x, float y) {
        boolean floating = type == Type.STICK && inputControlsView.isDynamicJoysticks();
        return claimTouch(pointerId, x, y, !floating && containsPoint(x, y));
    }

    /** A touch that landed on no other control: a stick in dynamic mode may take it and move under the finger. */
    public boolean handleDynamicTouchDown(int pointerId, float x, float y) {
        return claimTouch(pointerId, x, y, claimsDynamicTouch(x, y));
    }

    private boolean claimTouch(int pointerId, float x, float y, boolean hit) {
        if (currentPointerId == -1 && hit) {
            currentPointerId = pointerId;
            if (type == Type.STICK && inputControlsView.isDynamicJoysticks() && !dynamicActive) startDynamic(x, y);
            if (type == Type.BUTTON) {
                states[0] = true;
                if (isKeepButtonPressedAfterMinTime()) touchTime = System.currentTimeMillis();
                if (!toggleSwitch || !selected) {
                    inputControlsView.handleInputEvent(getBindingAt(0), true);
                    inputControlsView.handleInputEvent(getBindingAt(1), true);
                }
                return true;
            }
            else if (type == Type.RANGE_BUTTON) {
                states[0] = true;
                scroller.handleTouchDown(x, y);
                return true;
            }
            else {
                if (type == Type.TRACKPAD) {
                    if (currentPosition == null) currentPosition = new PointF();
                    currentPosition.set(x, y);
                }
                return handleTouchMove(pointerId, x, y);
            }
        }
        else return false;
    }

    public boolean handleTouchMove(int pointerId, float x, float y) {
        if (pointerId == currentPointerId && (type == Type.D_PAD || type == Type.STICK || type == Type.TRACKPAD)) {
            float deltaX, deltaY;
            Rect boundingBox = getBoundingBox();
            float radius = boundingBox.width() * 0.5f;
            TouchpadView touchpadView =  inputControlsView.getTouchpadView();

            if (type == Type.TRACKPAD) {
                if (currentPosition == null) currentPosition = new PointF();
                float[] deltaPoint = touchpadView.computeDeltaPoint(currentPosition.x, currentPosition.y, x, y);
                deltaX = deltaPoint[0];
                deltaY = deltaPoint[1];
                currentPosition.set(x, y);
            }
            else {
                // a floating stick measures from where the finger came down, a fixed one from the middle of its circle
                float offsetX = dynamicActive ? x - anchorX : x - boundingBox.left - radius;
                float offsetY = dynamicActive ? y - anchorY : y - boundingBox.top - radius;

                float distance = Mathf.lengthSq(offsetX, offsetY);
                if (distance > radius * radius) {
                    float angle = (float)Math.atan2(offsetY, offsetX);
                    offsetX = (float)(Math.cos(angle) * radius);
                    offsetY = (float)(Math.sin(angle) * radius);
                }

                deltaX = Mathf.clamp(offsetX / radius, -1, 1);
                deltaY = Mathf.clamp(offsetY / radius, -1, 1);
            }

            if (type == Type.STICK) {
                if (currentPosition == null) currentPosition = new PointF();
                currentPosition.x = boundingBox.left + deltaX * radius + radius;
                currentPosition.y = boundingBox.top + deltaY * radius + radius;
                
                Binding firstBinding = getBindingAt(0);
                boolean hasMouseMove = false;
                for (byte i = 0; i < 4; i++) if (getBindingAt(i).isMouseMove()) {
                    hasMouseMove = true;
                    break;
                }

                if (hasMouseMove) {
                    inputControlsView.handleMouseMovement(deltaX, deltaY);
                    for (byte i = 0; i < 4; i++) this.states[i] = true;
                } else if (firstBinding.isGamepad()) {
                    // Use radial deadzone to prevent angle snapping
                    float magnitude = (float)Math.sqrt(deltaX * deltaX + deltaY * deltaY);
                    
                    float finalX = 0;
                    float finalY = 0;
                    
                    if (magnitude > STICK_DEAD_ZONE) {
                        // Normalize and apply sensitivity
                        float normalizedX = deltaX / magnitude;
                        float normalizedY = deltaY / magnitude;
                        
                        // Scale magnitude by sensitivity, respecting deadzone
                        float scaledMagnitude = Math.max(0, magnitude - 0.01f) * STICK_SENSITIVITY;
                        scaledMagnitude = Math.min(scaledMagnitude, 1.0f);
                        
                        finalX = normalizedX * scaledMagnitude;
                        finalY = normalizedY * scaledMagnitude;
                    }
                    
                    // Use unified stick input method - sets both X and Y together
                    inputControlsView.handleStickInput(null, firstBinding, finalX, finalY);
                    
                    // Mark all directions as active for proper release handling
                    for (byte i = 0; i < 4; i++) {
                        this.states[i] = true;
                    }
                } else if (firstBinding.isMouseMove()) {
                    inputControlsView.handleMouseMovement(deltaX, deltaY);
                    for (byte i = 0; i < 4; i++) this.states[i] = true;
                } else {
                    // Fallback to per-direction handling for keyboard bindings with radial logic
                    float magnitude = (float)Math.sqrt(deltaX * deltaX + deltaY * deltaY);
                    final boolean[] states = {false, false, false, false};
                    
                    if (magnitude > STICK_DEAD_ZONE) {
                        // Use angle-based detection for better 8-way coverage
                        float angle = (float)Math.toDegrees(Math.atan2(deltaY, deltaX));
                        if (angle < 0) angle += 360;
                        
                        // Define sectors with 45-degree overlaps for diagonals
                        if (angle >= 202.5f && angle <= 337.5f) states[0] = true; // Up (270)
                        if (angle >= 292.5f || angle <= 67.5f)  states[1] = true; // Right (0)
                        if (angle >= 22.5f  && angle <= 157.5f) states[2] = true; // Down (90)
                        if (angle >= 112.5f && angle <= 247.5f) states[3] = true; // Left (180)
                    }

                    for (byte i = 0; i < 4; i++) {
                        Binding binding = getBindingAt(i);
                        // Pass magnitude for "Analog Keyboard Emulation" (pulsing)
                        inputControlsView.handleInputEvent(binding, states[i], magnitude);
                        this.states[i] = states[i];
                    }
                }
            }
            else if (type == Type.TRACKPAD) {
                // Check if gamepad bindings - use unified handling
                Binding firstBinding = getBindingAt(0);
                if (firstBinding.isGamepad()) {
                    // Apply interpolation to both axes
                    if (interpolator == null) interpolator = new CubicBezierInterpolator();
                    interpolator.set(0.075f, 0.95f, 0.45f, 0.95f);
                    
                    float valueX = deltaX;
                    float valueY = deltaY;
                    if (Math.abs(valueX) > TRACKPAD_ACCELERATION_THRESHOLD) valueX *= STICK_SENSITIVITY;
                    if (Math.abs(valueY) > TRACKPAD_ACCELERATION_THRESHOLD) valueY *= STICK_SENSITIVITY;
                    
                    float interpX = interpolator.getInterpolation(Math.min(1.0f, Math.abs(valueX / TRACKPAD_MAX_SPEED)));
                    float interpY = interpolator.getInterpolation(Math.min(1.0f, Math.abs(valueY / TRACKPAD_MAX_SPEED)));
                    
                    float finalX = Mathf.clamp(interpX * Mathf.sign(valueX), -1, 1);
                    float finalY = Mathf.clamp(interpY * Mathf.sign(valueY), -1, 1);
                    
                    // Use unified stick input
                    inputControlsView.handleStickInput(null, firstBinding, finalX, finalY);
                    
                    // Mark all as active
                    for (byte i = 0; i < 4; i++) {
                        this.states[i] = true;
                    }
                } else {
                    // Mouse movement handling
                    final boolean[] states = {deltaY <= -TRACKPAD_MIN_SPEED, deltaX >= TRACKPAD_MIN_SPEED, deltaY >= TRACKPAD_MIN_SPEED, deltaX <= -TRACKPAD_MIN_SPEED};
                    int cursorDx = 0;
                    int cursorDy = 0;

                    for (byte i = 0; i < 4; i++) {
                        float value = (i == 1 || i == 3 ? deltaX : deltaY);
                        Binding binding = getBindingAt(i);
                        if (Math.abs(value) > TouchpadView.CURSOR_ACCELERATION_THRESHOLD) value *= TouchpadView.CURSOR_ACCELERATION;
                        if (binding == Binding.MOUSE_MOVE_LEFT || binding == Binding.MOUSE_MOVE_RIGHT) {
                            cursorDx = Mathf.roundPoint(value);
                        }
                        else if (binding == Binding.MOUSE_MOVE_UP || binding == Binding.MOUSE_MOVE_DOWN) {
                            cursorDy = Mathf.roundPoint(value);
                        }
                        else {
                            inputControlsView.handleInputEvent(binding, states[i], value);
                            this.states[i] = states[i];
                        }
                    }

                    if (cursorDx != 0 || cursorDy != 0)  {
                        XServer xServer = inputControlsView.getXServer();
                        if (xServer.isRelativeMouseMovement())
                            xServer.getWinHandler().mouseEvent(MouseEventFlags.MOVE, cursorDx, cursorDy, 0);
                        else
                            inputControlsView.getXServer().injectPointerMoveDelta(cursorDx, cursorDy);
                    }
                }
            }
            else {
                final boolean[] states = {deltaY <= -DPAD_DEAD_ZONE, deltaX >= DPAD_DEAD_ZONE, deltaY >= DPAD_DEAD_ZONE, deltaX <= -DPAD_DEAD_ZONE};

                for (byte i = 0; i < 4; i++) {
                    float value = i == 1 || i == 3 ? deltaX : deltaY;
                    Binding binding = getBindingAt(i);
                    boolean state = binding.isMouseMove() ? (states[i] || states[(i+2)%4]) : states[i];
                    inputControlsView.handleInputEvent(binding, state, value);
                    this.states[i] = state;
                }
            }

            return true;
        }
        else if (pointerId == currentPointerId && type == Type.RANGE_BUTTON) {
            scroller.handleTouchMove(x, y);
            return true;
        }
        else return false;
    }

    /** Lets go of the finger this control is held by, if any: for a release that will never arrive. */
    public boolean cancelTouch() {
        return currentPointerId != -1 && handleTouchUp(currentPointerId);
    }

    public boolean handleTouchUp(int pointerId) {
        if (pointerId == currentPointerId) {
            if (type == Type.BUTTON) {
                states[0] = false;
                if (isKeepButtonPressedAfterMinTime() && touchTime != null) {
                    selected = (System.currentTimeMillis() - (long)touchTime) > BUTTON_MIN_TIME_TO_KEEP_PRESSED;
                    if (!selected) {
                        inputControlsView.handleInputEvent(getBindingAt(0), false);
                        inputControlsView.handleInputEvent(getBindingAt(1), false);
                    }
                    touchTime = null;
                    inputControlsView.invalidateElement(this);
                }
                else if (!toggleSwitch || selected) {
                    inputControlsView.handleInputEvent(getBindingAt(0), false);
                    inputControlsView.handleInputEvent(getBindingAt(1), false);
                }

                if (toggleSwitch) {
                    selected = !selected;
                    inputControlsView.invalidateElement(this);
                }
            }
            else if (type == Type.RANGE_BUTTON || type == Type.D_PAD || type == Type.STICK || type == Type.TRACKPAD) {
                for (byte i = 0; i < states.length; i++) {
                    if (states[i]) inputControlsView.handleInputEvent(getBindingAt(i), false);
                    states[i] = false;
                }

                if (type == Type.RANGE_BUTTON) {
                    scroller.handleTouchUp();
                }
                else if (type == Type.STICK) {
                    inputControlsView.invalidateElement(this);
                }

                if (currentPosition != null) currentPosition = null;
                lastThumb = null;
            }
            if (dynamicActive) {
                inputControlsView.invalidateElement(this);
                dynamicActive = false;
                setX(homeX);
                setY(homeY);
                currentPosition = null;
                lastThumb = null;
            }
            currentPointerId = -1;
            return true;
        }
        return false;
    }

    public PointF getCurrentPosition() {
        if (currentPosition == null) {
            currentPosition = new PointF(x, y); // Initialize to the center (same as outer circle)
        }
        return currentPosition;
    }

    public boolean isTouchActive() {
        return currentPointerId != -1;
    }

    // New setter for current position to allow resetting
    public void setCurrentPosition(float x, float y) {
        if (currentPosition == null) {
            currentPosition = new PointF();
        }
        currentPosition.set(x, y);
        // Optionally invalidate the view to trigger a redraw
        inputControlsView.invalidateElement(this);
    }
}

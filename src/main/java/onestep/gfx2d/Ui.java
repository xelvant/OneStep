package onestep.gfx2d;

import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.core.Input;
import onestep.core.Time;
import onestep.internal.gfx2d.CanvasEngine;
import onestep.math.Color;
import onestep.math.Mathf;
import onestep.math.Vec2;
import onestep.math.Vec3;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Immediate-mode UI drawn entirely with {@link Canvas}. The whole frame is driven by
 * {@link #begin(Canvas, Input)} / {@link #end()}; widget calls consume a cached snapshot of mouse
 * and keyboard state, so two widgets can never react to the same press. All per-frame scratch
 * data (rectangles, layout stack, edit state) is reused; nothing here touches Vulkan directly.
 */
public final class Ui {
    public enum Anchor {
        TOP_LEFT, TOP_CENTER, TOP_RIGHT,
        CENTER_LEFT, CENTER, CENTER_RIGHT,
        BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT
    }
    public enum HAlign { LEFT, CENTER, RIGHT }
    public enum VAlign { TOP, CENTER, BOTTOM }
    private enum LayoutMode { COLUMN, ROW, GRID }

    private static final int MAX_LAYOUTS = 32;
    private static final int RECT_POOL = 256;

    private static final class Layout {
        float x, y, w, h;
        float penX, penY, startX, startY;
        float lineHeight, maxW, maxX;
        float spacing, padding;
        float mouseOffsetY;
        LayoutMode mode = LayoutMode.COLUMN;
        int cols = 1, col;
    }

    private static final Layout[] LAYOUTS = new Layout[MAX_LAYOUTS];
    private static final float[][] RECTS = new float[RECT_POOL][4];
    static {
        for (int i = 0; i < MAX_LAYOUTS; i++) LAYOUTS[i] = new Layout();
    }

    private static Canvas canvas;
    private static boolean begun;
    private static Theme theme = Theme.dark();
    private static float dpi = 1f;
    private static Anchor anchor = Anchor.TOP_LEFT;
    private static float anchorX, anchorY;
    private static float viewW = 1280f, viewH = 720f;
    private static boolean viewportOverride;

    private static int idCounter;
    private static final Map<String, Integer> NAMED_IDS = new HashMap<>();
    private static int activeId, hoveredId, focusId;
    private static int rectCursor;
    private static int layoutDepth;
    private static float[] lastRect;
    private static boolean hoveredAny, wantsMouse, wantsKeyboard;
    private static double mouseX, mouseY;
    private static boolean mousePressed, mouseDown, mouseReleased, rightPressed;
    private static boolean clickConsumed, typedConsumed;
    private static float nextWidth = -1f, nextHeight = -1f, nextPad;
    private static boolean nextFill;
    private static HAlign nextAlignH = HAlign.LEFT;
    private static VAlign nextAlignV = VAlign.TOP;
    private static int epochCounter, currentEpoch, modalDepth;

    private static final Map<Integer, EditState> EDITS = new HashMap<>();
    private static final Map<Integer, ScrollState> SCROLLS = new HashMap<>();
    private static final Map<Integer, Integer> WIDGET_EPOCH = new HashMap<>();
    private static final Map<Input.Key, Runnable> HOTKEYS = new LinkedHashMap<>();
    private static final List<Runnable> PENDING_HOTKEYS = new ArrayList<>();
    private static boolean hotkeysChanging;
    private static final List<Toast> TOASTS = new ArrayList<>();

    private static String pendingTooltip;
    private static float[] tooltipRect;
    private static Popup popup;
    private static boolean popupJustOpened;
    private static int dragId;
    private static float dragOffX, dragOffY;

    private static final class EditState {
        final StringBuilder text = new StringBuilder();
        int cursor;
        boolean focused;
    }
    private static final class ScrollState { float y; }
    private static final class Toast {
        String text;
        float total, remaining;
    }
    private static final class Popup {
        float x, y, width, itemHeight;
        String[] items;
        String[] value;
        Consumer<Integer> callback;
        boolean open;
        int id;
    }

    private Ui() { }

    // ------------------------------------------------------------------ frame lifecycle

    /** Starts a UI frame. The {@code input} argument is accepted for API symmetry with the spec;
     *  input is read from the global {@link Input} snapshot so passing {@code null} is fine. */
    public static void begin(Canvas c, Input input) {
        if (c == null) throw new IllegalArgumentException("canvas is null");
        canvas = c;
        begun = true;
        refreshViewport();
        idCounter = 0;
        rectCursor = 0;
        layoutDepth = 0;
        Layout root = LAYOUTS[0];
        float ox = anchorX * dpi, oy = anchorY * dpi;
        root.x = originX(ox); root.y = originY(oy);
        root.w = Math.max(1f, viewW - root.x);
        root.h = Math.max(1f, viewH - root.y);
        root.penX = root.x; root.penY = root.y;
        root.startX = root.x; root.startY = root.y;
        root.lineHeight = 0f; root.maxW = 0f; root.maxX = 0f;
        root.spacing = theme.spacing() * dpi; root.padding = theme.padding() * dpi;
        root.mouseOffsetY = 0f; root.mode = LayoutMode.COLUMN; root.cols = 1; root.col = 0;

        mouseX = Input.mouseX(); mouseY = Input.mouseY();
        mousePressed = Input.wasMousePressed(Input.Button.LEFT);
        mouseDown = Input.isMouseDown(Input.Button.LEFT);
        mouseReleased = Input.wasMouseReleased(Input.Button.LEFT);
        rightPressed = Input.wasMousePressed(Input.Button.RIGHT);
        clickConsumed = false;
        typedConsumed = false;
        hoveredAny = false;
        wantsMouse = false;
        wantsKeyboard = false;
        hoveredId = 0;
        lastRect = null;
        pendingTooltip = null;
        tooltipRect = null;
        popupJustOpened = false;
        nextWidth = -1f; nextHeight = -1f; nextPad = 0f;
        nextFill = false; nextAlignH = HAlign.LEFT; nextAlignV = VAlign.TOP;
        currentEpoch = 0;
        modalDepth = 0;

        float dt = Time.unscaledDelta() > 0f ? Time.unscaledDelta() : 1f / 60f;
        for (int i = TOASTS.size() - 1; i >= 0; i--) {
            Toast t = TOASTS.get(i);
            t.remaining -= dt;
            if (t.remaining <= 0f) TOASTS.remove(i);
        }

        if (!hotkeysChanging) {
            for (Map.Entry<Input.Key, Runnable> e : HOTKEYS.entrySet()) {
                if (Input.wasKeyPressed(e.getKey())) {
                    wantsKeyboard = true;
                    if (e.getValue() != null) e.getValue().run();
                }
            }
        }
        if (!PENDING_HOTKEYS.isEmpty()) {
            for (Runnable r : PENDING_HOTKEYS) r.run();
            PENDING_HOTKEYS.clear();
        }
    }

    /** Convenience overload used when the global {@link Input} class is the source. */
    public static void begin(Canvas c) { begin(c, null); }

    /** Accepts a caller-supplied input object (for example an {@code InputSource}); it is ignored. */
    public static void begin(Canvas c, Object input) { begin(c, null); }

    public static void end() {
        if (!begun) return;
        if (popup != null) drawPopup();
        drawToasts();
        drawTooltip();
        if (mouseReleased) activeId = 0;
        if (mousePressed && !clickConsumed) focusId = 0;
        canvas = null;
        begun = false;
    }

    public static boolean isBegun() { return begun; }
    public static Canvas canvas() { return canvas; }

    /** Renders a frame around a body in one call: {@code Ui.frame(canvas, () -> { ... })}. */
    public static void frame(Canvas c, Runnable body) {
        begin(c);
        try {
            if (body != null) body.run();
        } finally {
            end();
        }
    }

    private static void refreshViewport() {
        if (viewportOverride) return;
        int w = CanvasEngine.width(), h = CanvasEngine.height();
        viewW = w > 1 ? w : 1280f;
        viewH = h > 1 ? h : 720f;
    }

    private static float originX(float ox) {
        return switch (anchor) {
            case TOP_CENTER, CENTER, BOTTOM_CENTER -> viewW * 0.5f + ox;
            case TOP_RIGHT, CENTER_RIGHT, BOTTOM_RIGHT -> viewW + ox;
            default -> ox;
        };
    }
    private static float originY(float oy) {
        return switch (anchor) {
            case CENTER_LEFT, CENTER, CENTER_RIGHT -> viewH * 0.5f + oy;
            case BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT -> viewH + oy;
            default -> oy;
        };
    }

    // ------------------------------------------------------------------ global configuration

    public static void theme(Theme t) { if (t != null) theme = t; }
    public static Theme theme() { return theme; }
    public static void dpiScale(float scale) { dpi = Mathf.clamp(scale, 0.25f, 4f); }
    public static float dpiScale() { return dpi; }
    public static void viewport(float w, float h) {
        viewportOverride = true;
        viewW = Math.max(1f, w); viewH = Math.max(1f, h);
    }
    public static float viewportWidth() { return viewW; }
    public static float viewportHeight() { return viewH; }
    public static void anchor(Anchor a, Vec2 offset) {
        anchor = a == null ? Anchor.TOP_LEFT : a;
        anchorX = offset == null ? 0f : offset.x;
        anchorY = offset == null ? 0f : offset.y;
    }
    public static void anchor(Anchor a, float[] offset) {
        anchor(a, offset == null || offset.length < 2 ? null : new Vec2(offset[0], offset[1]));
    }
    public static void anchor(Anchor a, float x, float y) { anchor(a, new Vec2(x, y)); }
    public static Anchor anchor() { return anchor; }

    // ------------------------------------------------------------------ query state

    public static boolean focus() { return focusId != 0 || activeId != 0 || modalDepth > 0; }
    public static boolean isHovered() { return hoveredAny; }
    public static boolean isHovered(float[] r) {
        return r != null && r.length >= 4 && inside(r[0], r[1], r[2], r[3]);
    }
    public static boolean isHovered(float x, float y, float w, float h) { return inside(x, y, w, h); }
    public static boolean wantsMouse() { return wantsMouse || hoveredAny || activeId != 0; }
    public static boolean wantsKeyboard() { return wantsKeyboard || focusId != 0; }
    public static int activeId() { return activeId; }
    public static int hoveredId() { return hoveredId; }
    public static int focusedId() { return focusId; }

    /** Lets non-Widget helpers (HUD, Dialogue) share the frame's single mouse press. */
    public static boolean consumeClick() {
        if (mousePressed && !clickConsumed) { clickConsumed = true; return true; }
        return false;
    }
    public static boolean isMousePressed() { return mousePressed; }
    public static boolean isMouseDown() { return mouseDown; }

    /** Registers a global hotkey; callbacks are deferred to the next frame boundary if added
     *  while the hotkey map is being dispatched. */
    public static void hotkey(Input.Key key, Runnable callback) {
        if (key == null) return;
        if (hotkeysChanging) PENDING_HOTKEYS.add(() -> HOTKEYS.put(key, callback));
        else HOTKEYS.put(key, callback);
    }
    public static void clearHotkeys() { HOTKEYS.clear(); }

    // ------------------------------------------------------------------ layout primitives

    private static int nextId() { return ++idCounter; }
    private static int idFor(String key) {
        if (key == null || key.isEmpty()) return nextId();
        Integer id = NAMED_IDS.get(key);
        if (id == null) { id = nextId(); NAMED_IDS.put(key, id); }
        return id;
    }

    private static float[] allocRect(float x, float y, float w, float h) {
        float[] r = RECTS[rectCursor++ % RECT_POOL];
        r[0] = x; r[1] = y; r[2] = w; r[3] = h;
        return r;
    }

    private static Layout pushLayout(float x, float y, float w, float h, LayoutMode mode) {
        if (layoutDepth >= MAX_LAYOUTS - 1) throw new IllegalStateException("Ui layout stack full");
        Layout l = LAYOUTS[++layoutDepth];
        l.x = x; l.y = y; l.w = Math.max(1f, w); l.h = Math.max(1f, h);
        l.penX = x; l.penY = y; l.startX = x; l.startY = y;
        l.lineHeight = 0f; l.maxW = 0f; l.maxX = 0f;
        l.spacing = theme.spacing() * dpi; l.padding = theme.padding() * dpi;
        l.mouseOffsetY = 0f; l.mode = mode; l.cols = 1; l.col = 0;
        return l;
    }

    private static void popLayout() {
        if (layoutDepth <= 0) return;
        Layout l = LAYOUTS[layoutDepth--];
        float usedW = l.mode == LayoutMode.COLUMN ? l.maxW : Math.max(l.maxX, l.penX - l.startX);
        float usedH = l.mode == LayoutMode.COLUMN ? l.penY - l.startY : l.lineHeight;
        advance(LAYOUTS[layoutDepth], usedW, Math.max(0f, usedH));
    }

    private static void advance(Layout l, float w, float h) {
        if (l.mode == LayoutMode.COLUMN) {
            l.maxW = Math.max(l.maxW, w);
            l.penY += h + l.spacing;
        } else {
            l.penX += w + l.spacing;
            l.maxX = Math.max(l.maxX, l.penX - l.startX);
            l.lineHeight = Math.max(l.lineHeight, h);
            if (l.mode == LayoutMode.GRID && l.cols > 0) {
                l.col++;
                if (l.col >= l.cols) {
                    l.col = 0;
                    l.penX = l.startX;
                    l.penY += l.lineHeight + l.spacing;
                    l.lineHeight = 0f;
                }
            }
        }
    }

    private static void resetNext() {
        nextWidth = -1f; nextHeight = -1f; nextPad = 0f;
        nextFill = false; nextAlignH = HAlign.LEFT; nextAlignV = VAlign.TOP;
    }

    /** Allocates a widget cell, applies next-frame modifiers and advances the layout cursor. */
    private static float[] place(float prefW, float prefH) {
        Layout l = LAYOUTS[layoutDepth];
        float aw = nextWidth >= 0f ? nextWidth : prefW;
        float ah = nextHeight >= 0f ? nextHeight : prefH;
        if (nextFill) {
            if (l.mode == LayoutMode.COLUMN) aw = l.w;
            else aw = Math.max(1f, l.x + l.w - l.penX);
        }
        aw = Math.max(1f, aw); ah = Math.max(1f, ah);
        float x = l.penX, y = l.penY, w = aw, h = ah;
        if (nextPad > 0f) {
            x += nextPad; y += nextPad;
            w = Math.max(1f, w - nextPad * 2f);
            h = Math.max(1f, h - nextPad * 2f);
        }
        if (nextAlignH == HAlign.CENTER) x += (aw - w) * 0.5f;
        else if (nextAlignH == HAlign.RIGHT) x += aw - w;
        if (nextAlignV == VAlign.CENTER) y += (ah - h) * 0.5f;
        else if (nextAlignV == VAlign.BOTTOM) y += ah - h;
        float[] r = allocRect(x, y, w, h);
        advance(l, aw, ah);
        resetNext();
        lastRect = r;
        return r;
    }

    public static void align(float h, float v) {
        nextAlignH = h > 0.66f ? HAlign.RIGHT : h > 0.33f ? HAlign.CENTER : HAlign.LEFT;
        nextAlignV = v > 0.66f ? VAlign.BOTTOM : v > 0.33f ? VAlign.CENTER : VAlign.TOP;
    }
    public static void align(HAlign h, VAlign v) { nextAlignH = h; nextAlignV = v; }
    public static void pad(float px) { nextPad = Math.max(0f, px * dpi); }
    public static void fill() { nextFill = true; }
    public static void width(float px) { nextWidth = Math.max(1f, px * dpi); }
    public static void height(float px) { nextHeight = Math.max(1f, px * dpi); }

    private static boolean inside(float x, float y, float w, float h) {
        float oy = layoutDepth > 0 ? LAYOUTS[layoutDepth].mouseOffsetY : 0f;
        return mouseX >= x && mouseX <= x + w && mouseY + oy >= y && mouseY + oy <= y + h;
    }

    private static float textWidth(String s, float size) {
        return Text.measure(canvas, s, size, theme.font()).x;
    }
    private static void text(String s, float x, float y, float size, Color c) {
        Text.draw(canvas, s, x, y, size, c, theme.font());
    }
    private static float itemHeight() { return theme.itemHeight() * dpi; }
    private static float fontSize() { return theme.fontSize() * dpi; }
    private static float padPx() { return theme.padding() * dpi; }
    private static float roundPx() { return theme.rounding() * dpi; }

    private static void box(float[] r, Color bg, Color border, float round) {
        Theme.Colors c = theme.colors();
        canvas.pushState().setStroke(Math.max(1f, dpi));
        canvas.setColor(bg == null ? c.surface : bg).fillRoundRect(r[0], r[1], r[2], r[3], round);
        canvas.setColor(border == null ? c.border : border).drawRoundRect(r[0], r[1], r[2], r[3], round);
        canvas.popState();
    }

    /** True when a modal opened after this widget was last drawn is blocking it. */
    private static boolean isBlocked(int id) {
        Integer last = WIDGET_EPOCH.get(id);
        return modalDepth > 0 && (last == null ? 0 : last) < currentEpoch;
    }

    /** True on the press frame for an unclaimed, hovered widget; claims the press for this frame. */
    private static boolean startInteraction(int id, float[] r) {
        boolean blocked = isBlocked(id);
        WIDGET_EPOCH.put(id, currentEpoch);
        boolean hover = inside(r[0], r[1], r[2], r[3]);
        if (hover) {
            hoveredAny = true;
            wantsMouse = true;
            hoveredId = id;
        }
        if (blocked) return false;
        if (hover && mousePressed && !clickConsumed) {
            activeId = id;
            clickConsumed = true;
        }
        return hover;
    }

    // ------------------------------------------------------------------ basic widgets

    public static void label(String text) {
        if (canvas == null) return;
        float size = fontSize();
        float[] r = place(Math.max(1f, textWidth(text, size)), size * 1.25f);
        text(text, r[0], r[1], size, theme.colors().text);
    }

    public static void label(String text, Color color) {
        if (canvas == null) return;
        float size = fontSize();
        float[] r = place(Math.max(1f, textWidth(text, size)), size * 1.25f);
        text(text, r[0], r[1], size, color == null ? theme.colors().text : color);
    }

    public static boolean button(String text) {
        if (canvas == null) return false;
        int id = idFor("button:" + text);
        float size = fontSize(), pad = padPx(), h = itemHeight();
        float[] r = place(Math.max(h, textWidth(text, size) + pad * 2f), h);
        boolean hover = startInteraction(id, r);
        Theme.Colors c = theme.colors();
        Color bg = activeId == id && mouseDown ? c.active : hover ? c.hover : c.surface;
        box(r, bg, c.border, roundPx());
        text(text, r[0] + pad, r[1] + Math.max(0f, (r[3] - size) * 0.5f), size, c.text);
        return hover && activeId == id && mouseReleased;
    }

    public static boolean button(String text, float w) {
        width(w);
        return button(text);
    }

    public static void checkbox(String label, boolean[] ref) {
        if (ref == null || ref.length == 0 || canvas == null) return;
        int id = idFor("check:" + label);
        float size = fontSize(), pad = padPx(), h = itemHeight(), boxSize = Math.min(h, size + pad);
        float[] r = place(Math.max(h, textWidth(label, size) + boxSize + pad * 3f), h);
        boolean hover = startInteraction(id, r);
        if (hover && activeId == id && mouseReleased) ref[0] = !ref[0];
        Theme.Colors c = theme.colors();
        box(r, hover ? c.hover : c.panel, c.border, roundPx());
        float[] b = allocRect(r[0] + pad, r[1] + (h - boxSize) * 0.5f, boxSize, boxSize);
        box(b, ref[0] ? c.accent : c.track, c.border, roundPx() * 0.4f);
        if (ref[0]) {
            canvas.pushState().setStroke(Math.max(1.5f, 2f * dpi)).setColor(c.accentText)
                    .drawLine(b[0] + b[2] * 0.22f, b[1] + b[3] * 0.5f,
                            b[0] + b[2] * 0.45f, b[1] + b[3] * 0.75f)
                    .drawLine(b[0] + b[2] * 0.45f, b[1] + b[3] * 0.75f,
                            b[0] + b[2] * 0.78f, b[1] + b[3] * 0.25f).popState();
        }
        text(label, b[0] + boxSize + pad, r[1] + Math.max(0f, (h - size) * 0.5f), size, c.text);
    }

    public static void toggle(String label, boolean[] ref) {
        if (ref == null || ref.length == 0 || canvas == null) return;
        int id = idFor("toggle:" + label);
        float size = fontSize(), pad = padPx(), h = itemHeight();
        float sw = h * 1.7f, sh = h * 0.65f;
        float[] r = place(Math.max(h, textWidth(label, size) + sw + pad * 3f), h);
        boolean hover = startInteraction(id, r);
        if (hover && activeId == id && mouseReleased) ref[0] = !ref[0];
        Theme.Colors c = theme.colors();
        float[] track = allocRect(r[0] + pad, r[1] + (h - sh) * 0.5f, sw, sh);
        box(track, ref[0] ? c.accent : c.track, c.border, sh * 0.5f);
        float knobR = sh * 0.42f;
        float kx = ref[0] ? track[0] + track[2] - knobR - pad * 0.2f : track[0] + knobR + pad * 0.2f;
        canvas.pushState().setColor(ref[0] ? c.accentText : c.muted)
                .fillCircle(kx, track[1] + sh * 0.5f, knobR).popState();
        text(label, track[0] + sw + pad, r[1] + Math.max(0f, (h - size) * 0.5f), size, c.text);
    }

    public static void radio(String label, int[] ref, int value) {
        if (ref == null || ref.length == 0 || canvas == null) return;
        int id = idFor("radio:" + label + ":" + value);
        float size = fontSize(), pad = padPx(), h = itemHeight();
        float[] r = place(Math.max(h, textWidth(label, size) + h + pad * 3f), h);
        boolean hover = startInteraction(id, r);
        if (hover && activeId == id && mouseReleased) ref[0] = value;
        Theme.Colors c = theme.colors();
        float rad = Math.min(h, size + pad) * 0.45f;
        float cx = r[0] + pad + rad, cy = r[1] + h * 0.5f;
        canvas.pushState().setStroke(Math.max(1f, dpi)).setColor(c.border)
                .drawCircle(cx, cy, rad).setColor(ref[0] == value ? c.accent : c.track)
                .fillCircle(cx, cy, rad * 0.7f).popState();
        text(label, cx + rad + pad, r[1] + Math.max(0f, (h - size) * 0.5f), size, c.text);
    }

    private static float[] scratchFloat = new float[1];
    private static int[] scratchInt = new int[1];

    public static void slider(String label, float[] ref, float min, float max) {
        if (ref == null || ref.length == 0 || canvas == null) return;
        int id = idFor("slider:" + label);
        float size = fontSize(), pad = padPx(), h = itemHeight();
        float labelW = textWidth(label, size);
        float[] r = place(Math.max(itemHeight() * 3f, labelW + h * 2f + pad * 3f), h);
        boolean hover = startInteraction(id, r);
        Theme.Colors c = theme.colors();
        float trackX = r[0] + labelW + pad * 2f;
        float trackW = Math.max(1f, r[0] + r[2] - trackX - pad);
        float cy = r[1] + h * 0.5f;
        float span = max - min;
        if (span <= 0f) span = 1f;
        if (hover && mousePressed && !clickConsumed) { activeId = id; clickConsumed = true; }
        if (activeId == id && mouseDown) {
            float t = Mathf.saturate((float) ((mouseX - trackX) / trackW));
            ref[0] = min + t * span;
        }
        if (focusId == id) {
            if (Input.wasKeyPressed(Input.Key.LEFT)) ref[0] -= span * 0.01f;
            if (Input.wasKeyPressed(Input.Key.RIGHT)) ref[0] += span * 0.01f;
        }
        ref[0] = Mathf.clamp(ref[0], Math.min(min, max), Math.max(min, max));
        canvas.pushState().setColor(c.track).fillRoundRect(trackX, cy - h * 0.12f, trackW, h * 0.24f, h * 0.12f);
        float t = Mathf.saturate((ref[0] - min) / span);
        canvas.setColor(c.accent).fillRoundRect(trackX, cy - h * 0.12f, Math.max(0f, trackW * t), h * 0.24f, h * 0.12f);
        canvas.setColor(c.thumb).fillCircle(trackX + trackW * t, cy, h * 0.24f).popState();
        text(label, r[0] + pad, r[1] + Math.max(0f, (h - size) * 0.5f), size, c.text);
        String value = String.format("%.2f", ref[0]);
        text(value, trackX, r[1] + Math.max(0f, (h - size) * 0.5f), size, c.muted);
    }

    public static void slider(float[] ref, float min, float max) { slider("", ref, min, max); }

    public static void sliderInt(String label, int[] ref, int min, int max) {
        if (ref == null || ref.length == 0) return;
        scratchFloat[0] = ref[0];
        slider(label, scratchFloat, min, max);
        ref[0] = Math.round(scratchFloat[0]);
    }
    public static void sliderInt(int[] ref, int min, int max) { sliderInt("", ref, min, max); }

    public static void progressBar(float f, String label) { progressBar(f, 1f, label); }
    public static void progressBar(float f) { progressBar(f, 1f, ""); }
    public static void progressBar(float value, float max) { progressBar(value, max, ""); }
    public static void progressBar(float value, float max, String label) {
        if (canvas == null) return;
        float size = fontSize(), pad = padPx(), h = itemHeight();
        float labelW = textWidth(label, size);
        float[] r = place(Math.max(h * 2f, labelW + h * 2f + pad * 2f), h);
        Theme.Colors c = theme.colors();
        box(r, c.track, c.border, roundPx());
        float t = max <= 0f ? 0f : Mathf.saturate(value / max);
        float rr = r[2] - pad * 2f, rh = r[3] - pad * 2f;
        Color fill = c.danger.lerp(c.success, t);
        canvas.pushState().setColor(fill).fillRoundRect(r[0] + pad, r[1] + pad, rr * t, rh, roundPx() * 0.5f).popState();
        text(label, r[0] + pad, r[1] + Math.max(0f, (r[3] - size) * 0.5f), size, c.text);
    }

    public static void separator() {
        if (canvas == null) return;
        float h = Math.max(1f, dpi);
        float[] r = place(Math.max(1f, LAYOUTS[layoutDepth].w), h);
        canvas.pushState().setColor(theme.colors().border)
                .fillRect(r[0], r[1] + h * 0.5f, r[2], h).popState();
    }
    public static void spacer(float px) {
        if (canvas == null) return;
        place(1f, Math.max(0f, px * dpi));
    }

    public static void image(Texture tex, float size) {
        if (canvas == null || tex == null) { if (canvas != null) place(size * dpi, size * dpi); return; }
        float s = size * dpi;
        float[] r = place(s, s);
        canvas.pushState().setColor(Color.WHITE).drawImage(tex, r[0], r[1], r[2], r[3]).popState();
    }
    public static void image(Texture tex, Vec2 size) {
        image(tex, size == null ? 32f : size.x, size == null ? 32f : size.y);
    }
    public static void image(Texture tex, float w, float h) {
        if (canvas == null || tex == null) { if (canvas != null) place(w * dpi, h * dpi); return; }
        float[] r = place(w * dpi, h * dpi);
        canvas.pushState().setColor(Color.WHITE).drawImage(tex, r[0], r[1], r[2], r[3]).popState();
    }
    public static void image(TextureRegion region, float w, float h) {
        if (canvas == null) return;
        float[] r = place(w * dpi, h * dpi);
        canvas.pushState().setColor(Color.WHITE).drawImage(region, r[0], r[1], r[2], r[3]).popState();
    }

    public static boolean imageButton(Texture tex) { return imageButton(tex, tex == null ? 32f : tex.width()); }
    public static boolean imageButton(TextureRegion region) {
        return imageButton(region, region == null || region.texture == null ? 32f : region.texture.width());
    }
    public static boolean imageButton(TextureRegion region, float size) {
        if (canvas == null || region == null) return false;
        int id = idFor("imageButton:" + System.identityHashCode(region) + ":" + size);
        float s = size * dpi;
        float[] r = place(s, s);
        boolean hover = startInteraction(id, r);
        box(r, hover ? theme.colors().hover : theme.colors().surface, theme.colors().border, roundPx());
        canvas.pushState().setColor(Color.WHITE).drawImage(region, r[0], r[1], r[2], r[3]).popState();
        return hover && activeId == id && mouseReleased;
    }
    public static boolean imageButton(Texture tex, float size) {
        if (canvas == null || tex == null) return false;
        int id = idFor("imageButton:" + tex.hashCode() + ":" + size);
        float s = size * dpi;
        float[] r = place(s, s);
        boolean hover = startInteraction(id, r);
        box(r, hover ? theme.colors().hover : theme.colors().surface, theme.colors().border, roundPx());
        canvas.pushState().setColor(Color.WHITE).drawImage(tex, r[0], r[1], r[2], r[3]).popState();
        return hover && activeId == id && mouseReleased;
    }

    public static void tabs(String[] names, int[] ref) {
        if (names == null || ref == null || ref.length == 0 || canvas == null) return;
        int id = idFor("tabs:" + String.join("|", names));
        float h = itemHeight(), pad = padPx();
        float total = 0f;
        for (String n : names) total += textWidth(n, fontSize()) + pad * 3f;
        float[] r = place(Math.max(h, total), h);
        float x = r[0];
        Theme.Colors c = theme.colors();
        for (int i = 0; i < names.length; i++) {
            float w = textWidth(names[i], fontSize()) + pad * 3f;
            float[] tab = allocRect(x, r[1], w, r[3]);
            boolean hover = inside(tab[0], tab[1], tab[2], tab[3]);
            if (hover) { hoveredAny = true; wantsMouse = true; }
            boolean blocked = isBlocked(id);
            WIDGET_EPOCH.put(id, currentEpoch);
            if (!blocked && hover && mousePressed && !clickConsumed) { ref[0] = i; clickConsumed = true; activeId = id; }
            text(names[i], x + pad, r[1] + Math.max(0f, (h - fontSize()) * 0.5f), fontSize(),
                    ref[0] == i ? c.accent : hover ? c.text : c.muted);
            if (ref[0] == i) {
                canvas.pushState().setColor(c.accent)
                        .fillRect(x + pad, r[1] + r[3] - Math.max(1f, dpi * 2f), w - pad * 2f, Math.max(1f, dpi * 2f)).popState();
            }
            x += w;
        }
    }

    public static void tooltip(String text) { tooltip(lastRect, text); }
    public static void tooltip(float[] rect, String text) {
        pendingTooltip = text;
        tooltipRect = rect == null ? null : rect.clone();
    }

    // ------------------------------------------------------------------ text widgets

    public static void textField(String[] ref) { textField(ref, null, 0f, false); }
    public static void textField(String[] ref, String label) { textField(ref, label, 0f, false); }
    public static void textField(String[] ref, float width) { textField(ref, null, width, false); }
    public static void textArea(String[] ref) { textField(ref, null, 0f, true); }
    public static void textArea(String[] ref, float height) {
        height(height);
        textField(ref, null, 0f, true);
    }

    private static void textField(String[] ref, String label, float width, boolean multiline) {
        if (ref == null || ref.length == 0 || canvas == null) return;
        int id = idFor("text:" + (label == null ? "area:" + multiline : label));
        float size = fontSize(), pad = padPx();
        float h = multiline ? Math.max(itemHeight() * 3f, 72f * dpi) : itemHeight();
        float w = width > 0f ? width * dpi : Math.max(itemHeight() * 6f, 180f * dpi);
        float labelW = label == null ? 0f : textWidth(label, size) + pad;
        float[] r = place(w + labelW, h);
        boolean hover = startInteraction(id, r);
        Theme.Colors c = theme.colors();
        box(r, multiline ? c.track : c.surface, focusId == id ? c.accent : c.border, roundPx());
        if (hover && mousePressed) { focusId = id; wantsKeyboard = true; }
        EditState e = EDITS.computeIfAbsent(id, k -> new EditState());
        if (focusId == id) {
            if (!e.focused) { e.text.setLength(0); e.text.append(ref[0] == null ? "" : ref[0]); e.cursor = e.text.length(); e.focused = true; }
            applyTyping(e, multiline);
            ref[0] = e.text.toString();
        } else if (e.focused) {
            ref[0] = e.text.toString();
            e.focused = false;
        }
        String shown = focusId == id ? e.text.toString() : (ref[0] == null ? "" : ref[0]);
        text(shown, r[0] + pad, r[1] + pad, size, c.text);
        if (label != null) text(label, r[0] - labelW, r[1] + Math.max(0f, (h - size) * 0.5f), size, c.muted);
        if (focusId == id && (Time.elapsed() * 2f) % 2f < 1f) {
            String before = shown.substring(0, Math.min(e.cursor, shown.length()));
            float cx = r[0] + pad + textWidth(before, size);
            float cy = r[1] + pad + (e.cursor > 0 && multiline ? countLines(before) * size * 1.15f : 0f);
            canvas.pushState().setColor(c.accent).fillRect(cx, cy, Math.max(1f, dpi), size).popState();
        }
    }

    private static int countLines(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == '\n') n++;
        return n;
    }

    private static void applyTyping(EditState e, boolean multiline) {
        if (!typedConsumed) {
            List<Integer> chars = Input.typedChars();
            if (chars != null) {
                for (int cp : chars) {
                    if (cp == '\n' || cp == '\r') {
                        if (multiline) insert(e, '\n');
                        else { focusId = 0; break; }
                    } else if (cp == '\b') {
                        backspace(e);
                    } else if (cp == '\t') {
                        insert(e, ' ');
                    } else if (cp > 0) {
                        for (char ch : Character.toChars(cp)) insert(e, ch);
                    }
                }
            }
            typedConsumed = true;
        }
        if (Input.wasKeyPressed(Input.Key.BACKSPACE)) backspace(e);
        if (Input.wasKeyPressed(Input.Key.LEFT)) e.cursor = Math.max(0, e.cursor - 1);
        if (Input.wasKeyPressed(Input.Key.RIGHT)) e.cursor = Math.min(e.text.length(), e.cursor + 1);
        if (multiline && Input.wasKeyPressed(Input.Key.UP)) e.cursor = lineStart(e.text, e.cursor, -1);
        if (multiline && Input.wasKeyPressed(Input.Key.DOWN)) e.cursor = lineStart(e.text, e.cursor, 1);
        if (Input.wasKeyPressed(Input.Key.TAB) && !multiline) focusId = 0;
    }

    private static int lineStart(StringBuilder s, int cursor, int direction) {
        if (direction < 0) {
            int p = s.lastIndexOf("\n", Math.max(0, cursor - 1));
            return p < 0 ? 0 : p;
        }
        int p = s.indexOf("\n", Math.min(s.length(), cursor + 1));
        return p < 0 ? s.length() : p + 1;
    }
    private static void insert(EditState e, char ch) { e.text.insert(e.cursor++, ch); }
    private static void backspace(EditState e) {
        if (e.cursor > 0 && e.text.length() > 0) { e.text.deleteCharAt(--e.cursor); }
    }

    public static void dropdown(String label, String[] ref, String[] options) {
        if (canvas == null || ref == null || ref.length == 0) return;
        int id = idFor("dropdown:" + label);
        float size = fontSize(), pad = padPx(), h = itemHeight();
        float labelW = textWidth(label, size) + pad;
        float[] r = place(Math.max(h * 3f, labelW + h * 3f), h);
        boolean hover = startInteraction(id, r);
        Theme.Colors c = theme.colors();
        box(r, hover ? c.hover : c.surface, c.border, roundPx());
        String current = ref[0] == null ? "" : ref[0];
        text(current, r[0] + pad, r[1] + Math.max(0f, (h - size) * 0.5f), size, c.text);
        text(label, r[0] - labelW, r[1] + Math.max(0f, (h - size) * 0.5f), size, c.muted);
        canvas.pushState().setColor(c.muted)
                .fillTriangle(r[0] + r[2] - pad - h * 0.25f, r[1] + h * 0.42f,
                        r[0] + r[2] - pad, r[1] + h * 0.42f,
                        r[0] + r[2] - pad - h * 0.125f, r[1] + h * 0.62f).popState();
        if (hover && mousePressed) {
            if (popup != null && popup.open && popup.id == id) closePopup();
            else openPopup(id, r[0], r[1] + r[3] + dpi, r[2], options, ref, null);
        }
    }

    public static void dropdown(String[] ref, String[] options) { dropdown("", ref, options); }

    // ------------------------------------------------------------------ layout containers

    public static void panel(String title, float[] rect, Runnable content) {
        if (canvas == null || rect == null || rect.length < 4) return;
        drawContainer(title, rect, content, false);
    }
    public static void panel(String title, float x, float y, float w, float h, Runnable content) {
        panel(title, new float[]{x, y, w, h}, content);
    }

    public static void window(String title, float[] rect, Runnable content) {
        window(title, rect, null, content);
    }
    public static void window(String title, float[] rect, boolean[] openRef, Runnable content) {
        if (canvas == null || rect == null || rect.length < 4) return;
        if (openRef != null && !openRef[0]) return;
        float bar = itemHeight();
        float[] barRect = allocRect(rect[0], rect[1], rect[2], bar);
        int id = idFor("window:" + title);
        boolean hover = inside(barRect[0], barRect[1], barRect[2], barRect[3]);
        if (hover) { hoveredAny = true; wantsMouse = true; }
        if (hover && mousePressed && !clickConsumed) {
            dragId = id; dragOffX = (float) mouseX - rect[0]; dragOffY = (float) mouseY - rect[1]; clickConsumed = true;
        }
        if (dragId == id && mouseDown) {
            rect[0] = (float) mouseX - dragOffX;
            rect[1] = (float) mouseY - dragOffY;
        }
        if (mouseReleased && dragId == id) dragId = 0;
        Theme.Colors c = theme.colors();
        canvas.pushState().setColor(c.shadow).fillRectShadow(rect[0] + dpi * 2f, rect[1] + dpi * 2f,
                rect[2], rect[3], 4f * dpi, 0f, 0f, c.shadow).popState();
        box(rect, c.window, c.border, roundPx());
        box(barRect, c.surface, c.border, roundPx());
        text(title == null ? "" : title, rect[0] + padPx(), rect[1] + Math.max(0f, (bar - fontSize()) * 0.5f), fontSize(), c.text);
        if (openRef != null) {
            float[] close = allocRect(rect[0] + rect[2] - bar, rect[1], bar, bar);
            if (buttonAt(id + 991, close, "x")) { openRef[0] = false; return; }
        }
        drawContainer(null, new float[]{rect[0], rect[1] + bar, rect[2], Math.max(1f, rect[3] - bar)}, content, true);
    }

    public static void scroll(float[] rect, Runnable content) {
        if (canvas == null || rect == null || rect.length < 4) return;
        int id = idFor("scroll:" + rect[0] + ":" + rect[1]);
        ScrollState s = SCROLLS.computeIfAbsent(id, k -> new ScrollState());
        boolean hover = inside(rect[0], rect[1], rect[2], rect[3]);
        if (hover) { hoveredAny = true; wantsMouse = true; }
        if (hover && Input.scroll() != 0.0) {
            s.y -= (float) Input.scroll() * 48f * dpi;
            if (s.y < 0f) s.y = 0f;
        }
        box(rect, theme.colors().panel, theme.colors().border, roundPx());
        float barW = Math.max(4f, 6f * dpi);
        float pad = padPx();
        Layout l = pushLayout(rect[0] + pad, rect[1] + pad,
                Math.max(1f, rect[2] - pad * 2f - barW), Math.max(1f, rect[3] - pad * 2f), LayoutMode.COLUMN);
        l.mouseOffsetY = s.y;
        canvas.pushState().setClip(rect[0] + pad, rect[1] + pad, rect[2] - pad * 2f, rect[3] - pad * 2f);
        canvas.translate(0f, -s.y);
        if (content != null) content.run();
        canvas.popState();
        float contentH = Math.max(l.penY - l.startY, 1f);
        popLayout();
        float viewH = Math.max(1f, rect[3] - pad * 2f);
        float maxScroll = Math.max(0f, contentH - viewH);
        if (s.y > maxScroll) s.y = maxScroll;
        if (maxScroll > 0f) {
            float thumbH = Math.max(12f * dpi, viewH * viewH / contentH);
            float ty = Mathf.clamp(s.y / maxScroll, 0f, 1f) * (viewH - thumbH);
            float sx = rect[0] + rect[2] - pad - barW;
            canvas.pushState().setColor(theme.colors().track)
                    .fillRoundRect(sx, rect[1] + pad, barW, viewH, barW * 0.5f)
                    .setColor(theme.colors().thumb)
                    .fillRoundRect(sx, rect[1] + pad + ty, barW, thumbH, barW * 0.5f).popState();
        }
    }

    public static void group(Runnable content) {
        Layout parent = LAYOUTS[layoutDepth];
        pushLayout(parent.penX, parent.penY, parent.w, parent.h, LayoutMode.COLUMN);
        if (content != null) content.run();
        popLayout();
    }

    public static void row(Runnable content) { layout(LayoutMode.ROW, 1, content); }
    public static void column(Runnable content) { layout(LayoutMode.COLUMN, 1, content); }
    public static void grid(int cols, Runnable content) {
        layout(LayoutMode.GRID, Math.max(1, cols), content);
    }

    private static void layout(LayoutMode mode, int cols, Runnable content) {
        Layout parent = LAYOUTS[layoutDepth];
        Layout l = pushLayout(parent.penX, parent.penY, parent.w, parent.h, mode);
        l.cols = cols;
        l.mouseOffsetY = parent.mouseOffsetY;
        if (content != null) content.run();
        popLayout();
    }

    private static void drawContainer(String title, float[] rect, Runnable content, boolean alreadyBoxed) {
        Theme.Colors c = theme.colors();
        if (!alreadyBoxed) {
            canvas.pushState().setColor(c.shadow)
                    .fillRectShadow(rect[0] + dpi, rect[1] + dpi, rect[2], rect[3], 3f * dpi, 0f, 0f, c.shadow)
                    .popState();
            box(rect, c.panel, c.border, roundPx());
        }
        float top = rect[1];
        if (title != null && !title.isEmpty()) {
            float bar = itemHeight();
            float[] barRect = allocRect(rect[0], rect[1], rect[2], bar);
            box(barRect, c.surface, c.border, roundPx());
            text(title, rect[0] + padPx(), rect[1] + Math.max(0f, (bar - fontSize()) * 0.5f), fontSize(), c.text);
            top += bar;
        }
        float pad = padPx();
        Layout l = pushLayout(rect[0] + pad, top + pad,
                Math.max(1f, rect[2] - pad * 2f), Math.max(1f, rect[1] + rect[3] - top - pad * 2f), LayoutMode.COLUMN);
        canvas.pushState().setClip(rect[0], top, rect[2], Math.max(1f, rect[1] + rect[3] - top));
        if (content != null) content.run();
        canvas.popState();
        popLayout();
    }

    private static boolean buttonAt(int id, float[] r, String text) {
        boolean hover = startInteraction(id, r);
        Theme.Colors c = theme.colors();
        box(r, hover ? c.hover : c.surface, c.border, roundPx());
        if (text != null) thisLabel(text, r);
        return hover && activeId == id && mouseReleased;
    }
    private static void thisLabel(String s, float[] r) {
        text(s, r[0] + (r[2] - textWidth(s, fontSize())) * 0.5f,
                r[1] + Math.max(0f, (r[3] - fontSize()) * 0.5f), fontSize(), theme.colors().text);
    }

    // ------------------------------------------------------------------ popups and menus

    private static void openPopup(int id, float x, float y, float width, String[] items,
                                  String[] value, Consumer<Integer> callback) {
        popup = new Popup();
        popup.id = id; popup.x = x; popup.y = y; popup.width = Math.max(64f * dpi, width);
        popup.itemHeight = itemHeight(); popup.items = items; popup.value = value;
        popup.callback = callback; popup.open = true;
        popupJustOpened = true;
        wantsMouse = true;
    }
    private static void closePopup() { if (popup != null) popup.open = false; }

    private static float[] popupItemRect(int i) {
        return allocRect(popup.x, popup.y + i * popup.itemHeight, popup.width, popup.itemHeight);
    }

    private static void drawPopup() {
        if (!popup.open) { popup = null; return; }
        int count = popup.items == null ? 0 : popup.items.length;
        float h = count * popup.itemHeight;
        Theme.Colors c = theme.colors();
        canvas.pushState().setColor(c.shadow)
                .fillRectShadow(popup.x, popup.y, popup.width, h, 3f * dpi, 0f, 0f, c.shadow).popState();
        box(allocRect(popup.x, popup.y, popup.width, h), c.panel, c.accent, roundPx());
        int hit = -1;
        if (!popupJustOpened && mousePressed) {
            for (int i = 0; i < count; i++) {
                float[] r = popupItemRect(i);
                if (inside(popup.x, popup.y + i * popup.itemHeight, popup.width, popup.itemHeight)) { hit = i; break; }
            }
            if (hit < 0 && !inside(popup.x, popup.y, popup.width, h)) closePopup();
        }
        for (int i = 0; i < count; i++) {
            String item = popup.items[i];
            boolean hover = inside(popup.x, popup.y + i * popup.itemHeight, popup.width, popup.itemHeight);
            if (hover && !popupJustOpened) {
                hoveredAny = true;
                wantsMouse = true;
                canvas.pushState().setColor(c.hover).fillRect(popup.x, popup.y + i * popup.itemHeight, popup.width, popup.itemHeight).popState();
            }
            text(item == null ? "" : item, popup.x + padPx(),
                    popup.y + i * popup.itemHeight + Math.max(0f, (popup.itemHeight - fontSize()) * 0.5f),
                    fontSize(), hover ? c.text : c.muted);
        }
        if (hit >= 0) {
            clickConsumed = true;
            if (popup.value != null && popup.value.length > 0) popup.value[0] = popup.items[hit];
            if (popup.callback != null) popup.callback.accept(hit);
            closePopup();
        }
        popupJustOpened = false;
        if (!popup.open) popup = null;
    }

    public static void menu(String label, String[] items, Consumer<Integer> onSelect) {
        if (canvas == null) return;
        int id = idFor("menu:" + label);
        if (button(label)) openPopup(id, lastRect[0], lastRect[1] + lastRect[3] + dpi,
                Math.max(lastRect[2], 140f * dpi), items, null, onSelect);
    }
    public static void menu(String label, String[] items, String[] shortcuts, Consumer<Integer> onSelect) {
        if (canvas == null || shortcuts == null) { menu(label, items, onSelect); return; }
        String[] decorated = new String[Math.min(items == null ? 0 : items.length, shortcuts.length)];
        for (int i = 0; i < decorated.length; i++) decorated[i] = items[i] + "   " + shortcuts[i];
        menu(label, decorated, onSelect);
    }

    public static void contextMenu(String[] items, Consumer<Integer> onSelect) {
        if (canvas == null) return;
        if (rightPressed) openPopup(idFor("context"), (float) mouseX, (float) mouseY,
                160f * dpi, items, null, onSelect);
    }
    public static boolean isMenuOpen() { return popup != null && popup.open; }

    public static void modal(String title, float[] rect, Runnable content) {
        if (canvas == null || rect == null || rect.length < 4) return;
        int parentEpoch = currentEpoch;
        currentEpoch = ++epochCounter;
        modalDepth++;
        Theme.Colors c = theme.colors();
        canvas.pushState().setColor(c.overlay).fillRect(0f, 0f, viewW, viewH).popState();
        drawContainer(title, rect, content, false);
        modalDepth--;
        currentEpoch = parentEpoch;
    }
    public static void modal(String title, Runnable content) {
        float w = Math.min(viewW - 40f * dpi, 420f * dpi);
        float h = Math.min(viewH - 40f * dpi, 240f * dpi);
        modal(title, new float[]{(viewW - w) * 0.5f, (viewH - h) * 0.5f, w, h}, content);
    }

    public static void toast(String text, float seconds) {
        Toast t = new Toast();
        t.text = text == null ? "" : text;
        t.total = Math.max(0.1f, seconds);
        t.remaining = t.total;
        TOASTS.add(t);
    }
    public static void toast(String text) { toast(text, 3f); }

    private static void drawToasts() {
        if (TOASTS.isEmpty()) return;
        float size = fontSize(), pad = padPx(), w = 260f * dpi, h = itemHeight() + pad;
        float y = viewH - (h + pad) * TOASTS.size() - pad;
        Theme.Colors c = theme.colors();
        canvas.pushState();
        for (Toast t : TOASTS) {
            float a = Mathf.clamp(t.remaining / Math.min(0.5f, t.total), 0f, 1f);
            canvas.setAlpha(a);
            box(allocRect(viewW - w - pad, y, w, h), c.panel, c.accent, roundPx());
            text(t.text, viewW - w, y + Math.max(0f, (h - size) * 0.5f), size, c.text);
            y += h + pad;
        }
        canvas.popState();
    }

    private static void drawTooltip() {
        if (pendingTooltip == null || pendingTooltip.isEmpty() || tooltipRect == null) return;
        if (!inside(tooltipRect[0], tooltipRect[1], tooltipRect[2], tooltipRect[3])) return;
        float size = fontSize(), pad = padPx();
        float w = textWidth(pendingTooltip, size) + pad * 2f;
        float h = size + pad;
        float x = Mathf.clamp((float) mouseX + pad, 0f, Math.max(0f, viewW - w));
        float y = Mathf.clamp((float) mouseY + pad, 0f, Math.max(0f, viewH - h));
        Theme.Colors c = theme.colors();
        canvas.pushState().setColor(c.shadow).fillRectShadow(x, y, w, h, 2f * dpi, 0f, 0f, c.shadow).popState();
        box(allocRect(x, y, w, h), c.window, c.border, roundPx() * 0.5f);
        text(pendingTooltip, x + pad, y + pad * 0.5f, size, c.text);
    }

    public static int dialog(String title, String message, String... buttons) {
        if (canvas == null) return -1;
        String[] items = buttons == null || buttons.length == 0 ? new String[]{"OK"} : buttons;
        float w = Math.min(viewW - 40f * dpi, 400f * dpi);
        float h = Math.min(viewH - 40f * dpi, 180f * dpi);
        int[] res = {-1};
        boolean[] closed = {false};
        modal(title, new float[]{(viewW - w) * 0.5f, (viewH - h) * 0.5f, w, h}, () -> {
            if (closed[0]) return;
            float pad = padPx();
            text(message == null ? "" : message, (viewW - w) * 0.5f + pad,
                    (viewH - h) * 0.5f + itemHeight() + pad, fontSize(), theme.colors().text);
            spacer(h - itemHeight() * 2f - pad);
            row(() -> {
                for (int i = 0; i < items.length; i++) {
                    final int idx = i;
                    if (button(items[i])) { res[0] = idx; closed[0] = true; }
                }
            });
        });
        return res[0];
    }

    // ------------------------------------------------------------------ editors

    public static void colorPicker(float[] ref) {
        if (ref == null || ref.length < 3 || canvas == null) return;
        float size = fontSize(), pad = padPx(), h = itemHeight();
        float[] r = place(Math.max(h * 5f, 180f * dpi), h);
        Color c = new Color(ref[0], ref[1], ref[2], ref.length > 3 ? ref[3] : 1f);
        canvas.pushState().setColor(c).fillRoundRect(r[0], r[1], h, r[3], roundPx()).popState();
        float each = Math.max(80f * dpi, (r[2] - h - pad) / (ref.length > 3 ? 4f : 3f));
        String[] names = {"R", "G", "B", "A"};
        for (int i = 0; i < Math.min(4, ref.length); i++) {
            float[] one = {ref[i]};
            width(each); height(h);
            slider(names[i], one, 0f, 1f);
            ref[i] = one[0];
        }
        // The swatch occupies the first row; the channel sliders follow below it.
        tooltip(r, String.format("#%02X%02X%02X", (int) (ref[0] * 255), (int) (ref[1] * 255), (int) (ref[2] * 255)));
    }

    public static void vec3Field(float[] ref) {
        if (ref == null || ref.length < 3 || canvas == null) return;
        String[] axes = {"X", "Y", "Z"};
        for (int i = 0; i < 3 && i < ref.length; i++) {
            float[] one = {ref[i]};
            slider(axes[i], one, -10f, 10f);
            ref[i] = one[0];
        }
    }
    public static void vec3Field(Vec3 ref) {
        if (ref == null) return;
        float[] xyz = {ref.x, ref.y, ref.z};
        vec3Field(xyz);
        ref.x = xyz[0]; ref.y = xyz[1]; ref.z = xyz[2];
    }

    /** Reflection-based property editor. Primitive fields use sliders, references use text/color
     *  fields; public and private declared fields are both considered (module access errors are
     *  reported as labels rather than thrown). */
    public static void inspector(Object object) {
        if (object == null) { label("(null)"); return; }
        for (Field f : object.getClass().getDeclaredFields()) {
            int mods = f.getModifiers();
            if (Modifier.isStatic(mods) || Modifier.isTransient(mods) || f.isSynthetic()) continue;
            try {
                f.setAccessible(true);
                Object v = f.get(object);
                Class<?> t = f.getType();
                if (v instanceof boolean[] arr) { boolean[] one = {arr.length > 0 && arr[0]}; checkbox(f.getName(), one); if (arr.length > 0) arr[0] = one[0]; }
                else if (v instanceof float[] arr) { slider(f.getName(), arr, -10f, 10f); }
                else if (v instanceof int[] arr) { sliderInt(f.getName(), arr, -100, 100); }
                else if (v instanceof String[] arr) { textField(arr, f.getName()); }
                else if (t == boolean.class || v instanceof Boolean) {
                    boolean[] one = {v == null ? false : (Boolean) v};
                    checkbox(f.getName(), one); f.setBoolean(object, one[0]);
                } else if (t == float.class || v instanceof Float) {
                    float[] one = {v == null ? 0f : ((Number) v).floatValue()};
                    slider(f.getName(), one, -10f, 10f); f.setFloat(object, one[0]);
                } else if (t == int.class || v instanceof Integer) {
                    int[] one = {v == null ? 0 : ((Number) v).intValue()};
                    sliderInt(f.getName(), one, -100, 100); f.setInt(object, one[0]);
                } else if (t == double.class || v instanceof Double) {
                    float[] one = {v == null ? 0f : ((Number) v).floatValue()};
                    slider(f.getName(), one, -10f, 10f); f.setDouble(object, one[0]);
                } else if (v instanceof String) {
                    String[] one = {(String) v};
                    textField(one, f.getName()); f.set(object, one[0]);
                } else if (v instanceof Color col) {
                    float[] rgba = {col.r, col.g, col.b, col.a};
                    colorPicker(rgba);
                    col.r = rgba[0]; col.g = rgba[1]; col.b = rgba[2]; col.a = rgba[3];
                } else if (v instanceof Vec3 vec) {
                    float[] xyz = {vec.x, vec.y, vec.z};
                    vec3Field(xyz);
                    vec.x = xyz[0]; vec.y = xyz[1]; vec.z = xyz[2];
                } else {
                    label(f.getName() + ": " + String.valueOf(v));
                }
            } catch (IllegalAccessException | RuntimeException ex) {
                label(f.getName() + ": <inaccessible>");
            }
        }
    }
}

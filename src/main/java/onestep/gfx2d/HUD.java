package onestep.gfx2d;

import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.core.Time;
import onestep.math.Color;
import onestep.math.Mathf;
import onestep.math.Vec2;

import java.util.ArrayList;
import java.util.List;

/**
 * Ready-made heads-up-display widgets. Every method works on the canvas passed in, or on the
 * canvas currently owned by {@link Ui}. HUD state is limited to a small notification queue;
 * there are no Vulkan or window-system dependencies.
 */
public final class HUD {
    public enum CrosshairStyle { CROSS, DOT, CIRCLE, T_SHAPE, PLUS }

    private static final class Notice {
        String text;
        float remaining, total;
    }
    private static final List<Notice> NOTICES = new ArrayList<>();

    private HUD() { }

    private static Canvas target(Canvas c) { return c != null ? c : Ui.canvas(); }
    private static float dpi() { return Ui.dpiScale(); }
    private static float fontSize() { return Ui.theme().fontSize() * dpi(); }
    private static Theme.Colors colors() { return Ui.theme().colors(); }

    // ------------------------------------------------------------------ health

    public static void healthBar(float value, float max) {
        healthBar(null, 16f * dpi(), 16f * dpi(), 220f * dpi(), 18f * dpi(), value, max);
    }
    public static void healthBar(float[] rect, float value, float max) {
        healthBar(null, rect, value, max);
    }
    public static void healthBar(float[] rect, float[] ref, float max) {
        healthBar(null, rect, ref == null || ref.length == 0 ? 0f : ref[0], max);
    }
    public static void healthBar(Canvas c, float[] rect, float value, float max) {
        if (rect == null || rect.length < 4) return;
        healthBar(c, rect[0], rect[1], rect[2], rect[3], value, max);
    }
    public static void healthBar(Canvas c, float[] rect, float[] ref, float max) {
        healthBar(c, rect, ref == null || ref.length == 0 ? 0f : ref[0], max);
    }
    public static void healthBar(Canvas c, float x, float y, float w, float h,
                                 float value, float max) {
        Canvas g = target(c);
        if (g == null) return;
        Theme.Colors pal = colors();
        float t = max <= 0f ? 0f : Mathf.saturate(value / max);
        g.pushState().setStroke(Math.max(1f, dpi()));
        g.setColor(pal.track).fillRoundRect(x, y, w, h, h * 0.25f);
        g.setColor(pal.danger.lerp(pal.success, t)).fillRoundRect(x, y, Math.max(0f, w * t), h, h * 0.25f);
        g.setColor(pal.border).drawRoundRect(x, y, w, h, h * 0.25f);
        g.popState();
        String label = Math.round(value) + " / " + Math.round(max);
        Text.draw(g, label, x + h * 0.35f, y + Math.max(0f, (h - fontSize()) * 0.5f),
                fontSize(), pal.text, Ui.theme().font());
    }

    // ------------------------------------------------------------------ hotbar

    public static void hotbar(int slots, int selected, Texture[] icons) {
        hotbar(null, 0.5f, 1f, slots, selected, icons);
    }
    public static void hotbar(Canvas c, float x, float y, int slots, int selected, Texture[] icons) {
        hotbar(c, x, y, slots, selected, icons, 48f * dpi());
    }
    public static void hotbar(Canvas c, float x, float y, int slots, int selected,
                              Texture[] icons, float cell) {
        Canvas g = target(c);
        if (g == null || slots <= 0) return;
        hotbarImpl(g, x, y, slots, selected, icons, null, cell);
    }
    public static void hotbar(Canvas c, float x, float y, int slots, int selected,
                              TextureRegion[] icons, float cell) {
        Canvas g = target(c);
        if (g == null || slots <= 0) return;
        hotbarImpl(g, x, y, slots, selected, null, icons, cell);
    }
    public static void hotbar(float[] rect, int slots, int[] selected, Texture[] icons) {
        Canvas g = target(null);
        if (g == null || rect == null || rect.length < 4) return;
        float cell = Math.min(rect[2] / Math.max(1, slots), rect[3]);
        hotbarImpl(g, rect[0], rect[1], slots, selected == null || selected.length == 0 ? -1 : selected[0],
                icons, null, cell);
    }

    private static void hotbarImpl(Canvas g, float x, float y, int slots, int selected,
                                   Texture[] textures, TextureRegion[] regions, float cell) {
        Theme.Colors pal = colors();
        float gap = 4f * dpi();
        float width = slots * (cell + gap);
        g.pushState().setColor(pal.overlay).fillRoundRect(x - gap, y - gap, width + gap * 2f, cell + gap * 2f, 4f * dpi());
        for (int i = 0; i < slots; i++) {
            float sx = x + i * (cell + gap);
            boolean active = i == selected;
            g.setColor(active ? pal.accent : pal.surface).fillRoundRect(sx, y, cell, cell, 3f * dpi());
            g.setColor(active ? pal.accentText : pal.border).drawRoundRect(sx, y, cell, cell, 3f * dpi());
            Texture tex = textures != null && i < textures.length ? textures[i] : null;
            TextureRegion reg = regions != null && i < regions.length ? regions[i] : null;
            if (tex != null) g.drawImage(tex, sx + cell * 0.1f, y + cell * 0.1f, cell * 0.8f, cell * 0.8f);
            else if (reg != null) g.drawImage(reg, sx + cell * 0.1f, y + cell * 0.1f, cell * 0.8f, cell * 0.8f);
            Text.draw(g, Integer.toString(i + 1), sx + cell * 0.08f, y + cell * 0.78f,
                    fontSize() * 0.65f, active ? pal.accentText : pal.muted, Ui.theme().font());
        }
        g.popState();
    }

    // ------------------------------------------------------------------ crosshair

    public static void crosshair(int style) { crosshair(null, style); }
    public static void crosshair(String style) { crosshair(null, style); }
    public static void crosshair(Canvas c, String style) {
        int s = switch (style == null ? "" : style.toLowerCase()) {
            case "dot" -> 1;
            case "circle" -> 2;
            case "t", "t_shape", "tshape" -> 3;
            case "plus" -> 4;
            default -> 0;
        };
        crosshair(c, s);
    }
    public static void crosshair(CrosshairStyle style) { crosshair(null, style); }
    public static void crosshair(Canvas c, CrosshairStyle style) {
        crosshair(c, style == null ? 0 : style.ordinal());
    }
    public static void crosshair(Canvas c, int style) {
        Canvas g = target(c);
        if (g == null) return;
        crosshair(g, Ui.viewportWidth() * 0.5f, Ui.viewportHeight() * 0.5f, style);
    }
    public static void crosshair(Canvas c, float x, float y, int style) {
        Canvas g = target(c);
        if (g == null) return;
        float r = 7f * dpi(), arm = 4f * dpi();
        g.pushState().setColor(Color.WHITE).setStroke(Math.max(1f, 1.6f * dpi()));
        switch ((int) Mathf.clamp(style, 0, 4)) {
            case 1 -> g.fillCircle(x, y, Math.max(1f, 1.5f * dpi()));
            case 2 -> g.drawCircle(x, y, r);
            case 3 -> {
                g.drawLine(x - r, y, x - arm, y);
                g.drawLine(x + arm, y, x + r, y);
                g.drawLine(x, y, x, y + r);
            }
            case 4 -> {
                g.drawLine(x - r, y, x + r, y);
                g.drawLine(x, y - r, x, y + r);
            }
            default -> {
                g.drawLine(x - r, y - r, x - arm, y - arm);
                g.drawLine(x + arm, y + arm, x + r, y + r);
                g.drawLine(x + arm, y - arm, x + r, y - r);
                g.drawLine(x - r, y + arm, x - arm, y + arm);
            }
        }
        g.popState();
    }

    // ------------------------------------------------------------------ compass

    public static void compass(float headingRadians) { compass(null, 0f, 0f, 260f * dpi(), headingRadians, null); }
    public static void compass(Canvas c, float x, float y, float w, float headingRadians) {
        compass(c, x, y, w, headingRadians, null);
    }
    public static void compass(float[] rect, float headingRadians, String[] labels) {
        compass(null, rect == null ? 0f : rect[0], rect == null ? 0f : rect[1],
                rect == null ? 260f * dpi() : rect[2], headingRadians, labels);
    }
    public static void compass(Canvas c, float x, float y, float w, float headingRadians, String[] labels) {
        Canvas g = target(c);
        if (g == null) return;
        String[] marks = labels == null || labels.length == 0
                ? new String[]{"N", "E", "S", "W"} : labels;
        float h = itemHeight();
        Theme.Colors pal = colors();
        float span = w / Math.max(1, marks.length);
        float center = x + w * 0.5f;
        g.pushState().setClip(x, y, w, h).setColor(pal.overlay).fillRoundRect(x, y, w, h, h * 0.2f);
        for (int i = 0; i < marks.length; i++) {
            float dir = i * Mathf.TAU / marks.length;
            float diff = Mathf.angleDiff(headingRadians, dir);
            float px = center + diff / Mathf.TAU * w;
            float alpha = Mathf.saturate(1f - Math.abs(diff) / (Mathf.PI * 0.75f));
            g.setColor(pal.text.withAlpha(alpha));
            Text.draw(g, marks[i], px - span * 0.3f, y + Math.max(0f, (h - fontSize()) * 0.5f),
                    fontSize(), pal.text.withAlpha(alpha), Ui.theme().font());
        }
        g.setColor(pal.accent).setStroke(Math.max(1f, dpi() * 2f))
                .drawLine(center, y + h - 3f * dpi(), center, y + h);
        g.popState();
    }
    private static float itemHeight() { return Math.max(22f * dpi(), fontSize() * 1.5f); }

    // ------------------------------------------------------------------ minimap

    public static void minimap(Texture map, Vec2 player, Vec2 center, float zoom) {
        minimap(null, 0f, 0f, 140f * dpi(), map, player, center, zoom);
    }
    public static void minimap(Canvas c, float[] rect, Texture map, Vec2 player, Vec2 center, float zoom) {
        if (rect == null || rect.length < 4) return;
        minimap(c, rect[0], rect[1], Math.min(rect[2], rect[3]), map, player, center, zoom);
    }
    /** Draws a texture-backed minimap. True world-geometry capture needs the M4 render pipeline;
     *  here the caller supplies an already-rendered {@code map} texture. */
    public static void minimap(Canvas c, float x, float y, float size, Texture map,
                               Vec2 player, Vec2 center, float zoom) {
        Canvas g = target(c);
        if (g == null || size <= 0f) return;
        Theme.Colors pal = colors();
        g.pushState().setClip(x, y, size, size).setColor(pal.track).fillRect(x, y, size, size);
        if (map != null && map.loaded()) {
            float z = zoom <= 0f ? 1f : zoom;
            float cx = center == null ? 0f : center.x, cy = center == null ? 0f : center.y;
            float tw = size * z, th = size * z;
            g.drawImage(map, x + size * 0.5f - tw * 0.5f - cx * z,
                    y + size * 0.5f - th * 0.5f - cy * z, tw, th);
        }
        if (player != null) {
            float px = x + size * 0.5f + (player.x - (center == null ? 0f : center.x)) * zoom;
            float py = y + size * 0.5f + (player.y - (center == null ? 0f : center.y)) * zoom;
            g.setColor(pal.accent).fillCircle(px, py, Math.max(2f, 3f * dpi()));
        }
        g.popState();
        g.pushState().setColor(pal.border).setStroke(Math.max(1f, 2f * dpi()))
                .drawCircle(x + size * 0.5f, y + size * 0.5f, size * 0.5f).popState();
    }

    // ------------------------------------------------------------------ notifications

    /** Queues a notification and advances the queue clock; draw it with {@link #drawNotifications}. */
    public static void notification(String text, float seconds) {
        Notice n = new Notice();
        n.text = text == null ? "" : text;
        n.total = Math.max(0.1f, seconds);
        n.remaining = n.total;
        NOTICES.add(n);
        float dt = Time.unscaledDelta() > 0f ? Time.unscaledDelta() : 1f / 60f;
        for (int i = NOTICES.size() - 1; i >= 0; i--) {
            NOTICES.get(i).remaining -= dt;
            if (NOTICES.get(i).remaining <= 0f) NOTICES.remove(i);
        }
    }
    public static void clearNotifications() { NOTICES.clear(); }

    /** Draws the queued notifications in the top-right corner. */
    public static void drawNotifications(Canvas c, float x, float y) {
        Canvas g = target(c);
        if (g == null) return;
        float w = 240f * dpi(), h = itemHeight(), pad = 6f * dpi();
        Theme.Colors pal = colors();
        for (int i = 0; i < NOTICES.size(); i++) {
            Notice n = NOTICES.get(i);
            float a = Mathf.clamp(n.remaining / Math.min(0.4f, n.total), 0f, 1f);
            g.pushState().setAlpha(a);
            g.setColor(pal.panel).fillRoundRect(x, y + i * (h + pad), w, h, 4f * dpi());
            g.setColor(pal.accent).drawRoundRect(x, y + i * (h + pad), w, h, 4f * dpi());
            Text.draw(g, n.text, x + pad, y + i * (h + pad) + Math.max(0f, (h - fontSize()) * 0.5f),
                    fontSize(), pal.text, Ui.theme().font());
            g.popState();
        }
    }

    /** One-shot notification draw with an explicit fade (1 = fully visible). */
    public static void notification(Canvas c, String text, float x, float y, float remaining, float total) {
        Canvas g = target(c);
        if (g == null) return;
        float w = Math.max(60f * dpi(), text == null ? 0f : textWidth(g, text) + 20f * dpi());
        float h = itemHeight();
        float a = total <= 0f ? 1f : Mathf.clamp(remaining / total, 0f, 1f);
        Theme.Colors pal = colors();
        g.pushState().setAlpha(a).setColor(pal.panel).fillRoundRect(x, y, w, h, 4f * dpi())
                .setColor(pal.accent).drawRoundRect(x, y, w, h, 4f * dpi()).popState();
        Text.draw(g, text == null ? "" : text, x + 8f * dpi(),
                y + Math.max(0f, (h - fontSize()) * 0.5f), fontSize(), pal.text, Ui.theme().font());
    }
    private static float textWidth(Canvas g, String s) {
        return Text.measure(g, s, fontSize(), Ui.theme().font()).x;
    }
}

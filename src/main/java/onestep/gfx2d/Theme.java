package onestep.gfx2d;

import onestep.assets.Font;
import onestep.math.Color;
import onestep.math.Mathf;

/**
 * Immutable style snapshot for the immediate-mode UI. A theme is plain CPU state: it owns no
 * GPU resources, so it can be created and queried without a Vulkan context. The optional
 * {@link Font} is only needed to render glyphs through {@link Canvas}; {@code Text} falls back
 * to its built-in bitmap glyphs when a canvas has no font set.
 */
public final class Theme {
    /** Named palette used by every UI widget. Colors are sRGB and may be shared safely. */
    public static final class Colors {
        public final Color window;
        public final Color panel;
        public final Color surface;
        public final Color border;
        public final Color text;
        public final Color muted;
        public final Color accent;
        public final Color accentText;
        public final Color hover;
        public final Color active;
        public final Color track;
        public final Color thumb;
        public final Color danger;
        public final Color warning;
        public final Color success;
        public final Color shadow;
        public final Color overlay;

        /** Derives the secondary colors from the seven primary ones. */
        public Colors(Color window, Color panel, Color surface, Color border,
                      Color text, Color muted, Color accent) {
            this(window, panel, surface, border, text, muted, accent,
                    null, null, null, null, null, null, null, null, null, null);
        }

        /** Full constructor; a {@code null} entry selects a sensible derived default. */
        public Colors(Color window, Color panel, Color surface, Color border,
                      Color text, Color muted, Color accent, Color accentText,
                      Color hover, Color active, Color track, Color thumb,
                      Color danger, Color warning, Color success, Color shadow,
                      Color overlay) {
            this.window = or(window, Color.hex("#161921"));
            this.panel = or(panel, Color.hex("#1e222c"));
            this.surface = or(surface, Color.hex("#292e3a"));
            this.border = or(border, Color.hex("#3a4152"));
            this.text = or(text, Color.hex("#e8ecf4"));
            this.muted = or(muted, Color.hex("#98a2b6"));
            this.accent = or(accent, Color.hex("#4c8dff"));
            float lum = 0.2126f * this.accent.r + 0.7152f * this.accent.g + 0.0722f * this.accent.b;
            this.accentText = or(accentText, lum > 0.55f ? Color.BLACK : Color.WHITE);
            this.hover = or(hover, this.accent.withAlpha(0.20f));
            this.active = or(active, this.accent.withAlpha(0.38f));
            this.track = or(track, Color.hex("#11141b"));
            this.thumb = or(thumb, this.accent);
            this.danger = or(danger, Color.hex("#e55353"));
            this.warning = or(warning, Color.hex("#e5b553"));
            this.success = or(success, Color.hex("#54c76a"));
            this.shadow = or(shadow, new Color(0f, 0f, 0f, 0.55f));
            this.overlay = or(overlay, new Color(0f, 0f, 0f, 0.60f));
        }

        public static Colors dark() {
            return new Colors(Color.hex("#161921"), Color.hex("#1e222c"), Color.hex("#292e3a"),
                    Color.hex("#3a4152"), Color.hex("#e8ecf4"), Color.hex("#98a2b6"),
                    Color.hex("#4c8dff"));
        }

        public static Colors light() {
            return new Colors(Color.hex("#e9edf5"), Color.hex("#f7f9fc"), Color.hex("#e1e6f0"),
                    Color.hex("#c3cad8"), Color.hex("#1c2230"), Color.hex("#5c6678"),
                    Color.hex("#2f6fdf"));
        }

        public Colors withAccent(Color c) {
            return new Colors(window, panel, surface, border, text, muted,
                    c == null ? accent : c, accentText, hover, active, track, thumb,
                    danger, warning, success, shadow, overlay);
        }

        private static Color or(Color c, Color fallback) { return c == null ? fallback : c; }
    }

    private Font font;
    private Colors colors = Colors.dark();
    private float rounding = 6f;
    private float spacing = 6f;
    private float padding = 8f;
    private float fontSize = 15f;
    private float border = 1f;
    private float itemHeight = 26f;

    private Theme() { }

    public static Theme create() { return new Theme(); }
    public static Theme dark() { return create().colors(Colors.dark()); }
    public static Theme light() { return create().colors(Colors.light()); }

    public Theme font(Font f) { this.font = f; return this; }
    public Theme colors(Colors c) { if (c != null) this.colors = c; return this; }

    /** Convenience overload for the four colors most games want to customize. */
    public Theme colors(Color background, Color panel, Color text, Color accent) {
        Colors old = this.colors;
        this.colors = new Colors(background, panel, old.surface, old.border, text, old.muted,
                accent, old.accentText, null, null, old.track, null,
                old.danger, old.warning, old.success, old.shadow, old.overlay);
        return this;
    }

    public Theme rounding(float px) { this.rounding = Mathf.clamp(px, 0f, 64f); return this; }
    public Theme spacing(float px) { this.spacing = Mathf.clamp(px, 0f, 64f); return this; }
    public Theme padding(float px) { this.padding = Mathf.clamp(px, 0f, 64f); return this; }
    public Theme fontSize(float px) { this.fontSize = Mathf.clamp(px, 6f, 96f); return this; }
    public Theme border(float px) { this.border = Mathf.clamp(px, 0f, 16f); return this; }
    public Theme itemHeight(float px) { this.itemHeight = Mathf.clamp(px, 12f, 128f); return this; }

    public Font font() { return font; }
    public Colors colors() { return colors; }
    public float rounding() { return rounding; }
    public float spacing() { return spacing; }
    public float padding() { return padding; }
    public float fontSize() { return fontSize; }
    public float border() { return border; }
    public float itemHeight() { return itemHeight; }

    public Theme copy() {
        Theme t = new Theme();
        t.font = font; t.colors = colors; t.rounding = rounding; t.spacing = spacing;
        t.padding = padding; t.fontSize = fontSize; t.border = border; t.itemHeight = itemHeight;
        return t;
    }
}

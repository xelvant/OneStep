package onestep.gfx2d;

import onestep.assets.Font;
import onestep.core.Time;
import onestep.math.Color;
import onestep.math.Mathf;
import onestep.math.Vec2;

/**
 * Small text-effect toolkit built strictly on {@link Canvas}. Every effect is evaluated on the
 * CPU and emitted as normal batched quads, so it works on an offscreen canvas, in a headless
 * test, or on the screen overlay. If no {@link Font} is available the drawing methods use the
 * built-in 5x7 bitmap glyphs instead of silently drawing nothing.
 */
public final class Text {
    // ------------------------------------------------------------------ bitmap fallback
    private static final String CHARS = " 0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ.,:;!?-+*/()[]+=*#%\"'<>|@&^~$";
    private static final String[] GLYPHS = {
        "00000/00000/00000/00000/00000/00000/00000", // space
        "01110/10001/10011/10101/11001/10001/01110", // 0
        "00100/01100/00100/00100/00100/00100/01110", // 1
        "01110/10001/00001/00010/00100/01000/11111", // 2
        "11111/00010/00100/00010/00001/10001/01110", // 3
        "00010/00110/01010/10010/11111/00010/00010", // 4
        "11111/10000/11110/00001/00001/10001/01110", // 5
        "00110/01000/10000/11110/10001/10001/01110", // 6
        "11111/00001/00010/00100/01000/01000/01000", // 7
        "01110/10001/10001/01110/10001/10001/01110", // 8
        "01110/10001/10001/01111/00001/00010/01100", // 9
        "01110/10001/10001/11111/10001/10001/10001", // A
        "11110/10001/10001/11110/10001/10001/11110", // B
        "01110/10001/10000/10000/10000/10001/01110", // C
        "11110/10001/10001/10001/10001/10001/11110", // D
        "11111/10000/10000/11110/10000/10000/11111", // E
        "11111/10000/10000/11110/10000/10000/10000", // F
        "01110/10001/10000/10111/10001/10001/01110", // G
        "10001/10001/10001/11111/10001/10001/10001", // H
        "01110/00100/00100/00100/00100/00100/01110", // I
        "00111/00010/00010/00010/00010/10010/01100", // J
        "10001/10010/10100/11000/10100/10010/10001", // K
        "10000/10000/10000/10000/10000/10000/11111", // L
        "10001/11011/10101/10101/10001/10001/10001", // M
        "10001/11001/10101/10011/10001/10001/10001", // N
        "01110/10001/10001/10001/10001/10001/01110", // O
        "11110/10001/10001/11110/10000/10000/10000", // P
        "01110/10001/10001/10001/10101/10010/01101", // Q
        "11110/10001/10001/11110/10100/10010/10001", // R
        "01111/10000/10000/01110/00001/00001/11110", // S
        "11111/00100/00100/00100/00100/00100/00100", // T
        "10001/10001/10001/10001/10001/10001/01110", // U
        "10001/10001/10001/10001/10001/01010/00100", // V
        "10001/10001/10001/10101/10101/11011/10001", // W
        "10001/10001/01010/00100/01010/10001/10001", // X
        "10001/10001/01010/00100/00100/00100/00100", // Y
        "11111/00001/00010/00100/01000/10000/11111", // Z
        "00000/00000/00000/00000/00000/01100/01100", // .
        "00000/00000/00000/00000/01100/01100/00100", // ,
        "00000/01100/01100/00000/01100/01100/00000", // :
        "00000/01100/01100/00000/01100/01100/01000", // ;
        "00100/00100/00100/00100/00100/00000/00100", // !
        "01110/10001/00001/00010/00100/00000/00100", // ?
        "00000/00000/00000/11111/00000/00000/00000", // -
        "00000/00000/00000/00000/00000/00000/11111", // _
        "00001/00001/00010/00100/01000/10000/10000", // /
        "00010/00100/01000/01000/01000/00100/00010", // (
        "01000/00100/00010/00010/00010/00100/01000", // )
        "01110/01000/01000/01000/01000/01000/01110", // [
        "01110/00010/00010/00010/00010/00010/01110", // ]
        "00000/00100/00100/11111/00100/00100/00000", // +
        "00000/00000/11111/00000/11111/00000/00000", // =
        "00000/10101/01110/11111/01110/10101/00000", // *
        "01010/01010/11111/01010/11111/01010/01010", // #
        "11001/11010/00010/00100/01000/01011/10011", // %
        "01010/01010/00000/00000/00000/00000/00000", // "
        "00100/00100/00000/00000/00000/00000/00000", // '
        "01000/00100/00010/00001/00010/00100/01000", // >
        "00010/00100/01000/10000/01000/00100/00010", // <
        "00100/00100/00100/00100/00100/00100/00100", // |
        "01110/10001/10111/10101/10111/10000/01110", // @
        "01100/10010/10100/01000/10101/10010/01101", // &
        "00100/01010/10001/00000/00000/00000/00000", // ^
        "00000/00000/01001/10110/00000/00000/00000", // ~
        "00100/01111/10100/01110/00101/11110/00100"  // $
    };
    private static final int QUESTION_INDEX = CHARS.indexOf('?');
    private static final float BITMAP_ADVANCE = 6f / 7f;

    private Text() { }

    /** Draws with the canvas font when present, otherwise with the built-in bitmap glyphs. */
    public static void draw(Canvas c, String text, float x, float y, float size, Color color) {
        draw(c, text, x, y, size, color, null);
    }

    public static void draw(Canvas c, String text, float x, float y, float size,
                            Color color, Font font) {
        if (c == null || text == null || text.isEmpty()) return;
        c.pushState();
        if (font != null) c.setFont(font);
        if (c.font() != null) {
            c.setFontSize(size).setBaseline(Canvas.Baseline.TOP)
             .setColor(color == null ? Color.WHITE : color).drawString(text, x, y);
        } else {
            drawBitmap(c, text, x, y, size, color == null ? Color.WHITE : color);
        }
        c.popState();
    }

    /** Width/height in canvas units, matching {@link #draw}. */
    public static Vec2 measure(Canvas c, String text, float size) { return measure(c, text, size, null); }

    public static Vec2 measure(Canvas c, String text, float size, Font font) {
        if (text == null || text.isEmpty()) return new Vec2(0f, size * 1.15f);
        if (c != null) {
            c.pushState();
            if (font != null) c.setFont(font);
            if (c.font() != null) {
                c.setFontSize(size);
                Vec2 m = c.measureString(text);
                c.popState();
                return m;
            }
            c.popState();
        }
        int lines = 1;
        float max = 0f, line = 0f;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\n') { lines++; line = 0f; continue; }
            line += size * BITMAP_ADVANCE;
            if (line > max) max = line;
        }
        return new Vec2(max, lines * size * 1.15f);
    }

    private static void drawBitmap(Canvas c, String text, float x, float y, float size, Color color) {
        c.setColor(color);
        float px = Math.max(0.5f, size / 7f);
        float penX = x, penY = y;
        float cell = px * 0.92f;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\n') { penX = x; penY += size * 1.15f; continue; }
            if (ch == '\t') { penX += px * 6f; continue; }
            int idx = CHARS.indexOf(Character.toUpperCase(ch));
            String glyph = GLYPHS[idx < 0 ? QUESTION_INDEX : idx];
            int pos = 0;
            for (int row = 0; row < 7; row++) {
                for (int col = 0; col < 5; col++) {
                    if (glyph.charAt(pos++) == '1')
                        c.fillRect(penX + col * px, penY + row * px, cell, cell);
                }
                if (row < 6 && glyph.charAt(pos++) != '/') pos--; // tolerate malformed rows
            }
            penX += px * 6f;
        }
    }

    // ------------------------------------------------------------------ effects

    private String text;
    private float cps = 40f;
    private float time;
    private boolean explicitTime;
    private Color from = Color.WHITE, to = Color.WHITE;
    private float amplitude = 4f, frequency = 2f;
    private boolean useTypewriter, useGradient, useWave;
    private String visibleCache = "";
    private int visibleCount = -1;
    private final char[] oneChar = new char[1];

    /** Reveals {@code text} at {@code cps} characters per second. */
    public static Text typewriter(String text, float cps) {
        Text t = new Text();
        t.text = text == null ? "" : text;
        t.cps = Math.max(0f, cps);
        t.useTypewriter = true;
        return t;
    }

    /** Draws each character with a color interpolated from {@code from} to {@code to}. */
    public static Text gradient(String text, Color from, Color to) {
        Text t = new Text();
        t.text = text == null ? "" : text;
        t.from = from == null ? Color.WHITE : from;
        t.to = to == null ? t.from : to;
        t.useGradient = true;
        return t;
    }

    /** Offsets each character vertically with a sine wave ({@code frequency} cycles per line). */
    public static Text wave(String text, float amplitude, float frequency) {
        Text t = new Text();
        t.text = text == null ? "" : text;
        t.amplitude = amplitude;
        t.frequency = frequency;
        t.useWave = true;
        return t;
    }

    public Text text(String value) { this.text = value == null ? "" : value; this.visibleCount = -1; return this; }
    public Text cps(float value) { this.cps = Math.max(0f, value); return this; }
    public Text time(float seconds) { this.time = seconds; this.explicitTime = true; return this; }
    public Text colors(Color a, Color b) {
        this.from = a == null ? Color.WHITE : a;
        this.to = b == null ? this.from : b;
        this.useGradient = true;
        return this;
    }
    public Text wave(float amplitude, float frequency) {
        this.amplitude = amplitude; this.frequency = frequency; this.useWave = true; return this;
    }
    public Text typewriter(float value) { this.cps = Math.max(0f, value); this.useTypewriter = true; return this; }

    /** Advances the effect clock when it is driven manually. */
    public Text update(float dt) {
        if (!explicitTime) time += dt;
        else time += dt;
        return this;
    }
    public float time() { return explicitTime ? time : Time.elapsed(); }

    public int visibleCharacters() {
        if (!useTypewriter) return text == null ? 0 : text.length();
        return Math.min(text == null ? 0 : text.length(), (int) Math.floor(time() * cps));
    }

    public void draw(Canvas c, float x, float y, float size, Color color) {
        draw(c, x, y, size, color, null);
    }

    public void draw(Canvas c, float x, float y, float size, Color color, Font font) {
        if (c == null || text == null || text.isEmpty()) return;
        int count = visibleCharacters();
        if (count <= 0) return;
        if (!useGradient && !useWave) {
            if (visibleCount != count) {
                visibleCache = text.substring(0, count);
                visibleCount = count;
            }
            draw(c, visibleCache, x, y, size, color, font);
            return;
        }
        float t = time();
        float pen = x;
        for (int i = 0; i < count; i++) {
            char ch = text.charAt(i);
            oneChar[0] = ch;
            String s = new String(oneChar);
            Color col = color;
            if (useGradient) {
                float f = text.length() <= 1 ? 0f : (float) i / (text.length() - 1);
                col = from.lerp(to, Mathf.saturate(f));
                if (color != null && color != Color.WHITE) col = col.mul(color);
            }
            float dy = useWave && frequency != 0f
                    ? (float) Math.sin(t * frequency * Mathf.TAU + (float) i / Math.max(1, text.length()) * Mathf.TAU) * amplitude
                    : 0f;
            draw(c, s, pen, y + dy, size, col, font);
            pen += measure(c, s, size, font).x;
        }
    }

    // ------------------------------------------------------------------ one-shot helpers

    public static void drawTypewriter(Canvas c, String text, float x, float y, float size,
                                      Color color, float cps, float elapsed) {
        typewriter(text, cps).time(elapsed).draw(c, x, y, size, color);
    }

    public static void drawGradient(Canvas c, String text, float x, float y, float size,
                                    Color from, Color to) {
        gradient(text, from, to).draw(c, x, y, size, Color.WHITE);
    }

    public static void drawWave(Canvas c, String text, float x, float y, float size,
                                Color color, float amplitude, float frequency, float elapsed) {
        wave(text, amplitude, frequency).time(elapsed).draw(c, x, y, size, color);
    }
}

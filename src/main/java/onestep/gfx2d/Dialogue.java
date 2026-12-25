package onestep.gfx2d;

import onestep.core.Input;
import onestep.math.Color;
import onestep.math.Mathf;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Small data-driven dialogue runner. Lines, choices and typewriter speed are plain Java state;
 * {@link #draw(Canvas, float[])} renders the current line and returns the chosen option index.
 * Input is shared with {@link Ui} through {@link Ui#consumeClick()} when a UI frame is active.
 */
public final class Dialogue {
    private static final class Choice {
        final String text;
        final Consumer<Integer> callback;
        Choice(String text, Consumer<Integer> callback) { this.text = text; this.callback = callback; }
    }
    private static final class Line {
        final String speaker;
        final String text;
        final List<Choice> choices = new ArrayList<>();
        Line(String speaker, String text) { this.speaker = speaker; this.text = text == null ? "" : text; }
    }

    private final List<Line> lines = new ArrayList<>();
    private float cps = 45f;
    private float elapsed;
    private int index;
    private boolean active;
    private String visibleCache = "";
    private int visibleCount = -1;
    private boolean choicesShown;

    private static Dialogue current;

    private Dialogue() { }

    public static Dialogue create() { return new Dialogue(); }

    /** Convenience factory that only sets the reveal speed. */
    public static Dialogue typewriter(float cps) { return create().cps(cps); }
    public static Dialogue active() { return current; }

    public Dialogue line(String speaker, String text) {
        lines.add(new Line(speaker, text));
        return this;
    }
    public Dialogue line(String text) { return line(null, text); }

    /** Adds a choice to the most recent line (creating an empty line if needed). */
    public Dialogue choice(String text, Consumer<Integer> callback) {
        if (lines.isEmpty()) lines.add(new Line(null, ""));
        lines.get(lines.size() - 1).choices.add(new Choice(text == null ? "" : text, callback));
        return this;
    }
    /** Runnable overload for games that do not care about the choice index. */
    public Dialogue choice(String text, Runnable callback) {
        return choice(text, callback == null ? null : idx -> callback.run());
    }

    public Dialogue cps(float value) { this.cps = Math.max(0f, value); return this; }
    public Dialogue speed(float value) { return cps(value); }

    public Dialogue start() {
        active = !lines.isEmpty();
        index = 0;
        elapsed = 0f;
        visibleCount = -1;
        choicesShown = false;
        current = this;
        return this;
    }
    public void close() { active = false; current = null; }
    public boolean isActive() { return active && index < lines.size(); }
    public boolean isFinished() { return !isActive(); }
    public boolean isRevealed() { return !isActive() || visibleCharacters() >= currentText().length(); }
    public int lineIndex() { return index; }
    public int lineCount() { return lines.size(); }

    public String speaker() {
        Line l = currentLine();
        return l == null ? null : l.speaker;
    }
    public String currentText() {
        Line l = currentLine();
        return l == null ? "" : l.text;
    }
    public String visibleText() {
        Line l = currentLine();
        if (l == null) return "";
        int n = visibleCharacters();
        if (n >= l.text.length()) return l.text;
        if (visibleCount != n || visibleCache.length() != n) {
            visibleCache = l.text.substring(0, n);
            visibleCount = n;
        }
        return visibleCache;
    }
    public int visibleCharacters() {
        return (int) Math.min(currentText().length(), (double) Math.floor(elapsed * cps));
    }
    public int choiceCount() {
        Line l = currentLine();
        return l == null ? 0 : l.choices.size();
    }

    private Line currentLine() {
        return active && index >= 0 && index < lines.size() ? lines.get(index) : null;
    }

    /** Advances the typewriter reveal. Call once per frame before drawing. */
    public void update(float dt) {
        if (isActive()) elapsed += Math.max(0f, dt);
    }
    public static void updateActive(float dt) {
        Dialogue d = active();
        if (d != null) d.update(dt);
    }

    /** Moves to the next line, closing the dialogue at the end. */
    public void next() {
        if (!active) return;
        choicesShown = false;
        elapsed = 0f;
        visibleCount = -1;
        index++;
        if (index >= lines.size()) close();
    }
    public void advance() { next(); }

    public static void drawActive(Canvas c, float[] rect) {
        Dialogue d = active();
        if (d != null) d.draw(c, rect);
    }
    public static void drawActive(Canvas c) {
        float w = Ui.viewportWidth(), h = Ui.viewportHeight();
        drawActive(c, new float[]{
                Math.max(8f, 0.08f * w), Math.max(8f, 0.62f * h),
                Math.max(200f, 0.84f * w), Math.max(100f, 0.34f * h)});
    }

    /** Draws the current line. Returns the selected choice index, or -1 when nothing was picked. */
    public int draw(Canvas c, float[] rect) {
        Canvas g = c != null ? c : Ui.canvas();
        if (g == null || rect == null || rect.length < 4 || !isActive()) return -1;
        Line line = currentLine();
        Theme.Colors pal = Ui.theme().colors();
        float size = Ui.theme().fontSize() * Ui.dpiScale();
        float pad = 10f * Ui.dpiScale();
        g.pushState().setStroke(Math.max(1f, Ui.dpiScale()));
        g.setColor(pal.overlay.withAlpha(0.85f)).fillRoundRect(rect[0], rect[1], rect[2], rect[3], 6f * Ui.dpiScale());
        g.setColor(pal.border).drawRoundRect(rect[0], rect[1], rect[2], rect[3], 6f * Ui.dpiScale());
        g.popState();

        float y = rect[1] + pad;
        if (line.speaker != null && !line.speaker.isEmpty()) {
            Text.draw(g, line.speaker, rect[0] + pad, y, size * 1.1f, pal.accent, Ui.theme().font());
            y += size * 1.4f;
        }
        Text.draw(g, visibleText(), rect[0] + pad, y, size, pal.text, Ui.theme().font());
        y += Math.max(size * 1.6f, rect[3] * 0.42f);

        boolean revealed = isRevealed();
        if (!revealed) {
            if (Input.wasKeyPressed(Input.Key.SPACE) || Input.wasKeyPressed(Input.Key.ENTER))
                elapsed = currentText().length() / Math.max(0.0001f, cps);
            return -1;
        }
        if (line.choices.isEmpty()) {
            if (Input.wasKeyPressed(Input.Key.SPACE) || Input.wasKeyPressed(Input.Key.ENTER)
                    || consumeClick(rect)) {
                next();
            }
            return -1;
        }

        int picked = -1;
        float choiceH = Math.max(24f * Ui.dpiScale(), size * 1.4f);
        for (int i = 0; i < line.choices.size(); i++) {
            float cy = y + i * (choiceH + 4f * Ui.dpiScale());
            if (cy + choiceH > rect[1] + rect[3]) break;
            boolean hover = hit(rect[0] + pad, cy, rect[2] - pad * 2f, choiceH);
            g.pushState().setColor(hover ? pal.hover : pal.surface)
                    .fillRoundRect(rect[0] + pad, cy, rect[2] - pad * 2f, choiceH, 4f * Ui.dpiScale())
                    .setColor(hover ? pal.accent : pal.border)
                    .drawRoundRect(rect[0] + pad, cy, rect[2] - pad * 2f, choiceH, 4f * Ui.dpiScale())
                    .popState();
            Text.draw(g, (i + 1) + ". " + line.choices.get(i).text,
                    rect[0] + pad * 2f, cy + Math.max(0f, (choiceH - size) * 0.5f),
                    size, hover ? pal.text : pal.muted, Ui.theme().font());
            if (hover && consumeClick(rect[0] + pad, cy, rect[2] - pad * 2f, choiceH)) picked = i;
        }
        if (choicesShown) return -1;
        if (picked >= 0) {
            Choice ch = line.choices.get(picked);
            if (ch.callback != null) ch.callback.accept(picked);
            choicesShown = true;
            return picked;
        }
        return -1;
    }

    public int draw(Canvas c, float x, float y, float w, float h) {
        return draw(c, new float[]{x, y, w, h});
    }

    private static boolean hit(float x, float y, float w, float h) {
        return Input.mouseX() >= x && Input.mouseX() <= x + w
                && Input.mouseY() >= y && Input.mouseY() <= y + h;
    }
    private static boolean consumeClick(float[] rect) {
        return consumeClick(rect[0], rect[1], rect[2], rect[3]);
    }
    private static boolean consumeClick(float x, float y, float w, float h) {
        if (!hit(x, y, w, h)) return false;
        if (Ui.isBegun()) return Ui.consumeClick();
        return Input.wasMousePressed(Input.Button.LEFT);
    }
}

package onestep.audio;

import onestep.gfx2d.Canvas;

/** Accessibility cues. Timing is advanced by Audio.update on the main thread. */
public final class Subtitles {
    /** Minimal cue data supplied by the game. */
    public record Cue(String speaker, String text, float seconds) { }

    private static String text = "", speaker = "";
    private static float remaining;

    private Subtitles() { }

    public static void show(String value, String who, float seconds) {
        text = value == null ? "" : value;
        speaker = who == null ? "" : who;
        remaining = Math.max(0f, seconds);
    }
    public static void fromCue(Cue cue) {
        if (cue == null) { remaining = 0f; return; }
        show(cue.text(), cue.speaker(), cue.seconds());
    }
    public static String text() { return remaining > 0f ? text : ""; }
    public static String speaker() { return remaining > 0f ? speaker : ""; }
    public static float remaining() { return remaining; }
    public static void clear() { remaining = 0f; text = ""; speaker = ""; }
    /** Called from AudioEngine.update; allocation-free. */
    public static void step(float dt) {
        if (remaining > 0f) {
            remaining -= dt;
            if (remaining <= 0f) { remaining = 0f; text = ""; speaker = ""; }
        }
    }
    public static void draw(Canvas canvas, float x, float y) {
        if (canvas == null || remaining <= 0f || text.isEmpty()) return;
        String line = speaker.isEmpty() ? text : speaker + ": " + text;
        canvas.drawString(line, x, y);
    }
}

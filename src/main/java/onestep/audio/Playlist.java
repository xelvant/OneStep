package onestep.audio;

import onestep.internal.audio.AudioUtil;

import java.util.ArrayList;
import java.util.List;

/** Ordered music queue. Owns no content; tracks are supplied by the game. */
public final class Playlist {
    private final List<Music> tracks = new ArrayList<>();
    private int index = -1;
    private boolean shuffle;
    private float crossfade;
    private long seed = 0xC0FFEEL;

    private Playlist() { }

    public static Playlist create() { return new Playlist(); }
    public Playlist add(Music music) {
        if (music != null) { tracks.add(music); music.assignPlaylist(this); }
        return this;
    }
    public Playlist shuffle(boolean value) { shuffle = value; return this; }
    public Playlist crossfade(float seconds) { crossfade = Math.max(0f, seconds); return this; }
    public int size() { return tracks.size(); }
    public Music current() { return index >= 0 && index < tracks.size() ? tracks.get(index) : null; }
    public Playlist play() {
        if (tracks.isEmpty()) return this;
        index = 0;
        tracks.get(index).play();
        return this;
    }
    public void stop() {
        Music m = current();
        if (m != null) m.stop();
    }
    /** Called by the current track when it finishes. */
    public void advance() {
        if (tracks.isEmpty()) return;
        Music previous = current();
        index = nextIndex();
        Music next = tracks.get(index);
        next.play();
        if (previous != null && crossfade > 0f) next.fadeIn(crossfade);
    }
    private int nextIndex() {
        if (tracks.size() == 1) return 0;
        if (!shuffle) return (index + 1) % tracks.size();
        AudioUtil.Rng rng = new AudioUtil.Rng(seed++);
        int next = (int) (rng.nextFloat() * tracks.size());
        return next == index ? (index + 1) % tracks.size() : next;
    }
    public Music next() { advance(); return current(); }
    public Music previous() {
        if (tracks.isEmpty()) return null;
        index = (index - 1 + tracks.size()) % tracks.size();
        tracks.get(index).play();
        return current();
    }
}

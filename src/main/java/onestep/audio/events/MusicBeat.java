package onestep.audio.events;

/** Main-thread beat event derived from the decoded stream position. */
public final class MusicBeat {
    public final String source;
    public final int beat, bar;
    public MusicBeat(String source, int beat, int bar) {
        this.source = source; this.beat = beat; this.bar = bar;
    }
}

package onestep.audio;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Named layer mixtures. States are data supplied by the game; the library defines none.
 */
public final class MusicState {
    private final Map<String, MusicLayers> states = new LinkedHashMap<>();
    private MusicLayers active;
    private String activeName = "";

    private MusicState() { }

    public static MusicState create() { return new MusicState(); }
    public static MusicState define(String name, MusicLayers layers) {
        return create().state(name, layers);
    }
    public MusicState state(String name, MusicLayers layers) {
        if (name != null && layers != null) states.put(name, layers);
        return this;
    }
    public String active() { return activeName; }
    public MusicState transitionTo(String name, float seconds) {
        MusicLayers next = states.get(name);
        if (next == null) return this;
        if (active == null) {
            active = next;
            activeName = name;
            next.play();
            return this;
        }
        if (active == next) return this;
        for (int i = 0; i < next.size(); i++) next.fadeLayer(next.nameAt(i), 1f, seconds);
        for (int i = 0; i < active.size(); i++) active.fadeLayer(active.nameAt(i), 0f, seconds);
        next.play();
        active = next;
        activeName = name;
        return this;
    }
    public void step(float dt) {
        if (active != null) active.step(dt);
    }
}

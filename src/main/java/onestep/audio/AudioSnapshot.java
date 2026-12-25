package onestep.audio;

import java.util.LinkedHashMap;
import java.util.Map;

/** Captured mix state. The library defines no snapshots of its own. */
public final class AudioSnapshot {
    public final String name;
    private final Map<Bus, Float> volumes = new LinkedHashMap<>();
    private final Map<Bus, Boolean> mutes = new LinkedHashMap<>();
    private final Map<Bus, Boolean> solos = new LinkedHashMap<>();
    private final Map<Bus, float[]> filters = new LinkedHashMap<>();
    private final Map<Bus, Effect[]> effects = new LinkedHashMap<>();

    public AudioSnapshot(String name) { this.name = name; }

    public void capture(Map<String, ? extends Bus> buses) {
        for (Object o : buses.values()) {
            Bus b = (Bus) o;
            volumes.put(b, b.volume());
            mutes.put(b, b.mute());
            solos.put(b, b.solo());
            filters.put(b, new float[]{b.lowpassHz(), b.highpassHz()});
            effects.put(b, b.effects().toArray(new Effect[0]));
        }
    }

    public void apply(float seconds) {
        for (Map.Entry<Bus, Float> e : volumes.entrySet()) e.getKey().fadeTo(e.getValue(), seconds);
        for (Map.Entry<Bus, Boolean> e : mutes.entrySet()) e.getKey().mute(e.getValue());
        for (Map.Entry<Bus, Boolean> e : solos.entrySet()) e.getKey().solo(e.getValue());
        for (Map.Entry<Bus, float[]> e : filters.entrySet()) e.getKey().targetFilter(e.getValue()[0], e.getValue()[1]);
        for (Map.Entry<Bus, Effect[]> e : effects.entrySet()) {
            Bus b = e.getKey();
            b.clearEffects();
            for (Effect effect : e.getValue()) b.addEffect(effect);
        }
    }

    public String name() { return name; }
}

package onestep.audio;

import java.util.ArrayList;
import java.util.List;

/** Independent, named music layers with their own gains and fades. */
public final class MusicLayers {
    private static final class Layer {
        String name;
        Music music;
        float volume = 1f, from = 1f, to = 1f, fadeTime, elapsed;
    }

    private final List<Layer> layers = new ArrayList<>();

    private MusicLayers() { }

    public static MusicLayers create() { return new MusicLayers(); }
    public MusicLayers layer(String name, Music music) {
        if (name == null || music == null) return this;
        Layer l = find(name);
        if (l == null) { l = new Layer(); l.name = name; layers.add(l); }
        l.music = music;
        music.volume(l.volume);
        return this;
    }
    private Layer find(String name) {
        for (int i = 0; i < layers.size(); i++) if (layers.get(i).name.equals(name)) return layers.get(i);
        return null;
    }
    public MusicLayers setLayerVolume(String name, float value) {
        Layer l = find(name);
        if (l == null) return this;
        l.volume = onestep.internal.audio.AudioUtil.clamp(value, 0f, 4f);
        l.fadeTime = 0f; l.elapsed = 0f;
        l.music.volume(l.volume);
        return this;
    }
    public MusicLayers fadeLayer(String name, float value, float seconds) {
        Layer l = find(name);
        if (l == null) return this;
        l.from = l.volume;
        l.to = onestep.internal.audio.AudioUtil.clamp(value, 0f, 4f);
        l.fadeTime = Math.max(0f, seconds);
        l.elapsed = 0f;
        return this;
    }
    public MusicLayers play() {
        for (int i = 0; i < layers.size(); i++) layers.get(i).music.play();
        return this;
    }
    public MusicLayers stop() {
        for (int i = 0; i < layers.size(); i++) layers.get(i).music.stop();
        return this;
    }
    public float layerVolume(String name) {
        Layer l = find(name);
        return l == null ? 0f : l.volume;
    }
    public int size() { return layers.size(); }
    public String nameAt(int index) { return index >= 0 && index < layers.size() ? layers.get(index).name : null; }
    /** Called every frame by MusicState; allocation-free. */
    public void step(float dt) {
        for (int i = 0; i < layers.size(); i++) {
            Layer l = layers.get(i);
            if (l.fadeTime <= 0f) continue;
            l.elapsed = Math.min(l.fadeTime, l.elapsed + dt);
            l.volume = l.from + (l.to - l.from) * (l.elapsed / l.fadeTime);
            l.music.volume(l.volume);
            if (l.elapsed >= l.fadeTime) l.fadeTime = 0f;
        }
    }
}

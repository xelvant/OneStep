package onestep.shader;

import onestep.core.GameException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Name-based post-processing chain state. Rendering is owned by the renderer
 * integration; this class only stores stages, order and enablement.
 */
public final class PostChain {

    public enum Stage { HDR_STAGE, LDR_STAGE }

    /** Immutable chain entry. */
    public static final class Entry {
        private final String name;
        private final Shader shader;
        private final Stage stage;
        private final float resolutionScale;
        private final boolean enabled;

        Entry(String name, Shader shader, Stage stage, float resolutionScale, boolean enabled) {
            this.name = name;
            this.shader = shader;
            this.stage = stage;
            this.resolutionScale = resolutionScale;
            this.enabled = enabled;
        }

        public String name() { return name; }

        public Shader shader() { return shader; }

        public Stage stage() { return stage; }

        public float resolutionScale() { return resolutionScale; }

        public boolean enabled() { return enabled; }
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public PostChain add(String name, Shader shader) {
        return add(name, shader, Stage.LDR_STAGE);
    }

    public PostChain add(String name, Shader shader, Stage stage) {
        if (name == null || name.isBlank()) throw new GameException("Post-chain stage name cannot be blank");
        if (shader == null) throw new GameException("Post-chain shader cannot be null: " + name);
        entries.put(name, new Entry(name, shader, stage == null ? Stage.LDR_STAGE : stage, 1f, true));
        return this;
    }

    public PostChain remove(String name) {
        if (name != null) entries.remove(name);
        return this;
    }

    /** Reorders existing stages; unknown names are ignored, omitted stages keep their relative order. */
    public PostChain setOrder(String... names) {
        if (names == null || names.length == 0) return this;
        Map<String, Entry> reordered = new LinkedHashMap<>();
        for (String name : names) {
            Entry entry = entries.get(name);
            if (entry != null && !reordered.containsKey(name)) reordered.put(name, entry);
        }
        for (Map.Entry<String, Entry> remaining : entries.entrySet()) {
            reordered.putIfAbsent(remaining.getKey(), remaining.getValue());
        }
        entries.clear();
        entries.putAll(reordered);
        return this;
    }

    public PostChain clear() {
        entries.clear();
        return this;
    }

    public List<Entry> entries() {
        return Collections.unmodifiableList(new ArrayList<>(entries.values()));
    }

    /** Stages the renderer should actually execute. */
    public List<Entry> activeEntries() {
        List<Entry> active = new ArrayList<>();
        for (Entry entry : entries.values()) if (entry.enabled()) active.add(entry);
        return Collections.unmodifiableList(active);
    }

    public PostChain resolutionScale(String name, float scale) {
        Entry current = require(name);
        float clamped = Float.isFinite(scale) && scale > 0f ? scale : 1f;
        entries.put(name, new Entry(current.name(), current.shader(), current.stage(),
                clamped, current.enabled()));
        return this;
    }

    public PostChain enabled(String name, boolean enabled) {
        Entry current = require(name);
        entries.put(name, new Entry(current.name(), current.shader(), current.stage(),
                current.resolutionScale(), enabled));
        return this;
    }

    public boolean isEmpty() { return entries.isEmpty(); }

    public int size() { return entries.size(); }

    private Entry require(String name) {
        Entry entry = name == null ? null : entries.get(name);
        if (entry == null) throw new GameException("Unknown post-chain stage: " + name);
        return entry;
    }
}

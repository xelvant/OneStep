package onestep.io;

import onestep.core.GameException;
import onestep.core.Log;
import onestep.math.Color;
import onestep.math.Vec3;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Engine settings persisted as JSON in the user data directory
 * ({@code ~/.onestep/settings.json}, overridable with {@code -Donestep.userDataDir=...}).
 *
 * <p>JSON was chosen so settings share the strict parser and bounded reader used by every other
 * data format, and so unknown keys survive a round trip. There are deliberately NO default keys:
 * an empty file holds {@code {}} and every getter needs an explicit default. {@link #save()} is
 * atomic. Change callbacks run on the calling thread; keep them short.</p>
 */
public final class Settings {
    private static final Object LOCK = new Object();
    private static final Map<String, Object> VALUES = new ConcurrentHashMap<>();
    private static final Map<String, List<Consumer<Object>>> LISTENERS = new ConcurrentHashMap<>();
    private static volatile boolean loaded;
    private static final Settings INSTANCE = new Settings();

    private Settings() { }

    /** Loads (once) and returns the settings handle. Static methods work through it too. */
    public static Settings load() {
        synchronized (LOCK) {
            if (loaded) return INSTANCE;
            VALUES.clear();
            Path file = path();
            if (Files.exists(file)) {
                byte[] bytes = Data.readFile(file, "settings JSON");
                Object parsed = Json.parse(bytes, file.toString().replace('\\', '/'));
                if (!(parsed instanceof Map<?, ?> map)) {
                    throw new GameException(file + ": settings JSON: expected an object at $");
                }
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    String key = String.valueOf(e.getKey());
                    if (key.isEmpty()) throw new GameException(file + ": settings JSON $: empty key");
                    VALUES.put(key, e.getValue());
                }
            }
            loaded = true;
            return INSTANCE;
        }
    }

    /** Discards in-memory values and reads the file again. */
    public static Settings reload() {
        synchronized (LOCK) {
            loaded = false;
            return load();
        }
    }

    public static Path path() { return Save.userDataDir().resolve("settings.json"); }

    public static boolean has(String key) {
        load();
        return key != null && VALUES.containsKey(key);
    }

    /** Returns the stored value converted to the default's type, or the default when absent. */
    public static <T> T get(String key, T fallback) {
        load();
        if (key == null) return fallback;
        Object stored = VALUES.get(key);
        if (stored == null) return fallback;
        if (fallback == null) return unchecked(stored);
        try {
            return (T) Json.toObject(stored, fallback.getClass(), path().toString().replace('\\', '/'));
        } catch (GameException e) {
            throw new GameException(path() + ": setting '" + key + "': " + e.getMessage(), e);
        }
    }

    public static int get(String key, int fallback) { return typed(key, Integer.class, fallback); }
    public static long get(String key, long fallback) { return typed(key, Long.class, fallback); }
    public static float get(String key, float fallback) { return typed(key, Float.class, fallback); }
    public static double get(String key, double fallback) { return typed(key, Double.class, fallback); }
    public static boolean get(String key, boolean fallback) { return typed(key, Boolean.class, fallback); }
    public static String get(String key, String fallback) { return typed(key, String.class, fallback); }

    public static int getInt(String key, int fallback) { return get(key, fallback); }
    public static long getLong(String key, long fallback) { return get(key, fallback); }
    public static float getFloat(String key, float fallback) { return get(key, fallback); }
    public static double getDouble(String key, double fallback) { return get(key, fallback); }
    public static boolean getBool(String key, boolean fallback) { return get(key, fallback); }
    public static boolean getBoolean(String key, boolean fallback) { return get(key, fallback); }
    public static String getString(String key, String fallback) { return get(key, fallback); }

    public static Vec3 getVec3(String key, Vec3 fallback) { return get(key, fallback); }
    public static Color getColor(String key, Color fallback) { return get(key, fallback); }

    private static <T> T typed(String key, Class<T> type, T fallback) {
        load();
        if (key == null) return fallback;
        Object stored = VALUES.get(key);
        if (stored == null) return fallback;
        try {
            return Json.toObject(stored, type, path().toString().replace('\\', '/'));
        } catch (GameException e) {
            throw new GameException(path() + ": setting '" + key + "': " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T unchecked(Object value) { return (T) value; }

    /** Stores a value as plain Maps/Lists/scalars. A null value removes the key. */
    public static void set(String key, Object value) {
        load();
        String name = checkKey(key);
        synchronized (LOCK) {
            if (value == null) VALUES.remove(name);
            else VALUES.put(name, Json.fromObject(value));
        }
        fire(name, value);
    }

    /** Removes a key and notifies listeners with null. */
    public static void reset(String key) {
        load();
        String name = checkKey(key);
        synchronized (LOCK) { VALUES.remove(name); }
        fire(name, null);
    }

    /** Registers a change callback. Callbacks are invoked inline by {@link #set} and {@link #reset}. */
    public static void onChange(String key, Consumer<Object> callback) {
        load();
        String name = checkKey(key);
        if (callback == null) throw new GameException("Settings: null callback for '" + name + "'");
        LISTENERS.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>()).add(callback);
    }

    /** Writes all settings atomically. */
    public static void save() {
        load();
        Map<String, Object> snapshot;
        synchronized (LOCK) {
            snapshot = new LinkedHashMap<>();
            new ArrayList<>(VALUES.keySet()).stream().sorted().forEach(k -> snapshot.put(k, VALUES.get(k)));
        }
        Data.writeAtomic(path(), Json.write(snapshot).getBytes(StandardCharsets.UTF_8));
    }

    /** Immutable copy of the current settings. */
    public static Map<String, Object> snapshot() {
        load();
        synchronized (LOCK) { return Map.copyOf(VALUES); }
    }

    private static String checkKey(String key) {
        if (key == null || key.isEmpty()) throw new GameException("Settings: empty key");
        if (key.indexOf('\0') >= 0) throw new GameException("Settings: NUL in key");
        if (key.getBytes(StandardCharsets.UTF_8).length > IoLimits.maxStringBytes) {
            throw new GameException("Settings: key too long");
        }
        return key;
    }

    private static void fire(String key, Object value) {
        List<Consumer<Object>> listeners = LISTENERS.get(key);
        if (listeners == null) return;
        for (Consumer<Object> listener : listeners) {
            try { listener.accept(value); }
            catch (RuntimeException e) { Log.warn("settings listener for %s failed: %s", key, e.getMessage()); }
        }
    }
}

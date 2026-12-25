package onestep.shader;

import onestep.core.GameException;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Static registry for compiled shaders and lazy ShaderBuilder factories. */
public final class ShaderLibrary {

    private static final ConcurrentHashMap<String, Supplier<Shader>> FACTORIES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Shader> SHADERS = new ConcurrentHashMap<>();

    private ShaderLibrary() {}

    public static void register(String name, Shader shader) {
        if (name == null || name.isBlank()) throw new GameException("Shader name cannot be blank");
        if (shader == null) throw new GameException("Shader cannot be null: " + name);
        FACTORIES.remove(name);
        SHADERS.put(name, shader);
    }

    public static void register(String name, Supplier<ShaderBuilder> factory) {
        if (name == null || name.isBlank()) throw new GameException("Shader name cannot be blank");
        if (factory == null) throw new GameException("Shader factory cannot be null: " + name);
        SHADERS.remove(name);
        FACTORIES.put(name, () -> {
            ShaderBuilder builder = factory.get();
            if (builder == null) throw new GameException("Shader factory returned null: " + name);
            Shader shader = builder.build();
            if (shader == null) throw new GameException("ShaderBuilder.build() returned null: " + name);
            return shader;
        });
    }

    public static Shader get(String name) {
        if (name == null || name.isBlank()) return null;
        Shader cached = SHADERS.get(name);
        if (cached != null) return cached;
        Supplier<Shader> factory = FACTORIES.get(name);
        if (factory == null) return null;
        Shader built = factory.get();
        Shader previous = SHADERS.putIfAbsent(name, built);
        return previous == null ? built : previous;
    }

    public static Map<String, Shader> all() {
        List<String> names = new ArrayList<>(FACTORIES.keySet());
        names.addAll(SHADERS.keySet());
        Collections.sort(names);
        Map<String, Shader> snapshot = new LinkedHashMap<>();
        for (String name : names) {
            Shader shader = get(name);
            if (shader != null) snapshot.put(name, shader);
        }
        return Collections.unmodifiableMap(snapshot);
    }

    /** Rebuilds a factory-backed shader or reloads a registered instance. */
    public static Shader reload(String name) {
        if (name == null || name.isBlank()) return null;
        Supplier<Shader> factory = FACTORIES.get(name);
        if (factory != null) {
            Shader rebuilt = factory.get();
            SHADERS.put(name, rebuilt);
            return rebuilt;
        }
        Shader shader = SHADERS.get(name);
        if (shader == null) return null;
        Shader reloaded = shader.reload();
        SHADERS.put(name, reloaded);
        return reloaded;
    }

    /** Forces compilation/caching for every registered shader; no rendering calls. */
    public static String warmupAll() {
        long start = System.nanoTime();
        Map<String, Shader> shaders = all();
        int cacheHits = 0;
        long compileMillis = 0L;
        for (Shader shader : shaders.values()) {
            Object stats = shader.stats();
            if (stats == null) continue;
            if (readBoolean(stats, "cacheHit", "isCacheHit")) cacheHits++;
            compileMillis += readLong(stats, "compileMs", "compileTimeMillis");
        }
        return "ShaderLibrary warmup: " + shaders.size() + " shaders, "
                + cacheHits + " cache hits, " + compileMillis + " ms, "
                + ((System.nanoTime() - start) / 1_000_000L) + " ms wall";
    }

    public static void clear() {
        FACTORIES.clear();
        SHADERS.clear();
    }

    private static boolean readBoolean(Object target, String... names) {
        Object value = read(target, names);
        return value instanceof Boolean b && b;
    }

    private static long readLong(Object target, String... names) {
        Object value = read(target, names);
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static Object read(Object target, String... names) {
        if (target == null) return null;
        for (String name : names) {
            try {
                Method m = target.getClass().getMethod(name);
                m.setAccessible(true);
                return m.invoke(target);
            } catch (Throwable ignored) { }
            for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f.get(target);
                } catch (Throwable ignored) { }
            }
        }
        return null;
    }
}

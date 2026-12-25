package onestep.shader;

import onestep.core.GameException;
import onestep.core.Log;
import onestep.internal.shader.ParamLayout;
import onestep.internal.shader.SpirvCache;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Immutable compiled shader unit. GLSL, SPIR-V, variants and the parameter
 * schema are fixed; parameter <em>values</em> live in a separate map so
 * {@code Material.set} style integrations remain workable.
 */
public final class Shader {

    private static final SpirvCache CACHE = CacheHolder.CACHE;
    private static final ConcurrentHashMap<String, Compiled> DEDUP = new ConcurrentHashMap<>();
    private static final Set<String> RELOAD_WARNED = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean DEDUP_LOGGED = new AtomicBoolean();
    private static final ExecutorService RELOAD_WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "m5-shader-reload");
        thread.setDaemon(true);
        return thread;
    });

    private final String name;
    private final ShaderKind kind;
    private final String glsl;
    private final byte[] spirv;
    private final Map<String, Param> params;
    private final Map<String, Object> values;
    private final Map<String, Boolean> variants;
    private final ShaderStats stats;
    private final ParamLayout layout;
    private final String sourceHash;
    private final Set<String> schemaNames;
    private final Map<String, String> schemaTypes;

    public Shader(String name, ShaderKind kind, String glsl, ByteBuffer spirv,
                  Map<String, Param> params, Map<String, Boolean> variants, ShaderStats stats) {
        this(name, kind, glsl, bytes(spirv), params, variants, stats, null, null);
    }

    private Shader(String name, ShaderKind kind, String glsl, byte[] spirv,
                   Map<String, Param> params, Map<String, Boolean> variants, ShaderStats stats,
                   String sourceHash, Compiled compiled) {
        this.name = Objects.requireNonNull(name, "shader name");
        this.kind = Objects.requireNonNull(kind, "shader kind");
        this.glsl = Objects.requireNonNull(glsl, "shader glsl");
        this.spirv = spirv == null ? new byte[0] : spirv.clone();
        if (this.spirv.length > 0 && !ShaderCompiler.Result.hasSpirvMagic(this.spirv)) {
            throw new GameException("Shader '" + name + "' has invalid SPIR-V magic");
        }
        this.params = Collections.synchronizedMap(new LinkedHashMap<>(
                params == null ? Map.of() : params));
        this.values = Collections.synchronizedMap(new LinkedHashMap<>());
        this.variants = Collections.unmodifiableMap(new LinkedHashMap<>(
                variants == null ? Map.of() : variants));
        this.stats = stats;
        this.layout = ParamLayout.compute(this.params);
        this.sourceHash = sourceHash != null
                ? sourceHash
                : CACHE.keyFor(applyVariants(this.glsl, this.variants), kind,
                        ShaderCompiler.active().name(), ShaderCompiler.active().version());
        this.schemaNames = new LinkedHashSet<>(this.params.keySet());
        this.schemaTypes = new LinkedHashMap<>();
        for (Map.Entry<String, Param> entry : this.params.entrySet()) {
            schemaTypes.put(entry.getKey(), ParamLayout.typeName(entry.getValue()));
        }
        if (compiled != null && compiled.cacheHit() && DEDUP_LOGGED.compareAndSet(false, true)) {
            // A cache hit is normal; keep the first hit observable in stats instead of stdout.
            DEDUP_LOGGED.set(true);
        }
    }

    /** Called by ShaderBuilder.build(); compiles and caches through ShaderCompiler. */
    static Shader compileFromBuilder(String name, ShaderKind kind, String glsl,
                                     Map<String, Param> params, Map<String, Boolean> variants,
                                     ShaderStats stats) {
        ShaderCompiler compiler = ShaderCompiler.active();
        Map<String, Boolean> safeVariants = variants == null ? Map.of() : variants;
        String effective = applyVariants(glsl, safeVariants);
        long start = System.nanoTime();
        Compiled compiled = compile(name, kind, effective, params, compiler);
        long millis = (System.nanoTime() - start) / 1_000_000L;
        ShaderStats finishedStats = withCompileInfo(stats, millis, compiled.cacheHit());
        return new Shader(name, kind, glsl, compiled.spirv(), params, safeVariants,
                finishedStats, compiled.sourceHash(), compiled);
    }

    /** Test seam: builds a Shader without needing graph-core Param instances. */
    static Shader createForTest(String name, ShaderKind kind, String glsl, byte[] spirv,
                                Collection<String> paramNames) {
        Map<String, String> types = new LinkedHashMap<>();
        if (paramNames != null) for (String param : paramNames) types.put(param, "FLOAT");
        return createForTest(name, kind, glsl, spirv, types);
    }

    /** Test seam with explicit schema types, e.g. {@code roughness -> FLOAT}. */
    static Shader createForTest(String name, ShaderKind kind, String glsl, byte[] spirv,
                                Map<String, String> paramTypes) {
        Shader shader = new Shader(name, kind, glsl, spirv,
                Map.of(), Map.of(), null, "test-hash", null);
        if (paramTypes != null) {
            shader.schemaNames.addAll(paramTypes.keySet());
            shader.schemaTypes.putAll(paramTypes);
        }
        return shader;
    }

    private static Compiled compile(String name, ShaderKind kind, String effectiveGlsl,
                                    Map<String, Param> params, ShaderCompiler compiler) {
        String dedupKey = name + "|" + kind + "|" + effectiveGlsl + "|" + schemaFingerprint(params);
        Compiled existing = DEDUP.get(dedupKey);
        if (existing != null) return existing;
        SpirvCache.Detailed detailed = CACHE.compileDetailed(effectiveGlsl, kind, name,
                compiler.name(), compiler.version(),
                () -> compiler.compile(effectiveGlsl, kind, name));
        Compiled compiled = new Compiled(detailed.spirv(), detailed.sourceHash(),
                detailed.cacheHit(), detailed.nanos());
        Compiled previous = DEDUP.putIfAbsent(dedupKey, compiled);
        return previous == null ? compiled : previous;
    }

    public String name() { return name; }

    public ShaderKind kind() { return kind; }

    /** The original generated GLSL (without injected variant defines). */
    public String glsl() { return glsl; }

    /** Read-only little-endian view of the compiled module. */
    public ByteBuffer spirv() {
        return ByteBuffer.wrap(spirv.clone()).order(ByteOrder.LITTLE_ENDIAN).asReadOnlyBuffer();
    }

    public byte[] spirvBytes() { return spirv.clone(); }

    /** Direct buffer suitable for native Vulkan calls. */
    public ByteBuffer spirvDirect() {
        ByteBuffer buffer = ByteBuffer.allocateDirect(spirv.length).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(spirv).flip();
        return buffer;
    }

    /** Live schema map. Values are Param descriptors; current values use setParam(). */
    public Map<String, Param> params() { return params; }

    public Map<String, Boolean> variants() { return variants; }

    public ShaderStats stats() { return stats; }

    public String sourceHash() { return sourceHash; }

    public ParamLayout layout() { return layout; }

    public boolean hasVariant(String key) {
        return key != null && Boolean.TRUE.equals(variants.get(key));
    }

    public Shader withVariant(String key, boolean enabled) {
        if (key == null) throw new GameException("Variant name cannot be null");
        if (enabled == hasVariant(key)) return this;
        Map<String, Boolean> next = new LinkedHashMap<>(variants);
        next.put(key, enabled);
        ShaderCompiler compiler = ShaderCompiler.active();
        String effective = applyVariants(glsl, next);
        Compiled compiled = compile(name, kind, effective, params, compiler);
        Shader shader = new Shader(name, kind, glsl, compiled.spirv(), params, next,
                withCompileInfo(stats, compiled.nanos() / 1_000_000L, compiled.cacheHit()),
                compiled.sourceHash(), compiled);
        shader.values.putAll(values);
        return shader;
    }

    /** Rebuilds from the stored GLSL; on failure the previous good shader is returned. */
    public Shader reload() {
        try {
            ShaderCompiler compiler = ShaderCompiler.active();
            String effective = applyVariants(glsl, variants);
            long start = System.nanoTime();
            String dedupKey = name + "|" + kind + "|" + effective + "|" + schemaFingerprint(params);
            DEDUP.remove(dedupKey);
            Compiled compiled = compile(name, kind, effective, params, compiler);
            Shader shader = new Shader(name, kind, glsl, compiled.spirv(), params, variants,
                    withCompileInfo(stats, (System.nanoTime() - start) / 1_000_000L, compiled.cacheHit()),
                    compiled.sourceHash(), compiled);
            shader.values.putAll(values);
            return shader;
        } catch (Throwable t) {
            if (RELOAD_WARNED.add(name)) {
                Log.error("[Shader] reload failed for %s; keeping previous shader: %s", name, t.getMessage());
            }
            return this;
        }
    }

    /**
     * Rebuilds on the shared M5 reload worker and never blocks the caller.
     * The callback receives the previous instance when recompilation fails.
     */
    public void reloadAsync(Consumer<Shader> onReady) {
        Shader source = this;
        RELOAD_WORKER.execute(() -> {
            Shader result = source.reload();
            if (onReady != null) onReady.accept(result);
        });
    }

    /** Type-checked parameter update. Unknown names get a Levenshtein suggestion. */
    public Shader setParam(String key, Object value) {
        if (key == null || key.isBlank()) {
            throw new GameException("Shader parameter name cannot be blank");
        }
        if (!schemaNames.contains(key) && !params.containsKey(key)) {
            throw new GameException("Unknown shader parameter '" + key + "'; did you mean "
                    + closest(key, schemaNames) + "?");
        }
        Param schema = params.get(key);
        String type = schema == null ? schemaTypes.get(key) : ParamLayout.typeName(schema);
        Object coerced = type == null ? value : coerce(key, value, type, schema);
        values.put(key, coerced);
        return this;
    }

    public Object paramValue(String key) {
        Object value = values.get(key);
        return value != null ? value : (params.get(key) == null ? null : read(params.get(key), "defaultValue", "default", "value"));
    }

    public static String closest(String input, Collection<String> candidates) {
        if (candidates == null || candidates.isEmpty()) return "(none)";
        String needle = input == null ? "" : input.toLowerCase(Locale.ROOT);
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (String candidate : candidates) {
            if (candidate == null) continue;
            int distance = levenshtein(needle, candidate.toLowerCase(Locale.ROOT));
            if (distance < bestDistance || (distance == bestDistance && best != null && candidate.compareTo(best) < 0)) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best == null ? "(none)" : best;
    }

    private static int levenshtein(String a, String b) {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) previous[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + cost);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }

    private static Object coerce(String key, Object value, String type, Param schema) {
        if (value == null) return null;
        String normalized = type == null ? "FLOAT" : type.toUpperCase(Locale.ROOT);
        if (normalized.contains("TEXTURE") || normalized.contains("SAMPLER")) return value;
        if (normalized.equals("BOOL")) {
            if (value instanceof Boolean b) return b;
            if (value instanceof Number n) return n.floatValue() != 0f;
            if (value instanceof String s) {
                if (s.equalsIgnoreCase("true") || s.equals("1")) return Boolean.TRUE;
                if (s.equalsIgnoreCase("false") || s.equals("0")) return Boolean.FALSE;
            }
            throw typeError(key, value, "boolean");
        }
        if (normalized.equals("FLOAT") || normalized.equals("COLOR")) {
            float number = number(key, value).floatValue();
            checkRange(key, number, schema);
            return normalized.equals("COLOR") ? value : Float.valueOf(number);
        }
        if (normalized.equals("INT")) {
            double number = number(key, value).doubleValue();
            if (number != Math.rint(number)) throw typeError(key, value, "integer");
            int integer = (int) number;
            checkRange(key, integer, schema);
            return Integer.valueOf(integer);
        }
        if (normalized.startsWith("VEC")) {
            // Param upload accepts the library's math types as well as raw arrays.
            // Colors are created by ShaderBuilder.paramColor and are vec3 params.
            boolean compatible = switch (normalized) {
                case "VEC2" -> value instanceof onestep.math.Vec2 || value instanceof org.joml.Vector2f;
                case "VEC3" -> value instanceof onestep.math.Vec3 || value instanceof onestep.math.Color
                        || value instanceof org.joml.Vector3f;
                case "VEC4" -> value instanceof onestep.math.Vec4 || value instanceof onestep.math.Color
                        || value instanceof org.joml.Vector4f;
                default -> false;
            };
            String className = value.getClass().getSimpleName().toUpperCase(Locale.ROOT);
            if (compatible || className.contains(normalized)
                    || value instanceof float[] || value instanceof int[] || value instanceof List<?>) {
                return value;
            }
            throw typeError(key, value, normalized.toLowerCase(Locale.ROOT));
        }
        return value;
    }

    private static Number number(String key, Object value) {
        if (value instanceof Number n) return n;
        if (value instanceof String s) {
            try { return Float.valueOf(s.trim()); }
            catch (NumberFormatException ignored) { }
        }
        throw typeError(key, value, "number");
    }

    private static GameException typeError(String key, Object value, String expected) {
        return new GameException("Shader parameter '" + key + "' expects " + expected
                + " but got " + value.getClass().getSimpleName());
    }

    private static void checkRange(String key, double value, Param schema) {
        if (schema == null) return;
        Object min = read(schema, "min", "minimum", "minValue", "rangeMin");
        Object max = read(schema, "max", "maximum", "maxValue", "rangeMax");
        if (min instanceof Number lo && max instanceof Number hi
                && lo.doubleValue() < hi.doubleValue()
                && (value < lo.doubleValue() || value > hi.doubleValue())) {
            throw new GameException("Shader parameter '" + key + "' must be in ["
                    + lo + ", " + hi + "] but was " + value);
        }
    }

    // ---- variant/stats helpers ------------------------------------------------

    private static String applyVariants(String glsl, Map<String, Boolean> variants) {
        if (variants == null || variants.isEmpty()) return glsl;
        StringBuilder defines = new StringBuilder();
        List<String> keys = new ArrayList<>(variants.keySet());
        Collections.sort(keys);
        for (String key : keys) {
            String token = key.replaceAll("[^A-Za-z0-9]", "_").toUpperCase(Locale.ROOT);
            if (token.isEmpty()) token = "VARIANT";
            String define = "#define M5_VARIANT_" + token + " ";
            if (glsl.contains(define)) continue;
            defines.append(define).append(Boolean.TRUE.equals(variants.get(key)) ? '1' : '0').append('\n');
        }
        if (defines.length() == 0) return glsl;
        int versionEnd = 0;
        for (String line : glsl.split("\\R", -1)) {
            versionEnd += line.length() + 1;
            if (line.trim().startsWith("#version")) break;
        }
        if (versionEnd <= 0 || versionEnd > glsl.length()) return defines + glsl;
        return glsl.substring(0, versionEnd) + defines + glsl.substring(versionEnd);
    }

    private static String schemaFingerprint(Map<String, Param> params) {
        if (params == null || params.isEmpty()) return "{}";
        List<String> keys = new ArrayList<>(params.keySet());
        Collections.sort(keys);
        StringBuilder out = new StringBuilder("{");
        for (String key : keys) {
            Param p = params.get(key);
            out.append(key).append(':').append(ParamLayout.typeName(p)).append('=')
                    .append(String.valueOf(read(p, "defaultValue", "default", "value")))
                    .append('/').append(String.valueOf(read(p, "min", "minimum")))
                    .append('/').append(String.valueOf(read(p, "max", "maximum")))
                    .append(';');
        }
        return out.append('}').toString();
    }

    private static ShaderStats withCompileInfo(ShaderStats stats, long millis, boolean cacheHit) {
        if (stats == null) return null;
        ShaderStats rebuilt = rebuildStats(stats, millis, cacheHit);
        if (rebuilt != null) return rebuilt;
        ShaderStats current = stats;
        if (setDouble(current, millis, "compileMs")) {
            setBoolean(current, cacheHit, "cacheHit");
            return current;
        }
        Object derived = invokeReturning(current, "withCompileInfo", new Class<?>[]{long.class, boolean.class}, millis, cacheHit);
        if (derived instanceof ShaderStats s) return s;
        derived = invokeReturning(current, "withCompileMs", new Class<?>[]{long.class}, millis);
        if (derived instanceof ShaderStats s) {
            current = s;
            derived = invokeReturning(current, "withCacheHit", new Class<?>[]{boolean.class}, cacheHit);
            if (derived instanceof ShaderStats s2) return s2;
        }
        setBoolean(current, cacheHit, "cacheHit");
        return current;
    }

    /** Prefers rebuilding the immutable snapshot with fresh compile info. */
    private static ShaderStats rebuildStats(ShaderStats stats, long millis, boolean cacheHit) {
        try {
            for (Constructor<?> ctor : ShaderStats.class.getDeclaredConstructors()) {
                Class<?>[] p = ctor.getParameterTypes();
                if (p.length != 8
                        || p[0] != int.class || p[1] != int.class || p[2] != int.class
                        || p[3] != double.class || p[4] != boolean.class
                        || p[5] != int.class || p[6] != int.class || p[7] != int.class) continue;
                ctor.setAccessible(true);
                return (ShaderStats) ctor.newInstance(
                        readInt(stats, "nodeCount"),
                        readInt(stats, "optimizedNodeCount"),
                        readInt(stats, "instructionEstimate"),
                        (double) millis,
                        cacheHit,
                        readInt(stats, "rawNodeCount"),
                        readInt(stats, "cseHits"),
                        readInt(stats, "foldedCount"));
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static int readInt(Object target, String name) {
        Object value = read(target, name);
        return value instanceof Number n ? n.intValue() : 0;
    }

    /** ShaderStats is immutable in the graph core; update its final fields reflectively when possible. */
    private static boolean setDouble(Object target, double value, String... names) {
        for (String name : names) {
            try {
                Method m = findMethod(target.getClass(), name, double.class);
                if (m != null) { m.setAccessible(true); m.invoke(target, value); return true; }
                Field f = findField(target.getClass(), name);
                if (f != null && (f.getType() == double.class || f.getType() == Double.class)) {
                    f.setAccessible(true);
                    f.set(target, value);
                    return true;
                }
            } catch (Throwable ignored) { }
        }
        return false;
    }

    private static boolean setLong(Object target, long value, String... names) {
        for (String name : names) {
            try {
                Method m = findMethod(target.getClass(), name, long.class);
                if (m != null) { m.setAccessible(true); m.invoke(target, value); return true; }
                Field f = findField(target.getClass(), name);
                if (f != null && (f.getType() == long.class || f.getType() == Long.class)) {
                    f.setAccessible(true); f.set(target, value); return true;
                }
            } catch (Throwable ignored) { }
        }
        return false;
    }

    private static void setBoolean(Object target, boolean value, String... names) {
        for (String name : names) {
            try {
                Method m = findMethod(target.getClass(), name, boolean.class);
                if (m != null) { m.setAccessible(true); m.invoke(target, value); return; }
                Field f = findField(target.getClass(), name);
                if (f != null && (f.getType() == boolean.class || f.getType() == Boolean.class)) {
                    f.setAccessible(true); f.set(target, value); return;
                }
            } catch (Throwable ignored) { }
        }
    }

    private static Object invokeReturning(Object target, String name, Class<?>[] signature, Object... args) {
        try {
            Method m = findMethod(target.getClass(), name, signature);
            if (m == null) return null;
            m.setAccessible(true);
            return m.invoke(target, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... signature) {
        try { return type.getMethod(name, signature); }
        catch (Throwable ignored) { }
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try { return c.getDeclaredMethod(name, signature); }
            catch (Throwable ignored) { }
        }
        return null;
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try { return c.getDeclaredField(name); }
            catch (Throwable ignored) { }
        }
        return null;
    }

    private static Object read(Object target, String... names) {
        if (target == null) return null;
        for (String name : names) {
            Method m = findMethod(target.getClass(), name);
            if (m != null) {
                try { m.setAccessible(true); return m.invoke(target); }
                catch (Throwable ignored) { }
            }
            Field f = findField(target.getClass(), name);
            if (f != null) {
                try { f.setAccessible(true); return f.get(target); }
                catch (Throwable ignored) { }
            }
        }
        return null;
    }

    private static byte[] bytes(ByteBuffer buffer) {
        if (buffer == null) return new byte[0];
        ByteBuffer copy = buffer.duplicate();
        byte[] bytes = new byte[copy.remaining()];
        copy.get(bytes);
        return bytes;
    }

    private static final class CacheHolder {
        private static final SpirvCache CACHE = new SpirvCache();
    }

    private static final class Compiled {
        private final byte[] spirv;
        private final String sourceHash;
        private final boolean cacheHit;
        private final long nanos;

        Compiled(byte[] spirv, String sourceHash, boolean cacheHit, long nanos) {
            this.spirv = spirv.clone();
            this.sourceHash = sourceHash;
            this.cacheHit = cacheHit;
            this.nanos = nanos;
        }

        byte[] spirv() { return spirv.clone(); }
        String sourceHash() { return sourceHash; }
        boolean cacheHit() { return cacheHit; }
        long nanos() { return nanos; }
    }
}

package onestep.internal.shader;

import onestep.shader.Param;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * std140-compatible layout for generated shader UBOs. Textures are descriptors,
 * not UBO members, so they are reported with offset {@code -1} and consume no
 * buffer space.
 */
public final class ParamLayout {

    private final Map<String, Integer> offsets;
    private final Map<String, String> types;
    private final int size;

    private ParamLayout(Map<String, Integer> offsets, Map<String, String> types, int size) {
        this.offsets = Collections.unmodifiableMap(new LinkedHashMap<>(offsets));
        this.types = Collections.unmodifiableMap(new LinkedHashMap<>(types));
        this.size = size;
    }

    public static ParamLayout compute(Map<String, Param> params) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (params != null) values.putAll(params);
        return computeTypes(values);
    }

    /** Convenience overload for headless tests and non-Param descriptors. */
    public static ParamLayout computeTypes(Map<String, ?> types) {
        Map<String, Integer> offsets = new LinkedHashMap<>();
        Map<String, String> resolvedTypes = new LinkedHashMap<>();
        int cursor = 0;
        if (types != null) {
            for (Map.Entry<String, ?> entry : types.entrySet()) {
                String type = typeName(entry.getValue());
                resolvedTypes.put(entry.getKey(), type);
                if (isDescriptor(type)) {
                    offsets.put(entry.getKey(), -1);
                    continue;
                }
                int alignment = alignment(type);
                cursor = alignUp(cursor, alignment);
                offsets.put(entry.getKey(), cursor);
                cursor += sizeOf(type);
            }
        }
        return new ParamLayout(offsets, resolvedTypes, alignUp(cursor, 16));
    }

    public Map<String, Integer> offsets() { return offsets; }

    public int offset(String key) {
        Integer value = offsets.get(key);
        return value == null ? -1 : value;
    }

    public String type(String key) { return types.get(key); }

    public int size() { return size; }

    /** Human-readable table including inserted padding. */
    public String describe() {
        StringBuilder out = new StringBuilder();
        int cursor = 0;
        for (Map.Entry<String, Integer> entry : offsets.entrySet()) {
            int offset = entry.getValue();
            String type = types.get(entry.getKey());
            if (isDescriptor(type)) {
                out.append(entry.getKey()).append(": ").append(type)
                        .append(" (descriptor, no SSBO space)\n");
                continue;
            }
            if (offset > cursor) {
                out.append("  [padding ").append(offset - cursor).append(" bytes -> ")
                        .append(offset).append("]\n");
            }
            out.append(offset).append(": ").append(type).append(' ').append(entry.getKey())
                    .append(" (").append(sizeOf(type)).append(" bytes)\n");
            cursor = offset + sizeOf(type);
        }
        if (size > cursor) {
            out.append("  [padding ").append(size - cursor).append(" bytes -> ")
                    .append(size).append("]\n");
        }
        out.append("size=").append(size);
        return out.toString();
    }

    public static int sizeOf(Object type) { return sizeOf(typeName(type)); }

    public static int sizeOf(Class<?> type) { return sizeOf(typeName(type)); }

    public static int sizeOf(String typeName) {
        return switch (normalized(typeName)) {
            case "VEC2", "VEC2I" -> 8;
            // GLSL std140 uniform blocks pad vec3 members to a full vec4 slot.
            case "VEC3", "VEC3I" -> 16;
            case "VEC4", "VEC4I", "COLOR" -> 16;
            case "TEXTURE", "SAMPLER", "SAMPLER2D", "TEXTURE2D" -> 0;
            default -> 4;
        };
    }

    public static int alignment(Object type) { return alignment(typeName(type)); }

    public static int alignment(Class<?> type) { return alignment(typeName(type)); }

    public static int alignment(String typeName) {
        return switch (normalized(typeName)) {
            case "VEC2", "VEC2I" -> 8;
            case "VEC3", "VEC3I", "VEC4", "VEC4I", "COLOR" -> 16;
            default -> 4;
        };
    }

    private static boolean isDescriptor(String typeName) {
        String name = normalized(typeName);
        return name.equals("TEXTURE") || name.equals("SAMPLER") || name.equals("SAMPLER2D")
                || name.equals("TEXTURE2D");
    }

    private static String normalized(String typeName) {
        if (typeName == null || typeName.isBlank()) return "FLOAT";
        String name = typeName.toUpperCase(Locale.ROOT).replace("_", "");
        if (name.endsWith("CLASS")) name = name.substring(0, name.length() - 5);
        return name;
    }

    /** Resolves Param.Type, Class, primitive wrappers and common math types. */
    public static String typeName(Object value) {
        if (value == null) return "FLOAT";
        if (value instanceof String s) return s;
        if (value instanceof Class<?> c) return className(c);
        if (value instanceof Param p) {
            Object explicit = call(p, "type", "valueType", "paramType", "dataType", "kind");
            if (explicit != null && explicit != p) {
                String named = typeName(explicit);
                if (!named.equals("FLOAT") || explicit instanceof Enum<?> || explicit instanceof Class<?>) {
                    return named;
                }
            }
            Object defaultValue = call(p, "defaultValue", "default", "value");
            if (defaultValue != null && defaultValue != p) return className(defaultValue.getClass());
            return "FLOAT";
        }
        if (value instanceof Enum<?> e) return e.name();
        return className(value.getClass());
    }

    private static String className(Class<?> c) {
        String simple = c.getSimpleName();
        String lower = simple.toLowerCase(Locale.ROOT);
        if (lower.contains("texture") || lower.contains("sampler")) return "TEXTURE";
        if (lower.equals("color") || lower.contains("color")) return "COLOR";
        if (lower.startsWith("vec2")) return "VEC2";
        if (lower.startsWith("vec3")) return "VEC3";
        if (lower.startsWith("vec4")) return "VEC4";
        if (lower.equals("float") || lower.equals("double") || lower.equals("number")
                || lower.equals("floatwrapper") || lower.equals("bigdecimal")) return "FLOAT";
        if (lower.equals("int") || lower.equals("integer") || lower.equals("long")
                || lower.equals("short") || lower.equals("byte") || lower.equals("biginteger")) return "INT";
        if (lower.equals("bool") || lower.equals("boolean")) return "BOOL";
        return simple;
    }

    private static Object call(Object target, String... names) {
        for (String name : names) {
            try {
                Method m = target.getClass().getMethod(name);
                Object value = m.invoke(target);
                if (value != null) return value;
            } catch (Throwable ignored) { }
        }
        return null;
    }

    private static int alignUp(int value, int alignment) {
        int a = Math.max(1, alignment);
        return (value + a - 1) / a * a;
    }
}

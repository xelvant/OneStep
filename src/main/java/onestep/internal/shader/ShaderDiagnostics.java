package onestep.internal.shader;

import onestep.shader.Diagnostic;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.Proxy;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns compiler stderr into {@link Diagnostic} objects and maps generated GLSL
 * line numbers back to the {@code // M5NODE:id|name|File.java:line} markers
 * emitted by the graph emitter.
 *
 * <p>All reflective access is intentionally defensive: the graph core owns the
 * exact Diagnostic shape, so mapping must never fail just because a component
 * was renamed.</p>
 */
public final class ShaderDiagnostics {

    public enum Severity { ERROR, WARNING, INFO }

    private static final Pattern NAMED =
            Pattern.compile("(?:^|[\\\\/\\s\"'(])([^\\\\/:\\s\"']+\\.(?:glsl|vert|frag|comp)):(\\d+):\\s*(error|warning|warn):\\s*(.*)",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern GENERIC =
            Pattern.compile("^(ERROR|WARNING|WARN):\\s*(\\d+):(\\d+):\\s*(.*)$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern ERROR_ONLY =
            Pattern.compile("^(ERROR|WARNING|WARN):\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern MARKER =
            Pattern.compile("//\\s*M5NODE:(\\d+)\\|([^|]+)\\|([^\\s|]+)");

    private ShaderDiagnostics() {}

    /** Parses a whole compiler stdout/stderr capture. */
    public static List<Diagnostic> parse(String compilerOutput, String glsl, String sourceName) {
        if (compilerOutput == null || compilerOutput.isBlank()) return List.of();
        List<Diagnostic> out = new ArrayList<>();
        boolean matched = false;
        for (String raw : compilerOutput.split("\\R", -1)) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            Matcher named = NAMED.matcher(line);
            if (named.find()) {
                matched = true;
                Diagnostic d = map(severityOf(named.group(3)), named.group(4),
                        parseInt(named.group(2)), glsl, named.group(1));
                if (d != null) out.add(d);
                continue;
            }
            Matcher generic = GENERIC.matcher(line);
            if (generic.find()) {
                matched = true;
                Diagnostic d = map(severityOf(generic.group(1)), generic.group(4),
                        parseInt(generic.group(3)), glsl,
                        sourceName == null ? generic.group(2) : sourceName);
                if (d != null) out.add(d);
                continue;
            }
            Matcher only = ERROR_ONLY.matcher(line);
            if (only.find()) {
                matched = true;
                Diagnostic d = map(severityOf(only.group(1)), only.group(2), -1, glsl, sourceName);
                if (d != null) out.add(d);
            }
        }
        if (!matched) {
            Diagnostic d = map(Severity.INFO, compilerOutput.trim(), -1, glsl, sourceName);
            if (d != null) out.add(d);
        }
        return List.copyOf(out);
    }

    /**
     * Maps one generated line to its node marker. Never throws. If no marker is
     * present the returned diagnostic is downgraded to INFO and carries no node.
     */
    public static Diagnostic map(Severity severity, String message, int line,
                                 String glsl, String sourceName) {
        try {
            Marker marker = findMarker(glsl, line);
            Severity effective = marker == null ? Severity.INFO : (severity == null ? Severity.ERROR : severity);
            String text = message == null ? "" : message.trim();
            if (marker != null) {
                text += " [node=" + marker.name + " @ " + marker.javaLocation + "]";
            }
            return construct(effective, text, line,
                    marker == null ? null : marker.name,
                    marker == null ? null : marker.javaLocation,
                    sourceName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Marker findMarker(String glsl, int line) {
        if (glsl == null || line <= 0) return null;
        TreeMap<Integer, Marker> markers = markers(glsl);
        Map.Entry<Integer, Marker> entry = markers.floorEntry(line);
        if (entry == null || line - entry.getKey() > 64) return null;
        return entry.getValue();
    }

    private static TreeMap<Integer, Marker> markers(String glsl) {
        TreeMap<Integer, Marker> out = new TreeMap<>();
        String[] lines = glsl.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            Matcher m = MARKER.matcher(lines[i]);
            if (!m.find()) continue;
            Marker marker = new Marker(i + 1, m.group(2).trim(), m.group(3).trim());
            out.put(marker.line, marker);
        }
        return out;
    }

    private static final class Marker {
        final int line;
        final String name;
        final String javaLocation;

        Marker(int line, String name, String javaLocation) {
            this.line = line;
            this.name = name;
            this.javaLocation = javaLocation;
        }
    }

    private static Severity severityOf(String token) {
        if (token == null) return Severity.ERROR;
        String s = token.toUpperCase(Locale.ROOT);
        if (s.startsWith("WARN")) return Severity.WARNING;
        if (s.startsWith("INFO")) return Severity.INFO;
        return Severity.ERROR;
    }

    private static int parseInt(String value) {
        try { return Integer.parseInt(value); }
        catch (RuntimeException e) { return -1; }
    }

    // ---- reflection bridge to the graph-core Diagnostic type ----------------

    private static Diagnostic construct(Severity severity, String message, int line,
                                        String nodeName, String javaLocation, String sourceName) {
        Class<?> type = Diagnostic.class;
        if (type.isInterface()) {
            return proxyDiagnostic(severity, message, line, nodeName, javaLocation, sourceName);
        }
        Map<String, Object> values = values(severity, message, line, nodeName, javaLocation, sourceName);

        if (type.isRecord()) {
            RecordComponent[] components = type.getRecordComponents();
            String[] names = new String[components.length];
            for (int i = 0; i < components.length; i++) names[i] = components[i].getName();
            for (Constructor<?> ctor : type.getDeclaredConstructors()) {
                if (ctor.getParameterCount() != names.length) continue;
                Object[] args = arguments(ctor.getParameters(), names, values);
                Diagnostic built = invoke(ctor, args);
                if (built != null) return built;
            }
        }
        for (Constructor<?> ctor : type.getDeclaredConstructors()) {
            Object[] args = arguments(ctor.getParameters(), null, values);
            Diagnostic built = invoke(ctor, args);
            if (built != null) return built;
        }
        for (Method method : type.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isStatic(method.getModifiers())) continue;
            if (!type.isAssignableFrom(method.getReturnType())) continue;
            if (method.getName().equals("toString") || method.getName().equals("hashCode")) continue;
            Object[] args = arguments(method.getParameters(), null, values);
            Diagnostic built = invokeStatic(method, args);
            if (built != null) return built;
        }
        return null;
    }

    private static Map<String, Object> values(Severity severity, String message, int line,
                                              String nodeName, String javaLocation, String sourceName) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("severity", severity);
        values.put("message", message);
        values.put("line", line);
        values.put("sourceName", sourceName);
        values.put("nodeName", nodeName);
        values.put("javaLocation", javaLocation);
        return values;
    }

    private static Object[] arguments(Parameter[] params, String[] names, Map<String, Object> values) {
        Object[] args = new Object[params.length];
        boolean[] used = new boolean[values.size()];
        int vi = 0;
        for (String key : values.keySet()) used[vi++] = false;

        // First pass: explicit parameter/component names win.
        for (int i = 0; i < params.length; i++) {
            String name = names != null && i < names.length ? names[i] : params[i].getName();
            String key = matchKey(name, values.keySet());
            if (key == null) continue;
            Object value = convert(values.get(key), params[i].getType());
            if (value == null && values.get(key) != null) continue;
            args[i] = value;
            used[indexOf(values, key)] = true;
        }

        // Second pass: positional fallbacks for unnamed bytecode parameters.
        // A 5-component Diagnostic has nodeName/javaLocation but no sourceName;
        // avoid leaking the source file into the node slot in that case.
        int freeStringParams = 0;
        for (Parameter p : params) if (p.getType() == String.class) freeStringParams++;
        for (int i = 0; i < params.length; i++) {
            if (params[i].getType() == String.class && args[i] != null) freeStringParams--;
        }
        int freeStringValues = 0;
        for (String key : values.keySet()) {
            if (key.equals("severity")) continue;
            if (!used[indexOf(values, key)] && values.get(key) instanceof String) freeStringValues++;
        }
        boolean skipSource = params.length <= 5 || freeStringValues > freeStringParams;

        for (int i = 0; i < params.length; i++) {
            if (args[i] != null) continue;
            Class<?> target = params[i].getType();
            for (String key : values.keySet()) {
                if (used[indexOf(values, key)]) continue;
                if (skipSource && key.equals("sourceName")) continue;
                Object raw = values.get(key);
                if (raw == null) continue;
                if (isSeverityParameter(target, key)) {
                    Object converted = convert(raw, target);
                    if (converted != null) { args[i] = converted; used[indexOf(values, key)] = true; break; }
                } else if (isLineParameter(target, key) || isStringParameter(target, key, raw)) {
                    Object converted = convert(raw, target);
                    if (converted != null) { args[i] = converted; used[indexOf(values, key)] = true; break; }
                }
            }
        }
        return args;
    }

    private static int indexOf(Map<String, Object> values, String key) {
        int i = 0;
        for (String k : values.keySet()) {
            if (k.equals(key)) return i;
            i++;
        }
        return -1;
    }

    private static String matchKey(String parameterName, java.util.Set<String> keys) {
        if (parameterName == null) return null;
        String n = parameterName.toLowerCase(Locale.ROOT).replace("_", "");
        if (n.equals("severity") || n.equals("level") || n.equals("diaglevel")) return "severity";
        if (n.equals("message") || n.equals("msg") || n.equals("text") || n.equals("description")) return "message";
        if (n.equals("line") || n.equals("lineno") || n.equals("sourceline")) return "line";
        if (n.contains("source") && !n.contains("location")) return "sourceName";
        if (n.contains("node")) return "nodeName";
        if (n.contains("java") || n.contains("location") || n.equals("callsite")) return "javaLocation";
        for (String key : keys) if (n.equals(key.toLowerCase(Locale.ROOT))) return key;
        return null;
    }

    private static boolean isSeverityParameter(Class<?> target, String key) {
        if (!key.equals("severity")) return false;
        return target.isEnum() || target == String.class || target == int.class || target == Integer.class;
    }

    private static boolean isLineParameter(Class<?> target, String key) {
        if (!key.equals("line")) return false;
        return target == int.class || target == Integer.class || target == long.class || target == Long.class;
    }

    private static boolean isStringParameter(Class<?> target, String key, Object raw) {
        return target == String.class && raw instanceof String && !key.equals("severity");
    }

    private static Object convert(Object value, Class<?> target) {
        if (value == null) return null;
        if (target.isInstance(value)) return value;
        if (target.isEnum()) {
            String name = value.toString().toUpperCase(Locale.ROOT);
            if (name.equals("WARNING") && target != Severity.class) {
                name = "WARN";
            }
            for (Object constant : target.getEnumConstants()) {
                String cn = ((Enum<?>) constant).name().toUpperCase(Locale.ROOT);
                if (cn.equals(name)) return constant;
            }
            for (Object constant : target.getEnumConstants()) {
                String cn = ((Enum<?>) constant).name().toUpperCase(Locale.ROOT);
                if (cn.startsWith(name.substring(0, Math.min(3, name.length())))) return constant;
            }
            return null;
        }
        if (target == String.class) return String.valueOf(value);
        if ((target == int.class || target == Integer.class) && value instanceof Number n) return n.intValue();
        if ((target == long.class || target == Long.class) && value instanceof Number n) return n.longValue();
        return null;
    }

    private static Diagnostic invoke(Constructor<?> ctor, Object[] args) {
        try {
            ctor.setAccessible(true);
            return (Diagnostic) ctor.newInstance(args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Diagnostic invokeStatic(Method method, Object[] args) {
        try {
            method.setAccessible(true);
            return (Diagnostic) method.invoke(null, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Diagnostic proxyDiagnostic(Severity severity, String message, int line,
                                              String nodeName, String javaLocation, String sourceName) {
        try {
            Map<String, Object> values = values(severity, message, line, nodeName, javaLocation, sourceName);
            InvocationHandler handler = (proxy, method, args) -> {
                String key = matchKey(method.getName(), values.keySet());
                if (key != null) return values.get(key);
                return switch (method.getName()) {
                    case "toString" -> "Diagnostic[" + message + "]";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                };
            };
            return (Diagnostic) Proxy.newProxyInstance(Diagnostic.class.getClassLoader(),
                    new Class<?>[]{Diagnostic.class}, handler);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ---- generic read helpers used by tests and renderer integration ---------

    public static String severity(Diagnostic d) {
        Object value = read(d, "severity", "getSeverity", "level");
        return value == null ? "" : String.valueOf(value);
    }

    public static String message(Diagnostic d) {
        Object value = read(d, "message", "getMessage", "msg", "text");
        return value == null ? "" : String.valueOf(value);
    }

    public static int line(Diagnostic d) {
        Object value = read(d, "line", "getLine", "lineNumber", "lineno");
        return value instanceof Number n ? n.intValue() : -1;
    }

    public static String nodeName(Diagnostic d) {
        Object value = read(d, "nodeName", "getNodeName", "node", "getNode");
        return value == null ? "" : String.valueOf(value);
    }

    public static String javaLocation(Diagnostic d) {
        Object value = read(d, "javaLocation", "getJavaLocation", "location", "getLocation");
        return value == null ? "" : String.valueOf(value);
    }

    public static String sourceName(Diagnostic d) {
        Object value = read(d, "sourceName", "getSourceName", "source", "getSource", "file", "getFile");
        return value == null ? "" : String.valueOf(value);
    }

    private static Object read(Object target, String... names) {
        if (target == null) return null;
        Class<?> type = target.getClass();
        for (String name : names) {
            try {
                Method m = findMethod(type, name);
                if (m != null) {
                    m.setAccessible(true);
                    return m.invoke(target);
                }
            } catch (Throwable ignored) { }
            try {
                Field f = findField(type, name);
                if (f != null) {
                    f.setAccessible(true);
                    return f.get(target);
                }
            } catch (Throwable ignored) { }
        }
        return null;
    }

    private static Method findMethod(Class<?> type, String name) {
        try { return type.getMethod(name); }
        catch (Throwable ignored) { }
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try { return c.getDeclaredMethod(name); }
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
}

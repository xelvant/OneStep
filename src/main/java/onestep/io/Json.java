package onestep.io;

import onestep.core.GameException;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.InaccessibleObjectException;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Strict, bounded JSON parser and object mapper for M7.
 *
 * <p>Parsed values are {@link Map}&lt;String,Object&gt;, {@link List}&lt;Object&gt;, String,
 * Long/BigInteger/Double, Boolean or null. All failures are {@link GameException}s containing a
 * source name, a JSON path ({@code $.player.hp[2]}) and, for syntax errors, a line and column.
 * Class names embedded in data are never used to create objects: only the explicitly requested
 * root type and its declared field types are reflected over.</p>
 */
public final class Json {
    private static final String UNKNOWN_SOURCE = "<json>";
    private static final Set<String> TYPE_KEYS = Set.of(
            "@class", "@type", "$type", "_class", "class", "javaclass", "type");
    private static final Map<Class<?>, Field[]> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, RecordComponent[]> RECORD_CACHE = new ConcurrentHashMap<>();

    private Json() { }

    public static void registerIO() {
        IO.registerLoader("json", (in, name) -> parse(readBounded(in, name), name));
        IO.registerExporter("json", (value, out, name) -> out.write(write(value).getBytes(StandardCharsets.UTF_8)));
    }

    // ------------------------------------------------------------------ parse

    /** Parses JSON text. Errors are reported against the pseudo-file {@code <json>}. */
    public static Object parse(String text) { return parse(text, UNKNOWN_SOURCE); }

    /** Parses JSON text, using {@code source} (normally a file name) in error messages. */
    public static Object parse(String text, String source) {
        if (text == null) throw fail(source, "$", "null JSON input");
        return new Parser(text, source == null ? UNKNOWN_SOURCE : source).document();
    }

    /** Parses UTF-8 JSON bytes, rejecting BOM issues, invalid UTF-8 and truncated input. */
    public static Object parse(byte[] bytes, String source) {
        String name = source == null ? UNKNOWN_SOURCE : source;
        if (bytes == null) throw fail(name, "$", "null JSON input");
        if (bytes.length > IoLimits.maxDecodedBytes) {
            throw fail(name, "$", "input size " + bytes.length + " exceeds limit " + IoLimits.maxDecodedBytes);
        }
        int off = bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF ? 3 : 0;
        try {
            CharBuffer decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, off, bytes.length - off));
            return parse(decoded.toString(), source);
        } catch (CharacterCodingException e) {
            throw new GameException(name + ": JSON: invalid UTF-8 at byte " + off, e);
        }
    }

    /** Reads at most the shared decoded-byte limit from a stream. */
    static byte[] readBounded(InputStream in, String source) throws IOException {
        if (in == null) throw fail(source, "$", "null input stream");
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buffer)) >= 0) {
            total += n;
            if (total > IoLimits.maxDecodedBytes) {
                throw fail(source, "$", "input size exceeds limit " + IoLimits.maxDecodedBytes);
            }
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static final class Parser {
        private final String s;
        private final String source;
        private int pos;
        private int line = 1;
        private int column = 1;
        private int elements;
        private final ArrayDeque<String> path = new ArrayDeque<>();

        Parser(String s, String source) { this.s = s; this.source = source; }

        Object document() {
            skipWs();
            Object value = value(0);
            skipWs();
            if (pos != s.length()) fail("unexpected trailing content");
            return value;
        }

        private Object value(int depth) {
            if (depth > IoLimits.maxNestingDepth) fail("nesting depth exceeds " + IoLimits.maxNestingDepth);
            if (++elements > IoLimits.maxElements) fail("element count exceeds " + IoLimits.maxElements);
            if (pos >= s.length()) fail("unexpected end of input");
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> object(depth + 1);
                case '[' -> array(depth + 1);
                case '"' -> string();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) yield number();
                    yield fail("unexpected character '" + printable(c) + "'");
                }
            };
        }

        private Map<String, Object> object(int depth) {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (take('}')) return map;
            while (true) {
                skipWs();
                if (pos >= s.length()) fail("unterminated object");
                if (s.charAt(pos) != '"') fail("expected object key, found '" + printable(s.charAt(pos)) + "'");
                String key = string();
                skipWs();
                expect(':');
                skipWs();
                path.addLast("." + key);
                Object v = value(depth);
                path.removeLast();
                checkTypeKey(key, v);
                if (map.containsKey(key)) fail("duplicate key '" + key + "'");
                map.put(key, v);
                skipWs();
                if (take(',')) continue;
                if (take('}')) return map;
                fail("expected ',' or '}' in object");
            }
        }

        private List<Object> array(int depth) {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWs();
            if (take(']')) return list;
            int index = 0;
            while (true) {
                path.addLast("[" + index++ + "]");
                list.add(value(depth));
                path.removeLast();
                skipWs();
                if (take(',')) continue;
                if (take(']')) return list;
                fail("expected ',' or ']' in array");
            }
        }

        private String string() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == '"') { advance(); return sb.toString(); }
                if (c < 0x20) fail("unescaped control character 0x" + Integer.toHexString(c));
                if (c == '\\') {
                    advance();
                    if (pos >= s.length()) fail("unterminated escape sequence");
                    char e = s.charAt(pos);
                    advance();
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> appendUnicode(sb);
                        default -> fail("invalid escape '\\" + printable(e) + "'");
                    }
                } else {
                    sb.append(c);
                    advance();
                }
                if (sb.length() > IoLimits.maxStringBytes) {
                    fail("string length exceeds limit " + IoLimits.maxStringBytes);
                }
            }
            fail("unterminated string");
            return null;
        }

        private void appendUnicode(StringBuilder sb) {
            char first = hex4();
            if (Character.isHighSurrogate(first)) {
                if (pos + 1 >= s.length() || s.charAt(pos) != '\\' || s.charAt(pos + 1) != 'u') {
                    fail("high surrogate without low surrogate");
                }
                advance(); advance();
                char second = hex4();
                if (!Character.isLowSurrogate(second)) fail("invalid low surrogate");
                sb.append(first).append(second);
            } else if (Character.isLowSurrogate(first)) {
                fail("low surrogate without high surrogate");
            } else {
                sb.append(first);
            }
        }

        private char hex4() {
            if (pos + 4 > s.length()) fail("truncated \\u escape");
            int value = 0;
            for (int i = 0; i < 4; i++) {
                int digit = Character.digit(s.charAt(pos++), 16);
                if (digit < 0) fail("invalid \\u escape digit");
                column += 1;
                value = (value << 4) | digit;
            }
            return (char) value;
        }

        private Object number() {
            int start = pos;
            if (take('-')) { /* sign */ }
            if (pos >= s.length()) fail("truncated number");
            char c = s.charAt(pos);
            if (c == '0') {
                advance();
                if (pos < s.length() && isDigit(s.charAt(pos))) fail("leading zero in number");
            } else if (c >= '1' && c <= '9') {
                while (pos < s.length() && isDigit(s.charAt(pos))) advance();
            } else {
                fail("expected digit in number");
            }
            boolean integer = true;
            if (take('.')) {
                integer = false;
                if (pos >= s.length() || !isDigit(s.charAt(pos))) fail("expected digit after '.'");
                while (pos < s.length() && isDigit(s.charAt(pos))) advance();
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                integer = false;
                advance();
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) advance();
                if (pos >= s.length() || !isDigit(s.charAt(pos))) fail("expected digit in exponent");
                while (pos < s.length() && isDigit(s.charAt(pos))) advance();
            }
            if (pos < s.length()) {
                char next = s.charAt(pos);
                if (isDigit(next) || Character.isLetter(next) || next == '.' || next == '+' || next == '-') {
                    fail("malformed number");
                }
            }
            String text = s.substring(start, pos);
            try {
                if (integer) {
                    try { return Long.valueOf(text); }
                    catch (NumberFormatException ignored) { return new BigInteger(text); }
                }
                double d = Double.parseDouble(text);
                if (!Double.isFinite(d)) fail("number out of range");
                return d;
            } catch (NumberFormatException e) {
                fail("invalid number '" + text + "'");
                return null;
            }
        }

        private Object literal(String word, Object result) {
            if (!s.startsWith(word, pos)) fail("expected '" + word + "'");
            for (int i = 0; i < word.length(); i++) advance();
            if (pos < s.length()) {
                char next = s.charAt(pos);
                if (Character.isLetterOrDigit(next) || next == '_' || next == '.') fail("malformed literal");
            }
            return result;
        }

        private void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') advance();
                else if (Character.isWhitespace(c)) fail("invalid JSON whitespace 0x" + Integer.toHexString(c));
                else break;
            }
        }

        private void expect(char c) {
            if (pos >= s.length() || s.charAt(pos) != c) {
                fail("expected '" + c + "'" + (pos >= s.length() ? " at end of input" : ""));
            }
            advance();
        }

        private boolean take(char c) {
            if (pos < s.length() && s.charAt(pos) == c) { advance(); return true; }
            return false;
        }

        private void advance() {
            char c = s.charAt(pos++);
            if (c == '\n') { line++; column = 1; } else column++;
        }

        private void checkTypeKey(String key, Object value) {
            if (TYPE_KEYS.contains(key.toLowerCase(Locale.ROOT))
                    && looksLikeClassName(String.valueOf(value))) {
                fail("class names in data are not allowed");
            }
        }

        private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }
        private static String printable(char c) {
            return c < 0x20 || c == 0x7F ? "0x" + Integer.toHexString(c) : String.valueOf(c);
        }

        private <T> T fail(String problem) {
            StringBuilder where = new StringBuilder("$");
            for (String part : path) where.append(part);
            throw Json.fail(source, where.toString(), problem + " (line " + line + ", column " + column + ")");
        }
    }

    private static boolean looksLikeClassName(String value) {
        if (value == null || value.length() < 4) return false;
        return value.indexOf('.') >= 0 || value.indexOf('/') >= 0 || value.indexOf('$') >= 0;
    }

    private static GameException fail(String source, String path, String problem) {
        return new GameException((source == null ? UNKNOWN_SOURCE : source) + ": JSON "
                + (path == null ? "$" : path) + ": " + problem);
    }

    // ------------------------------------------------------------------ write

    /** Compact JSON. Unknown objects are reflected over as fields; cycles and depth are rejected. */
    public static String write(Object value) {
        StringBuilder out = new StringBuilder(256);
        writeValue(value, out, 0, new IdentityHashMap<>());
        return out.toString();
    }

    /** Human-readable JSON with two-space indentation. */
    public static String pretty(Object value) {
        StringBuilder out = new StringBuilder(256);
        prettyValue(value, out, 0, new IdentityHashMap<>());
        return out.toString();
    }

    /** Converts an arbitrary object graph to plain Maps/Lists/scalars without producing JSON text. */
    public static Object fromObject(Object value) {
        return fromObject(value, 0, new IdentityHashMap<>());
    }

    private static Object fromObject(Object value, int depth, IdentityHashMap<Object, Boolean> seen) {
        checkDepth(depth, "<object>");
        if (value == null || isScalar(value)) return value instanceof Enum<?> e ? e.name() : value;
        if (seen.put(value, Boolean.TRUE) != null) {
            throw new GameException("JSON <object>: cycle detected at depth " + depth);
        }
        try {
            if (value instanceof Map<?, ?> map) {
                Map<String, Object> out = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    String key = e.getKey() == null ? "null" : String.valueOf(e.getKey());
                    out.put(key, fromObject(e.getValue(), depth + 1, seen));
                }
                return out;
            }
            if (value instanceof Iterable<?> items) {
                List<Object> out = new ArrayList<>();
                for (Object item : items) out.add(fromObject(item, depth + 1, seen));
                return out;
            }
            if (value.getClass().isArray()) {
                int length = Array.getLength(value);
                List<Object> out = new ArrayList<>(length);
                for (int i = 0; i < length; i++) out.add(fromObject(Array.get(value, i), depth + 1, seen));
                return out;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            Class<?> type = value.getClass();
            if (type.isRecord()) {
                for (RecordComponent component : recordComponents(type)) {
                    try {
                        out.put(component.getName(), fromObject(component.getAccessor().invoke(value), depth + 1, seen));
                    } catch (ReflectiveOperationException e) {
                        throw new GameException("JSON <object>: cannot read record component " + component.getName(), e);
                    }
                }
            } else {
                if (isJdkType(type)) return String.valueOf(value);
                for (Field f : fields(type)) {
                    try {
                        out.put(f.getName(), fromObject(f.get(value), depth + 1, seen));
                    } catch (IllegalAccessException e) {
                        throw new GameException("JSON <object>: cannot read field " + type.getName() + "." + f.getName(), e);
                    }
                }
            }
            return out;
        } finally {
            seen.remove(value);
        }
    }

    private static void writeValue(Object value, StringBuilder out, int depth, IdentityHashMap<Object, Boolean> seen) {
        checkDepth(depth, "<json>");
        if (value == null) { out.append("null"); return; }
        if (value instanceof String str) { writeString(str, out); return; }
        if (value instanceof Boolean || value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long) { out.append(value); return; }
        if (value instanceof BigInteger || value instanceof BigDecimal) { out.append(value); return; }
        if (value instanceof Float f) {
            if (!Float.isFinite(f)) throw fail(UNKNOWN_SOURCE, "$", "non-finite float");
            out.append(f); return;
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d)) throw fail(UNKNOWN_SOURCE, "$", "non-finite double");
            out.append(d); return;
        }
        if (value instanceof Character || value instanceof Enum<?>) { writeString(String.valueOf(value), out); return; }
        if (seen.put(value, Boolean.TRUE) != null) {
            throw new GameException("JSON <json>: cycle detected at depth " + depth);
        }
        try {
            if (value instanceof Map<?, ?> map) {
                out.append('{');
                boolean first = true;
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    if (!first) out.append(',');
                    first = false;
                    writeString(e.getKey() == null ? "null" : String.valueOf(e.getKey()), out);
                    out.append(':');
                    writeValue(e.getValue(), out, depth + 1, seen);
                }
                out.append('}');
            } else if (value instanceof Iterable<?> items) {
                out.append('[');
                boolean first = true;
                for (Object item : items) {
                    if (!first) out.append(',');
                    first = false;
                    writeValue(item, out, depth + 1, seen);
                }
                out.append(']');
            } else if (value.getClass().isArray()) {
                out.append('[');
                int length = Array.getLength(value);
                for (int i = 0; i < length; i++) {
                    if (i > 0) out.append(',');
                    writeValue(Array.get(value, i), out, depth + 1, seen);
                }
                out.append(']');
            } else {
                writeFields(value, out, depth, seen, false);
            }
        } finally {
            seen.remove(value);
        }
    }

    private static void prettyValue(Object value, StringBuilder out, int depth, IdentityHashMap<Object, Boolean> seen) {
        checkDepth(depth, "<json>");
        if (value == null || isScalar(value)) { writeValue(value, out, depth, seen); return; }
        if (seen.put(value, Boolean.TRUE) != null) {
            throw new GameException("JSON <json>: cycle detected at depth " + depth);
        }
        try {
            String indent = "  ".repeat(Math.min(depth, IoLimits.maxNestingDepth));
            String childIndent = "  ".repeat(Math.min(depth + 1, IoLimits.maxNestingDepth));
            if (value instanceof Map<?, ?> map) {
                if (map.isEmpty()) { out.append("{}"); return; }
                out.append("{\n");
                boolean first = true;
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    if (!first) out.append(",\n");
                    first = false;
                    out.append(childIndent);
                    writeString(e.getKey() == null ? "null" : String.valueOf(e.getKey()), out);
                    out.append(": ");
                    prettyValue(e.getValue(), out, depth + 1, seen);
                }
                out.append('\n').append(indent).append('}');
            } else if (value instanceof Iterable<?> items) {
                prettySequence(items.iterator(), out, depth, childIndent, indent, seen);
            } else if (value.getClass().isArray()) {
                int length = Array.getLength(value);
                List<Object> items = new ArrayList<>(length);
                for (int i = 0; i < length; i++) items.add(Array.get(value, i));
                prettySequence(items.iterator(), out, depth, childIndent, indent, seen);
            } else {
                writeFields(value, out, depth, seen, true);
            }
        } finally {
            seen.remove(value);
        }
    }

    private static void prettySequence(java.util.Iterator<?> items, StringBuilder out, int depth,
                                       String childIndent, String indent, IdentityHashMap<Object, Boolean> seen) {
        if (!items.hasNext()) { out.append("[]"); return; }
        out.append("[\n");
        boolean first = true;
        while (items.hasNext()) {
            if (!first) out.append(",\n");
            first = false;
            out.append(childIndent);
            prettyValue(items.next(), out, depth + 1, seen);
        }
        out.append('\n').append(indent).append(']');
    }

    private static void writeFields(Object value, StringBuilder out, int depth,
                                    IdentityHashMap<Object, Boolean> seen, boolean pretty) {
        Class<?> type = value.getClass();
        Map<String, Object> fields = new LinkedHashMap<>();
        if (type.isRecord()) {
            for (RecordComponent component : recordComponents(type)) {
                try {
                    fields.put(component.getName(), component.getAccessor().invoke(value));
                } catch (ReflectiveOperationException e) {
                    throw new GameException("JSON <json>: cannot read record component " + component.getName(), e);
                }
            }
        } else {
            if (isJdkType(type)) { writeString(String.valueOf(value), out); return; }
            for (Field f : fields(type)) {
                try { fields.put(f.getName(), f.get(value)); }
                catch (IllegalAccessException e) {
                    throw new GameException("JSON <json>: cannot read field " + type.getName() + "." + f.getName(), e);
                }
            }
        }
        if (!pretty) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : fields.entrySet()) {
                if (!first) out.append(',');
                first = false;
                writeString(e.getKey(), out);
                out.append(':');
                writeValue(e.getValue(), out, depth + 1, seen);
            }
            out.append('}');
        } else {
            if (fields.isEmpty()) { out.append("{}"); return; }
            String indent = "  ".repeat(Math.min(depth, IoLimits.maxNestingDepth));
            String childIndent = "  ".repeat(Math.min(depth + 1, IoLimits.maxNestingDepth));
            out.append("{\n");
            boolean first = true;
            for (Map.Entry<String, Object> e : fields.entrySet()) {
                if (!first) out.append(",\n");
                first = false;
                out.append(childIndent);
                writeString(e.getKey(), out);
                out.append(": ");
                prettyValue(e.getValue(), out, depth + 1, seen);
            }
            out.append('\n').append(indent).append('}');
        }
    }

    private static void writeString(String value, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        out.append('"');
    }

    // ------------------------------------------------------------------ bind

    /** Converts JSON text into the explicitly requested root type. */
    public static <T> T toObject(String json, Class<T> type) {
        return toObject(json, type, UNKNOWN_SOURCE);
    }

    /** Converts JSON text into the explicitly requested root type, naming the source on errors. */
    public static <T> T toObject(String json, Class<T> type, String source) {
        return toObject(parse(json, source), type, source);
    }

    /** Converts an already parsed value into the explicitly requested root type. */
    public static <T> T toObject(Object parsed, Class<T> type) {
        return toObject(parsed, type, UNKNOWN_SOURCE);
    }

    /** Converts an already parsed value into the explicitly requested root type. */
    public static <T> T toObject(Object parsed, Class<T> type, String source) {
        if (type == null) throw new GameException("JSON: null target type");
        BindContext ctx = new BindContext(source == null ? UNKNOWN_SOURCE : source);
        Object result = convert(parsed, type, null, "$", 0, ctx);
        if (result != null && !type.isInstance(result)) {
            throw fail(ctx.source, "$", "cannot bind " + result.getClass().getName() + " to " + type.getName());
        }
        return type.cast(result);
    }

    private static final class BindContext {
        final String source;
        int elements;
        BindContext(String source) { this.source = source; }
    }

    private static Object convert(Object value, Class<?> type, Type generic, String path, int depth, BindContext ctx) {
        checkDepth(depth, ctx.source);
        if (++ctx.elements > IoLimits.maxElements) {
            throw fail(ctx.source, path, "element count exceeds " + IoLimits.maxElements);
        }
        if (value == null) {
            if (type.isPrimitive()) throw fail(ctx.source, path, "null is not valid for " + type.getName());
            return null;
        }
        if (value instanceof Map<?, ?> map) checkBindKeys(map, path, ctx);
        Class<?> boxed = box(type);

        if (boxed == String.class) {
            if (value instanceof String str) return str;
            if (isScalar(value)) return String.valueOf(value);
            throw fail(ctx.source, path, "expected string, found " + value.getClass().getSimpleName());
        }
        if (boxed == Character.class) {
            String str = String.valueOf(value);
            if (str.length() != 1) throw fail(ctx.source, path, "expected one character");
            return str.charAt(0);
        }
        if (boxed == Boolean.class) {
            if (value instanceof Boolean b) return b;
            if (value instanceof String str && (str.equalsIgnoreCase("true") || str.equalsIgnoreCase("false"))) {
                return Boolean.parseBoolean(str);
            }
            throw fail(ctx.source, path, "expected boolean");
        }
        if (boxed == Byte.class || boxed == Short.class || boxed == Integer.class || boxed == Long.class
                || boxed == Float.class || boxed == Double.class || boxed == BigInteger.class || boxed == BigDecimal.class) {
            return number(value, boxed, path, ctx);
        }
        if (type.isEnum()) {
            String name = String.valueOf(value);
            try {
                @SuppressWarnings({"rawtypes", "unchecked"})
                Object result = Enum.valueOf((Class<? extends Enum>) type, name);
                return result;
            } catch (IllegalArgumentException e) {
                throw fail(ctx.source, path, "unknown enum constant " + name + " for " + type.getName());
            }
        }
        if (type == Object.class) {
            sanitizeRaw(value, path, depth, ctx);
            return value;
        }
        if (type.isArray()) {
            if (!(value instanceof List<?> list)) throw fail(ctx.source, path, "expected array");
            Class<?> component = type.getComponentType();
            Object array = Array.newInstance(component, list.size());
            Type componentType = generic instanceof GenericArrayType g ? g.getGenericComponentType() : component;
            for (int i = 0; i < list.size(); i++) {
                Array.set(array, i, convert(list.get(i), component, componentType, path + "[" + i + "]", depth + 1, ctx));
            }
            return array;
        }
        if (Collection.class.isAssignableFrom(type)) {
            if (!(value instanceof List<?> list)) throw fail(ctx.source, path, "expected array for collection");
            Collection<Object> out = newCollection(type, path, ctx);
            Type elementType = generic instanceof ParameterizedType p && p.getActualTypeArguments().length == 1
                    ? p.getActualTypeArguments()[0] : Object.class;
            Class<?> elementClass = rawClass(elementType, Object.class);
            int i = 0;
            for (Object item : list) out.add(convert(item, elementClass, elementType, path + "[" + i++ + "]", depth + 1, ctx));
            return out;
        }
        if (Map.class.isAssignableFrom(type)) {
            if (!(value instanceof Map<?, ?> map)) throw fail(ctx.source, path, "expected object for map");
            Map<Object, Object> out = new LinkedHashMap<>();
            Type keyType = Object.class, valueType = Object.class;
            if (generic instanceof ParameterizedType p && p.getActualTypeArguments().length == 2) {
                keyType = p.getActualTypeArguments()[0];
                valueType = p.getActualTypeArguments()[1];
            }
            Class<?> keyClass = rawClass(keyType, Object.class);
            Class<?> valueClass = rawClass(valueType, Object.class);
            for (Map.Entry<?, ?> e : map.entrySet()) {
                String k = String.valueOf(e.getKey());
                out.put(convert(k, keyClass, keyType, path + "." + k, depth + 1, ctx),
                        convert(e.getValue(), valueClass, valueType, path + "." + k, depth + 1, ctx));
            }
            return out;
        }
        if (isJdkType(type)) throw fail(ctx.source, path, "unsupported target type " + type.getName());
        if (!(value instanceof Map<?, ?> map)) {
            throw fail(ctx.source, path, "expected object for " + type.getName());
        }
        return bindObject(map, type, path, depth, ctx);
    }

    private static Object bindObject(Map<?, ?> map, Class<?> type, String path, int depth, BindContext ctx) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) values.put(String.valueOf(e.getKey()), e.getValue());
        if (type.isRecord()) {
            RecordComponent[] components = recordComponents(type);
            Object[] args = new Object[components.length];
            Class<?>[] paramTypes = new Class<?>[components.length];
            for (int i = 0; i < components.length; i++) {
                RecordComponent c = components[i];
                paramTypes[i] = c.getType();
                String member = path.isEmpty() ? "$" : path;
                args[i] = convert(values.get(c.getName()), c.getType(), c.getGenericType(),
                        member + "." + c.getName(), depth + 1, ctx);
            }
            try {
                Constructor<?> ctor = type.getDeclaredConstructor(paramTypes);
                if (!ctor.trySetAccessible()) throw new InaccessibleObjectException(ctor.toString());
                return ctor.newInstance(args);
            } catch (ReflectiveOperationException | InaccessibleObjectException e) {
                throw new GameException(ctx.source + ": JSON " + path + ": cannot construct " + type.getName(), e);
            }
        }
        Object instance;
        try {
            Constructor<?> ctor = type.getDeclaredConstructor();
            if (!ctor.trySetAccessible()) throw new InaccessibleObjectException(ctor.toString());
            instance = ctor.newInstance();
        } catch (NoSuchMethodException e) {
            throw fail(ctx.source, path, type.getName() + " has no no-arg constructor");
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new GameException(ctx.source + ": JSON " + path + ": cannot construct " + type.getName(), e);
        }
        for (Field f : fields(type)) {
            if (!values.containsKey(f.getName())) continue;
            Object bound = convert(values.get(f.getName()), f.getType(), f.getGenericType(),
                    path + "." + f.getName(), depth + 1, ctx);
            try { f.set(instance, bound); }
            catch (IllegalAccessException | IllegalArgumentException e) {
                throw new GameException(ctx.source + ": JSON " + path + "." + f.getName()
                        + ": cannot assign field of " + type.getName(), e);
            }
        }
        return instance;
    }

    private static void checkBindKeys(Map<?, ?> map, String path, BindContext ctx) {
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String key = String.valueOf(e.getKey());
            if (TYPE_KEYS.contains(key.toLowerCase(Locale.ROOT)) && looksLikeClassName(String.valueOf(e.getValue()))) {
                throw fail(ctx.source, path, "class names in data are not allowed");
            }
        }
    }

    private static void sanitizeRaw(Object value, String path, int depth, BindContext ctx) {
        checkDepth(depth, ctx.source);
        if (value instanceof Map<?, ?> map) {
            checkBindKeys(map, path, ctx);
            for (Map.Entry<?, ?> e : map.entrySet()) {
                sanitizeRaw(e.getValue(), path + "." + e.getKey(), depth + 1, ctx);
            }
        } else if (value instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) sanitizeRaw(list.get(i), path + "[" + i + "]", depth + 1, ctx);
        } else if (value != null && value.getClass().isArray()) {
            int n = Array.getLength(value);
            for (int i = 0; i < n; i++) sanitizeRaw(Array.get(value, i), path + "[" + i + "]", depth + 1, ctx);
        }
    }

    private static Object number(Object value, Class<?> type, String path, BindContext ctx) {
        try {
            if (value instanceof BigInteger bi) {
                if (type == BigInteger.class) return bi;
                if (type == BigDecimal.class) return new BigDecimal(bi);
                return narrow(bi.longValueExact(), type);
            }
            if (value instanceof BigDecimal bd) {
                if (type == BigDecimal.class) return bd;
                if (type == BigInteger.class) return bd.toBigIntegerExact();
                throw fail(ctx.source, path, "decimal value cannot be assigned to " + type.getSimpleName());
            }
            if (value instanceof Number n) {
                if (type == Float.class || type == Double.class) {
                    double d = n.doubleValue();
                    if (!Double.isFinite(d)) throw fail(ctx.source, path, "non-finite number");
                    return type == Float.class ? (Object) (float) d : (Object) d;
                }
                long l = n.longValue();
                if (n instanceof Double d && (d % 1 != 0 || d > Long.MAX_VALUE || d < Long.MIN_VALUE)) {
                    throw fail(ctx.source, path, "fractional value cannot be assigned to " + type.getSimpleName());
                }
                return narrow(l, type);
            }
            String str = String.valueOf(value).trim();
            if (type == Float.class) return Float.parseFloat(str);
            if (type == Double.class) return Double.parseDouble(str);
            if (type == BigInteger.class) return new BigInteger(str);
            if (type == BigDecimal.class) return new BigDecimal(str);
            return narrow(Long.parseLong(str), type);
        } catch (ArithmeticException | NumberFormatException e) {
            throw fail(ctx.source, path, "value " + value + " is not a valid " + type.getSimpleName());
        }
    }

    private static Object narrow(long l, Class<?> type) {
        if (type == Byte.class) {
            if (l < Byte.MIN_VALUE || l > Byte.MAX_VALUE) throw new ArithmeticException("byte overflow");
            return (byte) l;
        }
        if (type == Short.class) {
            if (l < Short.MIN_VALUE || l > Short.MAX_VALUE) throw new ArithmeticException("short overflow");
            return (short) l;
        }
        if (type == Integer.class) {
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) throw new ArithmeticException("int overflow");
            return (int) l;
        }
        return l;
    }

    private static Class<?> box(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == boolean.class) return Boolean.class;
        if (type == byte.class) return Byte.class;
        if (type == short.class) return Short.class;
        if (type == float.class) return Float.class;
        if (type == double.class) return Double.class;
        if (type == char.class) return Character.class;
        return type;
    }

    private static Class<?> rawClass(Type type, Class<?> fallback) {
        if (type instanceof Class<?> c) return c;
        if (type instanceof ParameterizedType p && p.getRawType() instanceof Class<?> c) return c;
        return fallback;
    }

    private static Collection<Object> newCollection(Class<?> type, String path, BindContext ctx) {
        try {
            if (!type.isInterface() && !Modifier.isAbstract(type.getModifiers())) {
                @SuppressWarnings("unchecked")
                Collection<Object> instance = (Collection<Object>) type.getDeclaredConstructor().newInstance();
                return instance;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw fail(ctx.source, path, "cannot create collection " + type.getName());
        }
        if (Set.class.isAssignableFrom(type)) return new LinkedHashSet<>();
        if (List.class.isAssignableFrom(type) || Collection.class.isAssignableFrom(type) || type == Iterable.class) {
            return new ArrayList<>();
        }
        throw fail(ctx.source, path, "unsupported collection type " + type.getName());
    }

    private static boolean isScalar(Object value) {
        return value instanceof String || value instanceof Number || value instanceof Boolean
                || value instanceof Character || value instanceof Enum<?>;
    }

    /** True for JDK types that are serialized as strings rather than reflected into. */
    private static boolean isJdkType(Class<?> type) {
        String name = type.getName();
        return name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.");
    }

    private static void checkDepth(int depth, String source) {
        if (depth > IoLimits.maxNestingDepth) {
            throw new GameException((source == null ? UNKNOWN_SOURCE : source)
                    + ": JSON: nesting depth exceeds " + IoLimits.maxNestingDepth);
        }
    }

    static Field[] fields(Class<?> type) {
        return FIELD_CACHE.computeIfAbsent(type, t -> {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = t; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    int mods = f.getModifiers();
                    if (Modifier.isStatic(mods) || Modifier.isTransient(mods) || f.isSynthetic()) continue;
                    if (!f.trySetAccessible()) continue;
                    out.add(f);
                }
            }
            return out.toArray(new Field[0]);
        });
    }

    private static RecordComponent[] recordComponents(Class<?> type) {
        return RECORD_CACHE.computeIfAbsent(type, Class::getRecordComponents);
    }
}

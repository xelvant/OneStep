package core;

import java.io.*;
import java.lang.reflect.Array;
import java.util.*;

/**
 * Minimal JSON parser supporting objects, arrays, strings, numbers, booleans, null.
 */
public class Json {
    private final String s;
    private int i = 0;

    public Json(String s) { this.s = s; }

    public static Object parse(String s) {
        return new Json(s).parseValue();
    }

    public static Map<String,Object> parseObject(String s) {
        Object v = parse(s);
        if (v instanceof Map) return (Map<String,Object>) v;
        throw new RuntimeException("Expected JSON object");
    }

    private void skipWs() {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
    }

    private Object parseValue() {
        skipWs();
        if (i >= s.length()) throw new RuntimeException("Unexpected end");
        char c = s.charAt(i);
        if (c == '{') return parseObj();
        if (c == '[') return parseArr();
        if (c == '"') return parseStr();
        if (c == 't' || c == 'f') return parseBool();
        if (c == 'n') { i += 4; return null; }
        return parseNum();
    }

    private Map<String,Object> parseObj() {
        Map<String,Object> m = new LinkedHashMap<>();
        i++; // {
        skipWs();
        if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
        while (true) {
            skipWs();
            if (s.charAt(i) != '"') throw new RuntimeException("Expected key");
            String key = parseStr();
            skipWs();
            if (s.charAt(i) != ':') throw new RuntimeException("Expected :");
            i++;
            Object val = parseValue();
            m.put(key, val);
            skipWs();
            if (s.charAt(i) == ',') { i++; continue; }
            if (s.charAt(i) == '}') { i++; break; }
            throw new RuntimeException("Expected , or }");
        }
        return m;
    }

    private List<Object> parseArr() {
        List<Object> list = new ArrayList<>();
        i++; // [
        skipWs();
        if (i < s.length() && s.charAt(i) == ']') { i++; return list; }
        while (true) {
            list.add(parseValue());
            skipWs();
            if (s.charAt(i) == ',') { i++; continue; }
            if (s.charAt(i) == ']') { i++; break; }
            throw new RuntimeException("Expected , or ]");
        }
        return list;
    }

    private String parseStr() {
        if (s.charAt(i) != '"') throw new RuntimeException("Expected string");
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < s.length() && s.charAt(i) != '"') {
            char c = s.charAt(i++);
            if (c == '\\') {
                char e = s.charAt(i++);
                switch (e) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case 'u':
                        if (i + 4 <= s.length()) {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        break;
                    default: sb.append(e);
                }
            } else sb.append(c);
        }
        i++; // closing quote
        return sb.toString();
    }

    private Object parseBool() {
        if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
        if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
        throw new RuntimeException("Expected boolean");
    }

    private Object parseNum() {
        int start = i;
        while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i)=='-' || s.charAt(i)=='+' || s.charAt(i)=='.' || s.charAt(i)=='e' || s.charAt(i)=='E')) i++;
        String num = s.substring(start, i);
        if (num.contains(".") || num.contains("e") || num.contains("E")) return Double.parseDouble(num);
        return Long.parseLong(num);
    }

    /** Serializes maps, lists and primitives back to compact JSON (for manifests). */
    public static String stringify(Object v) {
        StringBuilder sb = new StringBuilder();
        write(v, sb);
        return sb.toString();
    }

    private static void write(Object v, StringBuilder sb) {
        if (v == null) {
            sb.append("null");
        } else if (v instanceof String) {
            writeString((String) v, sb);
        } else if (v instanceof Boolean || v instanceof Number) {
            sb.append(v);
        } else if (v instanceof Map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                if (!first) sb.append(',');
                first = false;
                writeString(String.valueOf(e.getKey()), sb);
                sb.append(':');
                write(e.getValue(), sb);
            }
            sb.append('}');
        } else if (v instanceof Iterable) {
            sb.append('[');
            boolean first = true;
            for (Object o : (Iterable<?>) v) {
                if (!first) sb.append(',');
                first = false;
                write(o, sb);
            }
            sb.append(']');
        } else if (v.getClass().isArray()) {
            sb.append('[');
            int length = Array.getLength(v);
            for (int i = 0; i < length; i++) {
                if (i > 0) sb.append(',');
                write(Array.get(v, i), sb);
            }
            sb.append(']');
        } else {
            writeString(String.valueOf(v), sb);
        }
    }

    private static void writeString(String s, StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
    }

    public static String readResource(String path) {
        InputStream is = Json.class.getClassLoader().getResourceAsStream(path);
        if (is == null) {
            try { is = new FileInputStream(path); } catch (FileNotFoundException e) { throw new RuntimeException(e); }
        }
        try (InputStream in = is) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        } catch (IOException e) { throw new RuntimeException(e); }
    }
}
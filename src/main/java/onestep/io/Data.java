package onestep.io;

import onestep.core.GameException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * File-level entry points for the M7 data formats: JSON, TOML, YAML, CSV, properties, INI and
 * raw binary. Every parser is bounded by {@link IoLimits}, rejects hostile constructs, and
 * reports failures as {@link GameException} naming the file, the format and a path or line.
 *
 * <p>TOML support covers tables, arrays of tables, dotted keys, all string forms, arrays, inline
 * tables, numbers, booleans and date/time literals (dates stay strings). YAML support covers the
 * common indentation-based subset: mappings, sequences, flow collections, quoted/plain scalars
 * and literal/folded block scalars. Tags, anchors and aliases are rejected.</p>
 */
public final class Data {
    private Data() { }

    public static void registerIO() {
        Json.registerIO();
        Table.registerIO();
        IO.registerLoader("toml", (in, name) -> tomlBytes(Json.readBounded(in, name), name));
        IO.registerExporter("toml", (value, out, name) -> out.write(toToml(value).getBytes(StandardCharsets.UTF_8)));
        for (String ext : new String[]{"yaml", "yml"}) {
            IO.registerLoader(ext, (in, name) -> yamlBytes(Json.readBounded(in, name), name));
            IO.registerExporter(ext, (value, out, name) -> out.write(toYaml(value).getBytes(StandardCharsets.UTF_8)));
        }
        IO.registerLoader("properties", (in, name) -> propertiesBytes(Json.readBounded(in, name), name));
        IO.registerExporter("properties", (value, out, name) -> out.write(
                toProperties(asStringMap(value, "properties")).getBytes(StandardCharsets.UTF_8)));
        IO.registerLoader("ini", (in, name) -> iniBytes(Json.readBounded(in, name), name));
        IO.registerExporter("ini", (value, out, name) -> {
            if (!(value instanceof Map<?, ?> map)) {
                throw new GameException(name + ": INI exporter expects a Map of sections");
            }
            Map<String, Map<String, ?>> sections = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                sections.put(String.valueOf(e.getKey()), asStringMap(e.getValue(), "INI"));
            }
            out.write(toIni(sections).getBytes(StandardCharsets.UTF_8));
        });
        IO.registerLoader("bin", (in, name) -> ByteReader.of(Json.readBounded(in, name), name));
        IO.registerExporter("bin", (value, out, name) -> out.write(binaryBytes(value, name)));
    }

    // ------------------------------------------------------------------ json

    public static Object json(Path path) {
        String name = String.valueOf(path);
        return Json.parse(readFile(path, "JSON"), name);
    }

    public static Object json(String path) { return json(Path.of(path)); }

    public static <T> T json(Path path, Class<T> type) {
        String name = String.valueOf(path);
        return Json.toObject(Json.parse(readFile(path, "JSON"), name), type, name);
    }

    public static <T> T json(String path, Class<T> type) { return json(Path.of(path), type); }

    public static void writeJson(Path path, Object value) {
        writeAtomic(path, Json.write(value).getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ toml

    public static Map<String, Object> toml(Path path) {
        return tomlBytes(readFile(path, "TOML"), String.valueOf(path));
    }

    public static Map<String, Object> toml(String path) { return toml(Path.of(path)); }

    private static Map<String, Object> tomlBytes(byte[] bytes, String name) {
        return new TomlParser(decodeUtf8(bytes, name, "TOML"), name).parse();
    }

    public static void writeToml(Path path, Map<String, Object> value) {
        writeAtomic(path, toToml(value).getBytes(StandardCharsets.UTF_8));
    }

    public static String toToml(Object value) {
        StringBuilder out = new StringBuilder();
        Map<String, Object> root = asStringMap(value, "TOML");
        appendTomlTable(out, root, new ArrayList<>(), new java.util.IdentityHashMap<>());
        return out.toString();
    }

    private static void appendTomlTable(StringBuilder out, Map<String, Object> table, List<String> prefix,
                                        java.util.IdentityHashMap<Object, Boolean> seen) {
        if (seen.put(table, Boolean.TRUE) != null) throw new GameException("TOML: cyclic table");
        for (Map.Entry<String, Object> e : table.entrySet()) {
            Object v = e.getValue();
            if (v instanceof Map<?, ?>) continue;
            if (v instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?>) continue;
            out.append(tomlKey(e.getKey())).append(" = ").append(tomlValue(v, prefix, "TOML")).append('\n');
        }
        for (Map.Entry<String, Object> e : table.entrySet()) {
            Object v = e.getValue();
            List<String> path = new ArrayList<>(prefix);
            path.add(e.getKey());
            if (v instanceof Map<?, ?> child) {
                out.append('\n').append('[').append(String.join(".", path)).append("]\n");
                appendTomlTable(out, asStringMap(child, "TOML"), path, seen);
            } else if (v instanceof List<?> list) {
                for (Object item : list) {
                    if (!(item instanceof Map<?, ?>)) continue;
                    out.append('\n').append("[[").append(String.join(".", path)).append("]]\n");
                    appendTomlTable(out, asStringMap(item, "TOML"), path, seen);
                }
            }
        }
        seen.remove(table);
    }

    private static String tomlValue(Object v, List<String> path, String source) {
        if (v == null) throw new GameException(source + ": null values are not representable in TOML");
        if (v instanceof String s) return quote(s);
        if (v instanceof Boolean || v instanceof Number) return String.valueOf(v);
        if (v instanceof Enum<?> e) return quote(e.name());
        if (v instanceof List<?> list) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(", ");
                Object item = list.get(i);
                if (item instanceof Map<?, ?>) throw new GameException(source + ": nested inline tables are not written");
                sb.append(tomlValue(item, path, source));
            }
            return sb.append(']').toString();
        }
        return quote(String.valueOf(v));
    }

    // ------------------------------------------------------------------ yaml

    public static Object yaml(Path path) { return yamlBytes(readFile(path, "YAML"), String.valueOf(path)); }

    public static Object yaml(String path) { return yaml(Path.of(path)); }

    private static Object yamlBytes(byte[] bytes, String name) {
        return new YamlParser(decodeUtf8(bytes, name, "YAML"), name).parse();
    }

    public static void writeYaml(Path path, Object value) {
        writeAtomic(path, toYaml(value).getBytes(StandardCharsets.UTF_8));
    }

    public static String toYaml(Object value) {
        StringBuilder out = new StringBuilder();
        appendYaml(value, out, 0, new java.util.IdentityHashMap<>());
        return out.toString();
    }

    private static void appendYaml(Object value, StringBuilder out, int indent,
                                   java.util.IdentityHashMap<Object, Boolean> seen) {
        if (indent > IoLimits.maxNestingDepth) throw new GameException("YAML: nesting too deep");
        if (value == null) { out.append("null\n"); return; }
        if (value instanceof Map<?, ?> map) {
            if (seen.put(map, Boolean.TRUE) != null) throw new GameException("YAML: cyclic map");
            for (Map.Entry<?, ?> e : map.entrySet()) {
                indent(out, indent);
                out.append(yamlScalarKey(String.valueOf(e.getKey()))).append(':');
                Object child = e.getValue();
                if (isYamlContainer(child)) {
                    out.append('\n');
                    appendYaml(child, out, indent + 2, seen);
                } else {
                    out.append(' ').append(yamlScalarValue(child)).append('\n');
                }
            }
            seen.remove(map);
        } else if (value instanceof Iterable<?> items) {
            if (seen.put(items, Boolean.TRUE) != null) throw new GameException("YAML: cyclic list");
            for (Object item : items) {
                indent(out, indent);
                if (isYamlContainer(item)) {
                    out.append("-\n");
                    appendYaml(item, out, indent + 2, seen);
                } else {
                    out.append("- ").append(yamlScalarValue(item)).append('\n');
                }
            }
            seen.remove(items);
        } else {
            out.append(yamlScalarValue(value)).append('\n');
        }
    }

    private static boolean isYamlContainer(Object value) { return value instanceof Map<?, ?> || value instanceof Iterable<?>; }

    private static void indent(StringBuilder out, int spaces) {
        for (int i = 0; i < Math.min(spaces, IoLimits.maxNestingDepth); i++) out.append(' ');
    }

    private static String yamlScalarKey(String key) { return quote(key); }

    private static String yamlScalarValue(Object value) {
        if (value == null) return "null";
        if (value instanceof Boolean || value instanceof Number) return String.valueOf(value);
        return quote(String.valueOf(value));
    }

    // ------------------------------------------------------------------ csv

    public static Table csv(Path path) { return Table.read(path); }

    public static Table csv(String path) { return csv(Path.of(path)); }

    public static Table csv(Path path, char delimiter) { return Table.read(path, delimiter); }

    public static void writeTable(Path path, Table table) {
        if (table == null) throw new GameException("CSV: null table");
        table.save(path);
    }

    public static String toCsv(Table table, char delimiter, String source) {
        StringBuilder out = new StringBuilder();
        for (String header : table.headers()) appendCsvField(out, header, delimiter);
        out.append("\r\n");
        for (String[] row : table.rawRows()) {
            for (String cell : row) appendCsvField(out, cell, delimiter);
            out.append("\r\n");
        }
        return out.toString();
    }

    private static void appendCsvField(StringBuilder out, String value, char delimiter) {
        String s = value == null ? "" : value;
        boolean quoted = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == delimiter || c == '"' || c == '\r' || c == '\n') { quoted = true; break; }
        }
        if (!quoted) { out.append(s); return; }
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') out.append("\"\"");
            else out.append(c);
        }
        out.append('"');
    }

    // ------------------------------------------------------------------ properties

    public static Map<String, String> properties(Path path) {
        return propertiesBytes(readFile(path, "properties"), String.valueOf(path));
    }

    public static Map<String, String> properties(String path) { return properties(Path.of(path)); }

    private static Map<String, String> propertiesBytes(byte[] bytes, String name) {
        return new PropertiesParser(decodeUtf8(bytes, name, "properties"), name).parse();
    }

    public static void writeProperties(Path path, Map<String, ?> values) {
        writeAtomic(path, toProperties(values).getBytes(StandardCharsets.UTF_8));
    }

    public static String toProperties(Map<String, ?> values) {
        if (values == null) throw new GameException("properties: null map");
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, ?> e : values.entrySet()) {
            out.append(escapeProperty(e.getKey(), true)).append('=')
                    .append(escapeProperty(String.valueOf(e.getValue()), false)).append('\n');
        }
        return out.toString();
    }

    private static String escapeProperty(String s, boolean key) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case ':' -> out.append("\\:");
                case '=' -> out.append("\\=");
                case ' ' -> { if (key || i == 0) out.append("\\ "); else out.append(' '); }
                case '\t' -> out.append("\\t");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20 || c > 0x7E) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ ini

    public static Map<String, Map<String, String>> ini(Path path) {
        return iniBytes(readFile(path, "INI"), String.valueOf(path));
    }

    public static Map<String, Map<String, String>> ini(String path) { return ini(Path.of(path)); }

    private static Map<String, Map<String, String>> iniBytes(byte[] bytes, String name) {
        return new IniParser(decodeUtf8(bytes, name, "INI"), name).parse();
    }

    public static void writeIni(Path path, Map<String, Map<String, ?>> sections) {
        writeAtomic(path, toIni(sections).getBytes(StandardCharsets.UTF_8));
    }

    public static String toIni(Map<String, Map<String, ?>> sections) {
        if (sections == null) throw new GameException("INI: null map");
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Map<String, ?>> section : sections.entrySet()) {
            if (section.getKey() != null && !section.getKey().isEmpty()) {
                out.append('[').append(section.getKey()).append("]\n");
            }
            if (section.getValue() == null) throw new GameException("INI: null section '" + section.getKey() + "'");
            for (Map.Entry<String, ?> e : section.getValue().entrySet()) {
                if (e.getKey() == null || e.getKey().isEmpty()) throw new GameException("INI: empty key");
                out.append(e.getKey()).append('=').append(e.getValue() == null ? "" : e.getValue()).append('\n');
            }
            out.append('\n');
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ binary

    public static ByteReader binary(Path path) {
        String name = String.valueOf(path);
        return ByteReader.of(readFile(path, "binary"), name);
    }

    public static ByteReader binary(String path) { return binary(Path.of(path)); }

    public static void writeBinary(Path path, byte[] bytes) { writeAtomic(path, bytes); }

    public static void writeBinary(Path path, ByteReader reader) {
        if (reader == null) throw new GameException("binary: null reader");
        writeBinary(path, reader.readBytes(reader.remaining()));
    }

    public static void writeBinary(Path path, ByteWriter writer) {
        if (writer == null) throw new GameException("binary: null writer");
        writeBinary(path, writer.toBytes());
    }

    private static byte[] binaryBytes(Object value, String source) {
        if (value instanceof ByteReader r) return r.readBytes(r.remaining());
        if (value instanceof ByteWriter w) return w.toBytes();
        if (value instanceof byte[] b) return b.clone();
        if (value instanceof java.io.InputStream in) {
            try (java.io.InputStream stream = in) { return Json.readBounded(stream, source); }
            catch (IOException e) { throw new GameException(source + ": binary: cannot read stream", e); }
        }
        throw new GameException(source + ": binary exporter expects byte[], ByteReader or ByteWriter");
    }

    // ------------------------------------------------------------------ shared helpers

    static byte[] readFile(Path path, String format) {
        if (path == null) throw new GameException("null " + format + " path");
        String name = String.valueOf(path);
        try {
            if (!Files.isRegularFile(path)) throw new GameException(name + ": " + format + ": not a regular file");
            long size = Files.size(path);
            if (size > IoLimits.maxDecodedBytes) {
                throw new GameException(name + ": " + format + ": file size " + size
                        + " exceeds limit " + IoLimits.maxDecodedBytes);
            }
            byte[] bytes = Files.readAllBytes(path);
            if (bytes.length != size) throw new GameException(name + ": " + format + ": file changed while reading");
            return bytes;
        } catch (IOException e) {
            throw new GameException(name + ": " + format + ": cannot read file", e);
        }
    }

    static String decodeUtf8(byte[] bytes, String source, String format) {
        String name = source == null ? "<" + format + ">" : source;
        if (bytes == null) throw new GameException(name + ": " + format + ": null input");
        int off = 0;
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            off = 3;
        } else if (bytes.length >= 2 && ((bytes[0] & 0xFF) == 0xFE || bytes[0] == (byte) 0xFF)) {
            throw new GameException(name + ": " + format + ": UTF-16 input is not supported");
        }
        try {
            CharBuffer decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, off, bytes.length - off));
            return decoded.toString();
        } catch (CharacterCodingException e) {
            throw new GameException(name + ": " + format + ": invalid UTF-8", e);
        }
    }

    static void writeAtomic(Path path, byte[] bytes) {
        if (path == null) throw new GameException("null output path");
        if (bytes == null) throw new GameException(path + ": null output bytes");
        String name = path.toString().replace('\\', '/');
        Path parent = path.toAbsolutePath().getParent();
        Path temp = null;
        try {
            if (parent != null) Files.createDirectories(parent);
            temp = Files.createTempFile(parent == null ? Path.of(".") : parent, ".onestep-", ".tmp");
            Files.write(temp, bytes);
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } catch (IOException e) {
            throw new GameException(name + ": cannot write file", e);
        } finally {
            if (temp != null) {
                try { Files.deleteIfExists(temp); } catch (IOException ignored) { }
            }
        }
    }

    private static Map<String, Object> asStringMap(Object value, String format) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new GameException(format + ": expected Map<String,?>");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
        return out;
    }

    private static String quote(String s) {
        return Json.write(s);
    }

    private static String tomlKey(String key) {
        if (key == null || key.isEmpty()) throw new GameException("TOML: empty key");
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) return quote(key);
        }
        return key;
    }

    // ------------------------------------------------------------------ TOML parser

    private static final class TomlParser {
        private final String text;
        private final String source;
        private final Map<String, Object> root = new LinkedHashMap<>();
        private Map<String, Object> current = root;
        private int elements;

        TomlParser(String text, String source) { this.text = text; this.source = source; }

        Map<String, Object> parse() {
            String[] lines = text.split("\\R", -1);
            for (int i = 0; i < lines.length; i++) {
                String line = stripComment(lines[i]);
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                int lineNo = i + 1;
                if (trimmed.startsWith("[[")) {
                    if (!trimmed.endsWith("]]")) throw fail(lineNo, null, "unterminated array-of-tables header");
                    List<String> path = parseKey(trimmed.substring(2, trimmed.length() - 2).trim(), lineNo);
                    current = tableArray(path, lineNo);
                } else if (trimmed.startsWith("[")) {
                    if (!trimmed.endsWith("]")) throw fail(lineNo, null, "unterminated table header");
                    List<String> path = parseKey(trimmed.substring(1, trimmed.length() - 1).trim(), lineNo);
                    current = table(path, lineNo);
                } else {
                    int eq = indexOfUnquoted(trimmed, '=');
                    if (eq <= 0) throw fail(lineNo, null, "expected 'key = value'");
                    List<String> path = parseKey(trimmed.substring(0, eq).trim(), lineNo);
                    String raw = trimmed.substring(eq + 1).trim();
                    if (raw.isEmpty()) throw fail(lineNo, String.join(".", path), "missing value");
                    raw = gatherMultiline(lines, i, raw, lineNo);
                    String keyPath = String.join(".", path);
                    Object value = new TomlValueParser(raw, source, keyPath, lineNo).parse();
                    putPath(current, path, value, lineNo);
                }
            }
            return root;
        }

        private String gatherMultiline(String[] lines, int index, String raw, int lineNo) {
            StringBuilder sb = new StringBuilder(raw);
            int depth = bracketBalance(raw);
            boolean longString = raw.startsWith("\"\"\"") && !raw.substring(3).contains("\"\"\"")
                    || raw.startsWith("'''") && !raw.substring(3).contains("'''");
            int i = index;
            while ((depth > 0 || longString) && ++i < lines.length) {
                sb.append('\n').append(stripComment(lines[i]));
                depth = bracketBalance(sb.toString());
                if (longString) {
                    String now = sb.toString();
                    longString = now.startsWith("\"\"\"")
                            ? now.substring(3).indexOf("\"\"\"") < 0
                            : now.substring(3).indexOf("'''") < 0;
                }
            }
            if (depth > 0 || longString) throw fail(lineNo, null, "unterminated multiline value");
            return sb.toString();
        }

        private static int bracketBalance(String s) {
            int depth = 0;
            char quote = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quote != 0) {
                    if (c == '\\' && quote == '"') i++;
                    else if (c == quote) quote = 0;
                } else if (c == '"' || c == '\'') quote = c;
                else if (c == '[' || c == '{') depth++;
                else if (c == ']' || c == '}') depth--;
            }
            return depth;
        }

        private static String stripComment(String line) {
            char quote = 0;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (quote != 0) {
                    if (c == '\\' && quote == '"') i++;
                    else if (c == quote) quote = 0;
                } else if (c == '"' || c == '\'') quote = c;
                else if (c == '#') return line.substring(0, i);
            }
            return line;
        }

        private static int indexOfUnquoted(String s, char target) {
            char quote = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quote != 0) {
                    if (c == '\\' && quote == '"') i++;
                    else if (c == quote) quote = 0;
                } else if (c == '"' || c == '\'') quote = c;
                else if (c == target) return i;
            }
            return -1;
        }

        private List<String> parseKey(String raw, int line) {
            List<String> parts = new ArrayList<>();
            int pos = 0;
            while (pos < raw.length()) {
                while (pos < raw.length() && Character.isWhitespace(raw.charAt(pos))) pos++;
                String part;
                if (pos < raw.length() && (raw.charAt(pos) == '"' || raw.charAt(pos) == '\'')) {
                    char quote = raw.charAt(pos++);
                    StringBuilder sb = new StringBuilder();
                    boolean closed = false;
                    while (pos < raw.length()) {
                        char c = raw.charAt(pos++);
                        if (c == quote) { closed = true; break; }
                        if (c == '\\' && quote == '"') {
                            if (pos >= raw.length()) break;
                            char e = raw.charAt(pos++);
                            sb.append(switch (e) {
                                case 'n' -> '\n'; case 'r' -> '\r'; case 't' -> '\t';
                                case '"' -> '"'; case '\\' -> '\\'; default -> e;
                            });
                        } else sb.append(c);
                    }
                    if (!closed) throw fail(line, null, "unterminated quoted key");
                    part = sb.toString();
                    if (part.isEmpty()) throw fail(line, null, "empty quoted key");
                } else {
                    int start = pos;
                    while (pos < raw.length() && raw.charAt(pos) != '.'
                            && !Character.isWhitespace(raw.charAt(pos))) pos++;
                    part = raw.substring(start, pos).trim();
                    if (!isValidBareKey(part)) throw fail(line, null, "invalid key '" + part + "'");
                }
                parts.add(part);
                while (pos < raw.length() && Character.isWhitespace(raw.charAt(pos))) pos++;
                if (pos == raw.length()) break;
                if (raw.charAt(pos) != '.') throw fail(line, null, "invalid dotted key");
                pos++;
            }
            if (parts.isEmpty()) throw fail(line, null, "empty key");
            return parts;
        }

        private static boolean isValidBareKey(String s) {
            if (s.isEmpty()) return false;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) return false;
            }
            return true;
        }

        private Map<String, Object> table(List<String> path, int line) {
            Map<String, Object> node = root;
            for (int i = 0; i < path.size(); i++) {
                String key = path.get(i);
                Object existing = node.get(key);
                if (existing instanceof List<?> list && !list.isEmpty() && list.get(list.size() - 1) instanceof Map<?, ?>) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> last = (Map<String, Object>) list.get(list.size() - 1);
                    if (i == path.size() - 1) return last;
                    node = last;
                    continue;
                }
                if (existing == null) {
                    Map<String, Object> child = new LinkedHashMap<>();
                    node.put(key, child);
                    existing = child;
                }
                if (!(existing instanceof Map<?, ?>)) throw fail(line, String.join(".", path), "key is not a table");
                @SuppressWarnings("unchecked")
                Map<String, Object> child = (Map<String, Object>) existing;
                node = child;
            }
            return node;
        }

        private Map<String, Object> tableArray(List<String> path, int line) {
            Map<String, Object> node = root;
            for (int i = 0; i < path.size(); i++) {
                String key = path.get(i);
                Object existing = node.get(key);
                if (i == path.size() - 1) {
                    List<Object> list;
                    if (existing == null) {
                        list = new ArrayList<>();
                        node.put(key, list);
                    } else if (existing instanceof List<?> old) {
                        @SuppressWarnings("unchecked")
                        List<Object> cast = (List<Object>) old;
                        list = cast;
                    } else throw fail(line, String.join(".", path), "key is not an array of tables");
                    Map<String, Object> entry = new LinkedHashMap<>();
                    list.add(entry);
                    return entry;
                }
                if (existing == null) {
                    existing = new LinkedHashMap<>();
                    node.put(key, existing);
                }
                if (existing instanceof List<?> list && !list.isEmpty() && list.get(list.size() - 1) instanceof Map<?, ?>) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> last = (Map<String, Object>) list.get(list.size() - 1);
                    node = last;
                } else if (existing instanceof Map<?, ?>) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> child = (Map<String, Object>) existing;
                    node = child;
                } else throw fail(line, String.join(".", path), "key is not a table");
            }
            return node;
        }

        private void putPath(Map<String, Object> node, List<String> path, Object value, int line) {
            Map<String, Object> target = node;
            for (int i = 0; i < path.size() - 1; i++) {
                Object existing = target.get(path.get(i));
                if (existing == null) {
                    Map<String, Object> child = new LinkedHashMap<>();
                    target.put(path.get(i), child);
                    existing = child;
                }
                if (!(existing instanceof Map<?, ?>)) {
                    throw fail(line, String.join(".", path), "dotted key conflicts with an existing value");
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> child = (Map<String, Object>) existing;
                target = child;
            }
            String key = path.get(path.size() - 1);
            if (target.containsKey(key)) throw fail(line, String.join(".", path), "duplicate key");
            if (++elements > IoLimits.maxElements) throw fail(line, String.join(".", path), "element limit exceeded");
            target.put(key, value);
        }

        private GameException fail(int line, String keyPath, String problem) {
            return new GameException(source + ": TOML line " + line
                    + (keyPath == null ? "" : " (" + keyPath + ")") + ": " + problem);
        }
    }

    private static final class TomlValueParser {
        private final String s;
        private final String source;
        private final String keyPath;
        private final int line;
        private int pos;

        TomlValueParser(String s, String source, String keyPath, int line) {
            this.s = s; this.source = source; this.keyPath = keyPath; this.line = line;
        }

        Object parse() {
            Object v = value(0);
            skipWs();
            if (pos < s.length()) fail("trailing content after value");
            return v;
        }

        private Object value(int depth) {
            if (depth > IoLimits.maxNestingDepth) fail("nesting too deep");
            skipWs();
            if (pos >= s.length()) fail("missing value");
            char c = s.charAt(pos);
            if (c == '"' || c == '\'') return string();
            if (c == '[') return array(depth + 1);
            if (c == '{') return inlineTable(depth + 1);
            return bare();
        }

        private String string() {
            char quote = s.charAt(pos++);
            boolean multi = pos + 1 < s.length() && s.charAt(pos) == quote && s.charAt(pos + 1) == quote;
            if (multi) pos += 2;
            StringBuilder out = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (multi && c == quote && pos + 1 < s.length() && s.charAt(pos) == quote && s.charAt(pos + 1) == quote) {
                    pos += 2;
                    if (out.length() > 0 && out.charAt(out.length() - 1) == '\n') out.deleteCharAt(out.length() - 1);
                    return out.toString();
                }
                if (!multi && c == quote) return out.toString();
                if (c == '\n' && !multi) fail("newline in single-line string");
                if (c == '\\' && quote == '"') {
                    if (multi && pos < s.length() && s.charAt(pos) == '\n') { pos++; continue; }
                    if (pos >= s.length()) fail("truncated escape");
                    char e = s.charAt(pos++);
                    switch (e) {
                        case 'b' -> out.append('\b');
                        case 't' -> out.append('\t');
                        case 'n' -> out.append('\n');
                        case 'f' -> out.append('\f');
                        case 'r' -> out.append('\r');
                        case '"' -> out.append('"');
                        case '\\' -> out.append('\\');
                        case 'u', 'U' -> {
                            int digits = e == 'u' ? 4 : 8;
                            if (pos + digits > s.length()) fail("truncated unicode escape");
                            int code = 0;
                            for (int i = 0; i < digits; i++) {
                                int d = Character.digit(s.charAt(pos++), 16);
                                if (d < 0) fail("invalid unicode escape");
                                code = (code << 4) | d;
                            }
                            if (!Character.isValidCodePoint(code) || Character.isSurrogate((char) code)) {
                                fail("invalid unicode code point");
                            }
                            out.appendCodePoint(code);
                        }
                        default -> fail("invalid escape '\\" + e + "'");
                    }
                } else out.append(c);
                if (out.length() > IoLimits.maxStringBytes) fail("string too long");
            }
            fail(multi ? "unterminated multiline string" : "unterminated string");
            return null;
        }

        private List<Object> array(int depth) {
            pos++; // [
            List<Object> out = new ArrayList<>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') { pos++; return out; }
            while (true) {
                out.add(value(depth));
                if (out.size() > IoLimits.maxElements) fail("element limit exceeded");
                skipWs();
                if (pos >= s.length()) fail("unterminated array");
                char c = s.charAt(pos++);
                if (c == ']') return out;
                if (c != ',') fail("expected ',' or ']' in array");
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ']') { pos++; return out; }
            }
        }

        private Map<String, Object> inlineTable(int depth) {
            pos++; // {
            Map<String, Object> out = new LinkedHashMap<>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return out; }
            while (true) {
                skipWs();
                List<String> key = dottedKey();
                skipWs();
                if (pos >= s.length() || s.charAt(pos++) != '=') fail("expected '=' in inline table");
                skipWs();
                Object v = value(depth + 1);
                Map<String, Object> node = out;
                for (int i = 0; i < key.size() - 1; i++) {
                    Object existing = node.get(key.get(i));
                    if (!(existing instanceof Map<?, ?>)) {
                        Map<String, Object> child = new LinkedHashMap<>();
                        node.put(key.get(i), child);
                        node = child;
                    } else {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> child = (Map<String, Object>) existing;
                        node = child;
                    }
                }
                if (node.put(key.get(key.size() - 1), v) != null) fail("duplicate inline-table key");
                skipWs();
                if (pos >= s.length()) fail("unterminated inline table");
                char c = s.charAt(pos++);
                if (c == '}') return out;
                if (c != ',') fail("expected ',' or '}' in inline table");
            }
        }

        private List<String> dottedKey() {
            List<String> parts = new ArrayList<>();
            while (true) {
                skipWs();
                if (pos >= s.length()) fail("missing key");
                char c = s.charAt(pos);
                String part;
                if (c == '"' || c == '\'') part = string();
                else {
                    int start = pos;
                    while (pos < s.length() && (Character.isLetterOrDigit(s.charAt(pos))
                            || s.charAt(pos) == '_' || s.charAt(pos) == '-')) pos++;
                    part = s.substring(start, pos);
                }
                if (part.isEmpty()) fail("empty key");
                parts.add(part);
                skipWs();
                if (pos < s.length() && s.charAt(pos) == '.') { pos++; continue; }
                return parts;
            }
        }

        private Object bare() {
            int start = pos;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ',' || c == ']' || c == '}' || c == '#' || c == '\n' || c == '\r') break;
                pos++;
            }
            String raw = s.substring(start, pos).trim();
            if (raw.isEmpty()) fail("missing value");
            if (raw.equals("true")) return Boolean.TRUE;
            if (raw.equals("false")) return Boolean.FALSE;
            if (raw.equals("inf") || raw.equals("+inf") || raw.equals("-inf")
                    || raw.equals("nan") || raw.equals("+nan") || raw.equals("-nan")) {
                fail("non-finite numbers are not supported");
            }
            if (looksLikeDate(raw)) return raw;
            String clean = raw;
            if (clean.indexOf('_') >= 0) {
                for (int i = 0; i < clean.length(); i++) {
                    if (clean.charAt(i) == '_' && (i == 0 || i == clean.length() - 1
                            || clean.charAt(i - 1) == '_' || clean.charAt(i + 1) == '_')) {
                        fail("invalid digit separator");
                    }
                }
                clean = clean.replace("_", "");
            }
            try {
                if (clean.startsWith("0x") || clean.startsWith("0o") || clean.startsWith("0b")) {
                    int radix = clean.startsWith("0x") ? 16 : clean.startsWith("0o") ? 8 : 2;
                    return Long.parseLong(clean.substring(2), radix);
                }
                if (clean.indexOf('.') < 0 && clean.indexOf('e') < 0 && clean.indexOf('E') < 0) {
                    return Long.parseLong(clean);
                }
                double d = Double.parseDouble(clean);
                if (!Double.isFinite(d)) fail("number out of range");
                return d;
            } catch (NumberFormatException e) {
                fail("invalid value '" + raw + "'");
                return null;
            }
        }

        private static boolean looksLikeDate(String raw) {
            if (raw.length() >= 10 && raw.charAt(4) == '-' && raw.charAt(7) == '-') {
                for (int i = 0; i < 10; i++) {
                    char c = raw.charAt(i);
                    if (i == 4 || i == 7) continue;
                    if (!Character.isDigit(c)) return false;
                }
                return true;
            }
            return raw.length() >= 8 && raw.charAt(2) == ':' && raw.charAt(5) == ':';
        }

        private void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (Character.isWhitespace(c)) { pos++; continue; }
                if (c == '#') {
                    while (pos < s.length() && s.charAt(pos) != '\n') pos++;
                    continue;
                }
                break;
            }
        }

        private void fail(String problem) {
            throw new GameException(source + ": TOML line " + line + " (" + keyPath + "): " + problem);
        }
    }

    // ------------------------------------------------------------------ YAML parser

    private record YamlLine(int indent, String content, int number) { }

    private static final class YamlParser {
        private final String source;
        private final List<YamlLine> lines = new ArrayList<>();
        private int index;
        private int elements;

        YamlParser(String text, String source) {
            this.source = source;
            String[] raw = text.split("\\R", -1);
            for (int i = 0; i < raw.length; i++) {
                String line = raw[i];
                if (i == 0 && line.startsWith("\uFEFF")) line = line.substring(1);
                if (line.indexOf('\t') >= 0) throw fail(i + 1, "tabs are not allowed in YAML indentation");
                String stripped = stripYamlComment(line);
                if (stripped.isBlank()) continue;
                String trimmed = stripped.strip();
                if (trimmed.equals("---") || trimmed.equals("...")) continue;
                checkForbiddenMarkers(stripped, i + 1);
                int indent = 0;
                while (indent < stripped.length() && stripped.charAt(indent) == ' ') indent++;
                lines.add(new YamlLine(indent, stripped.substring(indent).stripTrailing(), i + 1));
            }
        }

        /** Rejects YAML tags, anchors and aliases at token boundaries (outside quoted scalars). */
        private void checkForbiddenMarkers(String line, int number) {
            char quote = 0;
            boolean tokenStart = true;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (quote != 0) {
                    if (c == '\\' && quote == '"') { i++; continue; }
                    if (c == quote) quote = 0;
                    continue;
                }
                if (c == '"' || c == '\'') { quote = c; tokenStart = false; continue; }
                if (tokenStart && (c == '!' || c == '&' || c == '*')) {
                    throw fail(number, "YAML tags, anchors and aliases are not supported");
                }
                tokenStart = Character.isWhitespace(c) || c == ':' || c == '-'
                        || c == '[' || c == '{' || c == ',';
            }
        }

        Object parse() {
            if (lines.isEmpty()) return Collections.emptyMap();
            Object value = block(lines.get(0).indent());
            if (index < lines.size()) {
                throw fail(lines.get(index).number(), "unexpected indentation or content");
            }
            return value;
        }

        private Object block(int indent) {
            if (index >= lines.size()) return null;
            YamlLine first = lines.get(index);
            if (first.indent() < indent) return null;
            return first.content().equals("-") || first.content().startsWith("- ")
                    ? sequence(indent) : mapping(indent, null);
        }

        private Map<String, Object> mapping(int indent, String virtualFirst) {
            Map<String, Object> out = new LinkedHashMap<>();
            String content = virtualFirst;
            int line = index < lines.size() ? lines.get(index).number() : -1;
            boolean first = virtualFirst != null;
            while (true) {
                if (!first) {
                    if (index >= lines.size()) break;
                    YamlLine current = lines.get(index);
                    if (current.indent() != indent || current.content().startsWith("- ")
                            || current.content().equals("-")) break;
                    content = current.content();
                    line = current.number();
                    index++;
                }
                first = false;
                int colon = colonIndex(content);
                if (colon < 0) throw fail(line, "expected 'key: value' in mapping");
                String key = scalarKey(content.substring(0, colon).trim(), line);
                String rest = content.substring(colon + 1).trim();
                out.put(key, valueAfterColon(rest, indent, line));
            }
            if (++elements > IoLimits.maxElements) throw fail(line, "element limit exceeded");
            return out;
        }

        private List<Object> sequence(int indent) {
            List<Object> out = new ArrayList<>();
            while (index < lines.size()) {
                YamlLine current = lines.get(index);
                if (current.indent() != indent) break;
                String content = current.content();
                if (!content.equals("-") && !content.startsWith("- ")) break;
                index++;
                String rest = content.length() == 1 ? "" : content.substring(2).strip();
                Object value;
                if (rest.isEmpty()) {
                    value = index < lines.size() && lines.get(index).indent() > indent
                            ? block(lines.get(index).indent()) : null;
                } else if (colonIndex(rest) >= 0 && !rest.startsWith("[") && !rest.startsWith("{")) {
                    value = mapping(indent + 2, rest);
                } else {
                    value = valueAfterColon(rest, indent, current.number());
                }
                out.add(value);
                if (out.size() > IoLimits.maxElements) throw fail(current.number(), "element limit exceeded");
            }
            return out;
        }

        private Object valueAfterColon(String rest, int indent, int line) {
            if (rest.isEmpty()) {
                if (index < lines.size() && lines.get(index).indent() > indent) return block(lines.get(index).indent());
                return null;
            }
            if (rest.charAt(0) == '|' || rest.charAt(0) == '>') return blockScalar(rest, indent, line);
            return new YamlFlowParser(rest, source, line).parse();
        }

        private Object blockScalar(String marker, int indent, int line) {
            boolean folded = marker.charAt(0) == '>';
            boolean strip = marker.indexOf('-') >= 0;
            boolean keep = marker.indexOf('+') >= 0;
            StringBuilder out = new StringBuilder();
            int contentIndent = -1;
            while (index < lines.size() && lines.get(index).indent() > indent) {
                YamlLine l = lines.get(index++);
                if (contentIndent < 0) contentIndent = l.indent();
                out.append(l.content().isEmpty() ? "" : l.content().substring(Math.min(contentIndent, l.content().length())));
                out.append('\n');
            }
            String value = out.toString();
            if (folded) value = value.replace("\n", " ");
            if (strip) value = value.stripTrailing();
            else if (!keep) {
                while (value.endsWith("\n\n")) value = value.substring(0, value.length() - 1);
            }
            return value;
        }

        private static int colonIndex(String s) {
            char quote = 0;
            int flow = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quote != 0) {
                    if (c == '\\' && quote == '"') i++;
                    else if (c == quote) quote = 0;
                } else if (c == '"' || c == '\'') quote = c;
                else if (c == '[' || c == '{') flow++;
                else if (c == ']' || c == '}') flow--;
                else if (c == ':' && flow == 0 && (i + 1 == s.length() || Character.isWhitespace(s.charAt(i + 1)))) {
                    return i;
                }
            }
            return -1;
        }

        private static String stripYamlComment(String line) {
            char quote = 0;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (quote != 0) {
                    if (c == '\\' && quote == '"') i++;
                    else if (c == quote) quote = 0;
                } else if (c == '"' || c == '\'') quote = c;
                else if (c == '#' && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) return line.substring(0, i);
            }
            return line;
        }

        private String scalarKey(String raw, int line) {
            Object key = new YamlFlowParser(raw, source, line).parse();
            if (!(key instanceof String s) || s.isEmpty()) throw fail(line, "invalid mapping key '" + raw + "'");
            return s;
        }

        private GameException fail(int line, String problem) {
            return new GameException(source + ": YAML line " + line + ": " + problem);
        }
    }

    private static final class YamlFlowParser {
        private final String s;
        private final String source;
        private final int line;
        private int pos;

        YamlFlowParser(String s, String source, int line) { this.s = s; this.source = source; this.line = line; }

        Object parse() {
            Object value = value(0);
            skipWs();
            if (pos < s.length()) fail("trailing content after scalar");
            return value;
        }

        private Object value(int depth) {
            if (depth > IoLimits.maxNestingDepth) fail("nesting too deep");
            skipWs();
            if (pos >= s.length()) return null;
            char c = s.charAt(pos);
            if (c == '[') return sequence(depth + 1);
            if (c == '{') return mapping(depth + 1);
            if (c == '"' || c == '\'') return string();
            int start = pos;
            int brackets = 0;
            while (pos < s.length()) {
                char x = s.charAt(pos);
                if (x == '[' || x == '{') brackets++;
                if (x == ']' || x == '}') { if (brackets == 0) break; brackets--; }
                if (x == ',' && brackets == 0) break;
                if (x == ':' && brackets == 0 && pos + 1 < s.length() && Character.isWhitespace(s.charAt(pos + 1))) break;
                pos++;
            }
            return scalar(s.substring(start, pos).strip());
        }

        private List<Object> sequence(int depth) {
            pos++;
            List<Object> out = new ArrayList<>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') { pos++; return out; }
            while (true) {
                out.add(value(depth));
                skipWs();
                if (pos >= s.length()) fail("unterminated flow sequence");
                char c = s.charAt(pos++);
                if (c == ']') return out;
                if (c != ',') fail("expected ',' or ']'");
            }
        }

        private Map<String, Object> mapping(int depth) {
            pos++;
            Map<String, Object> out = new LinkedHashMap<>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return out; }
            while (true) {
                skipWs();
                int keyStart = pos;
                Object key = value(depth);
                skipWs();
                if (pos >= s.length() || s.charAt(pos++) != ':') fail("expected ':' in flow mapping");
                Object v = value(depth + 1);
                String k = String.valueOf(key);
                if (k.isEmpty() || out.containsKey(k)) fail("invalid or duplicate flow key '" + k + "'");
                out.put(k, v);
                skipWs();
                if (pos >= s.length()) fail("unterminated flow mapping");
                char c = s.charAt(pos++);
                if (c == '}') return out;
                if (c != ',') fail("expected ',' or '}'");
                if (keyStart == pos) fail("empty flow mapping entry");
            }
        }

        private String string() {
            char quote = s.charAt(pos++);
            StringBuilder out = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == quote) {
                    if (quote == '\'' && pos < s.length() && s.charAt(pos) == '\'') { out.append('\''); pos++; continue; }
                    return out.toString();
                }
                if (c == '\\' && quote == '"') {
                    if (pos >= s.length()) fail("truncated escape");
                    char e = s.charAt(pos++);
                    switch (e) {
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case '0' -> out.append('\0');
                        case '"' -> out.append('"');
                        case '\\' -> out.append('\\');
                        case '/' -> out.append('/');
                        case 'u', 'U' -> {
                            int digits = e == 'u' ? 4 : 8;
                            if (pos + digits > s.length()) fail("truncated unicode escape");
                            int code = 0;
                            for (int i = 0; i < digits; i++) {
                                int d = Character.digit(s.charAt(pos++), 16);
                                if (d < 0) fail("invalid unicode escape");
                                code = (code << 4) | d;
                            }
                            if (!Character.isValidCodePoint(code)) fail("invalid unicode code point");
                            out.appendCodePoint(code);
                        }
                        default -> fail("invalid escape '\\" + e + "'");
                    }
                } else out.append(c);
                if (out.length() > IoLimits.maxStringBytes) fail("string too long");
            }
            fail("unterminated string");
            return null;
        }

        private Object scalar(String raw) {
            if (raw.isEmpty()) return null;
            String lower = raw.toLowerCase(Locale.ROOT);
            if (lower.equals("null") || raw.equals("~")) return null;
            if (lower.equals("true") || lower.equals("yes") || lower.equals("on")) return Boolean.TRUE;
            if (lower.equals("false") || lower.equals("no") || lower.equals("off")) return Boolean.FALSE;
            String clean = raw;
            if (clean.length() > 1 && ((clean.startsWith("\"") && clean.endsWith("\""))
                    || (clean.startsWith("'") && clean.endsWith("'")))) {
                pos = 1;
                return string();
            }
            if (clean.indexOf('_') >= 0) clean = clean.replace("_", "");
            try {
                if (clean.startsWith("0x") || clean.startsWith("0o") || clean.startsWith("0b")) {
                    int radix = clean.startsWith("0x") ? 16 : clean.startsWith("0o") ? 8 : 2;
                    return Long.parseLong(clean.substring(2), radix);
                }
                if (clean.matches("[+-]?\\d+")) return Long.parseLong(clean);
                if (clean.matches("[+-]?(?:\\d+\\.\\d*|\\.\\d+|\\d+)(?:[eE][+-]?\\d+)?")) {
                    double d = Double.parseDouble(clean);
                    if (Double.isFinite(d)) return d;
                }
            } catch (NumberFormatException ignored) {
                // Not a number: keep the plain string.
            }
            if (raw.length() > IoLimits.maxStringBytes) fail("scalar too long");
            return raw;
        }

        private void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
        }

        private void fail(String problem) {
            throw new GameException(source + ": YAML line " + line + ": " + problem);
        }
    }

    // ------------------------------------------------------------------ properties parser

    private static final class PropertiesParser {
        private final String text;
        private final String source;
        private final Map<String, String> out = new LinkedHashMap<>();

        PropertiesParser(String text, String source) { this.text = text; this.source = source; }

        Map<String, String> parse() {
            String[] lines = text.split("\\R", -1);
            StringBuilder logical = new StringBuilder();
            int startLine = 1;
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (logical.isEmpty()) {
                    String stripped = line.stripLeading();
                    if (stripped.isEmpty() || stripped.startsWith("#") || stripped.startsWith("!")) continue;
                    startLine = i + 1;
                }
                int slashes = 0;
                for (int j = line.length() - 1; j >= 0 && line.charAt(j) == '\\'; j--) slashes++;
                boolean continued = slashes % 2 == 1;
                logical.append(continued ? line.substring(0, line.length() - 1) : line);
                if (continued) continue;
                add(logical.toString(), startLine);
                logical.setLength(0);
            }
            if (!logical.isEmpty()) add(logical.toString(), startLine);
            return out;
        }

        private void add(String line, int lineNo) {
            int i = 0;
            while (i < line.length() && Character.isWhitespace(line.charAt(i))) i++;
            StringBuilder key = new StringBuilder();
            boolean escaped = false;
            while (i < line.length()) {
                char c = line.charAt(i++);
                if (escaped) { key.append(c); escaped = false; continue; }
                if (c == '\\') { escaped = true; continue; }
                if (c == '=' || c == ':' || Character.isWhitespace(c)) break;
                key.append(c);
            }
            if (escaped) throw fail(lineNo, "trailing escape in key");
            if (key.isEmpty()) throw fail(lineNo, "empty key");
            while (i < line.length() && Character.isWhitespace(line.charAt(i))) i++;
            if (i < line.length() && (line.charAt(i) == '=' || line.charAt(i) == ':')) i++;
            while (i < line.length() && Character.isWhitespace(line.charAt(i))) i++;
            String value = unescape(line.substring(i), lineNo);
            out.put(key.toString(), value);
            if (out.size() > IoLimits.maxElements) throw fail(lineNo, "element limit exceeded");
        }

        private String unescape(String raw, int lineNo) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c != '\\') { sb.append(c); continue; }
                if (++i >= raw.length()) throw fail(lineNo, "trailing escape");
                char e = raw.charAt(i);
                switch (e) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'f' -> sb.append('\f');
                    case 'u' -> {
                        if (i + 4 >= raw.length()) throw fail(lineNo, "truncated \\u escape");
                        int code = 0;
                        for (int j = 0; j < 4; j++) {
                            int d = Character.digit(raw.charAt(++i), 16);
                            if (d < 0) throw fail(lineNo, "invalid \\u escape");
                            code = (code << 4) | d;
                        }
                        sb.append((char) code);
                    }
                    default -> sb.append(e);
                }
            }
            return sb.toString();
        }

        private GameException fail(int line, String problem) {
            return new GameException(source + ": properties line " + line + ": " + problem);
        }
    }

    // ------------------------------------------------------------------ INI parser

    private static final class IniParser {
        private final String text;
        private final String source;
        private final Map<String, Map<String, String>> out = new LinkedHashMap<>();

        IniParser(String text, String source) { this.text = text; this.source = source; }

        Map<String, Map<String, String>> parse() {
            Map<String, String> current = out.computeIfAbsent("", k -> new LinkedHashMap<>());
            String[] lines = text.split("\\R", -1);
            StringBuilder logical = new StringBuilder();
            int startLine = 1;
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].strip();
                if (logical.isEmpty()) {
                    if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue;
                    startLine = i + 1;
                }
                boolean continued = line.endsWith("\\");
                logical.append(continued ? line.substring(0, line.length() - 1) : line);
                if (continued) continue;
                String entry = logical.toString();
                logical.setLength(0);
                if (entry.startsWith("[")) {
                    if (!entry.endsWith("]") || entry.length() < 3) throw fail(startLine, "invalid section header");
                    String section = entry.substring(1, entry.length() - 1).trim();
                    if (section.isEmpty()) throw fail(startLine, "empty section name");
                    current = out.computeIfAbsent(section, k -> new LinkedHashMap<>());
                    continue;
                }
                int sep = separator(entry);
                if (sep <= 0) throw fail(startLine, "expected 'key=value'");
                String key = entry.substring(0, sep).trim();
                String value = entry.substring(sep + 1).trim();
                if (key.isEmpty()) throw fail(startLine, "empty key");
                if (current.put(key, value) != null) throw fail(startLine, "duplicate key '" + key + "'");
                if (out.size() > IoLimits.maxElements) throw fail(startLine, "element limit exceeded");
            }
            if (!logical.isEmpty()) throw fail(startLine, "trailing line continuation");
            return out;
        }

        private static int separator(String s) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '=' || c == ':') return i;
            }
            return -1;
        }

        private GameException fail(int line, String problem) {
            return new GameException(source + ": INI line " + line + ": " + problem);
        }
    }
}

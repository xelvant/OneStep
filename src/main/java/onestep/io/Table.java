package onestep.io;

import onestep.core.GameException;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Small in-memory table with a strict RFC 4180 CSV reader/writer.
 *
 * <p>The first non-empty record is the header row. Quoted fields may contain the delimiter,
 * doubled quotes and embedded CR/LF. UTF-8 BOMs are accepted. Every parse error names the
 * source file and the line/column (or row/column) that failed.</p>
 */
public final class Table {
    private static final char DEFAULT_DELIMITER = ',';

    private final List<String> headers;
    private final List<String[]> rows;
    private final List<Integer> rowLines;
    private final char delimiter;
    private final String source;

    public Table(List<String> headers) { this(headers, DEFAULT_DELIMITER, "<table>"); }

    public Table(List<String> headers, char delimiter) { this(headers, delimiter, "<table>"); }

    public Table(List<String> headers, char delimiter, String source) {
        if (headers == null || headers.isEmpty()) throw new GameException("Table: empty header row");
        if (headers.size() > IoLimits.maxElements) {
            throw new GameException("Table: column count exceeds " + IoLimits.maxElements);
        }
        Map<String, Boolean> unique = new LinkedHashMap<>();
        List<String> copy = new ArrayList<>(headers.size());
        for (String h : headers) {
            if (h == null || h.isEmpty()) throw new GameException("Table: empty column name");
            if (unique.put(h, Boolean.TRUE) != null) throw new GameException("Table: duplicate column '" + h + "'");
            copy.add(h);
        }
        checkDelimiter(delimiter, source);
        this.headers = Collections.unmodifiableList(copy);
        this.rows = new ArrayList<>();
        this.rowLines = new ArrayList<>();
        this.delimiter = delimiter;
        this.source = source == null ? "<table>" : source;
    }

    public static void registerIO() {
        IO.registerLoader("csv", (in, name) -> parse(Data.decodeUtf8(Json.readBounded(in, name), name, "CSV"), name, DEFAULT_DELIMITER));
        IO.registerExporter("csv", (value, out, name) -> {
            if (!(value instanceof Table table)) {
                throw new GameException(name + ": CSV exporter expects a Table, got "
                        + (value == null ? "null" : value.getClass().getName()));
            }
            table.write(out, DEFAULT_DELIMITER);
        });
    }

    // ------------------------------------------------------------------ parse

    public static Table parse(String text) { return parse(text, "<csv>", DEFAULT_DELIMITER); }

    public static Table parse(String text, char delimiter) { return parse(text, "<csv>", delimiter); }

    public static Table parse(String text, String source, char delimiter) {
        String name = source == null ? "<csv>" : source;
        checkDelimiter(delimiter, name);
        if (text == null) throw new GameException(name + ": CSV: null input");
        CsvParser parser = new CsvParser(text, name, delimiter);
        return parser.parse();
    }

    public static Table read(Path path) { return read(path, DEFAULT_DELIMITER); }

    public static Table read(Path path, char delimiter) {
        String name = String.valueOf(path);
        byte[] bytes = Data.readFile(path, "CSV");
        return parse(Data.decodeUtf8(bytes, name, "CSV"), name, delimiter);
    }

    private static final class CsvParser {
        private final String s;
        private final String source;
        private final char delimiter;
        private int pos;
        private int line = 1;
        private int column = 1;
        private int recordLine = 1;
        private Table table;

        CsvParser(String s, String source, char delimiter) {
            this.s = s.startsWith("\uFEFF") ? s.substring(1) : s;
            this.source = source;
            this.delimiter = delimiter;
        }

        Table parse() {
            List<List<String>> records = new ArrayList<>();
            List<Integer> lines = new ArrayList<>();
            List<String> field = new ArrayList<>();
            StringBuilder value = new StringBuilder();
            boolean quoted = false;
            boolean justClosedQuote = false;
            boolean fieldStarted = false;
            boolean recordHasContent = false;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (quoted) {
                    if (c == '"') {
                        advance();
                        if (pos < s.length() && s.charAt(pos) == '"') {
                            append('"', value);
                        } else {
                            quoted = false;
                            justClosedQuote = true;
                        }
                    } else {
                        append(c, value);
                    }
                    continue;
                }
                if (justClosedQuote && c != delimiter && c != '\r' && c != '\n') {
                    fail("unexpected character after closing quote");
                }
                if (c == '"') {
                    if (fieldStarted || value.length() > 0) fail("unexpected quote inside unquoted field");
                    quoted = true;
                    fieldStarted = true;
                    recordHasContent = true;
                    justClosedQuote = false;
                    advance();
                } else if (c == delimiter) {
                    field.add(value.toString());
                    value.setLength(0);
                    fieldStarted = false;
                    recordHasContent = true;
                    justClosedQuote = false;
                    advance();
                } else if (c == '\r' || c == '\n') {
                    field.add(value.toString());
                    value.setLength(0);
                    if (recordHasContent || field.size() > 1 || !field.get(0).isEmpty()) {
                        records.add(new ArrayList<>(field));
                        lines.add(recordLine);
                    }
                    field.clear();
                    fieldStarted = false;
                    recordHasContent = false;
                    justClosedQuote = false;
                    newline();
                    recordLine = line;
                } else {
                    append(c, value);
                    fieldStarted = true;
                    recordHasContent = true;
                }
            }
            if (quoted) fail("unterminated quoted field");
            if (recordHasContent || !value.isEmpty() || !field.isEmpty()) {
                field.add(value.toString());
                records.add(field);
                lines.add(recordLine);
            }
            if (records.isEmpty()) throw fail("missing header row");
            List<String> header = records.get(0);
            table = new Table(header, delimiter, source);
            for (int r = 1; r < records.size(); r++) {
                List<String> record = records.get(r);
                if (record.size() != header.size()) {
                    throw new GameException(source + ": CSV row " + r + " (line " + lines.get(r) + "): expected "
                            + header.size() + " columns, found " + record.size());
                }
                table.rows.add(record.toArray(new String[0]));
                table.rowLines.add(lines.get(r));
            }
            if ((long) table.rows.size() * table.headers.size() > IoLimits.maxElements) {
                throw new GameException(source + ": CSV: element count exceeds " + IoLimits.maxElements);
            }
            return table;
        }

        private void append(char c, StringBuilder value) {
            if (value.length() >= IoLimits.maxStringBytes) fail("field exceeds limit " + IoLimits.maxStringBytes);
            value.append(c);
            advance();
        }

        private void advance() {
            pos++;
            column++;
        }

        private void newline() {
            char c = s.charAt(pos++);
            if (c == '\r' && pos < s.length() && s.charAt(pos) == '\n') pos++;
            line++;
            column = 1;
        }

        private GameException fail(String problem) {
            return new GameException(source + ": CSV line " + line + " column " + column + ": " + problem);
        }
    }

    private static void checkDelimiter(char delimiter, String source) {
        if (delimiter == '"' || delimiter == '\r' || delimiter == '\n' || delimiter == '\0' || delimiter > 0x7F) {
            throw new GameException((source == null ? "<csv>" : source)
                    + ": CSV: invalid delimiter '\\u" + Integer.toHexString(delimiter) + "'");
        }
    }

    // ------------------------------------------------------------------ access

    public List<String> headers() { return headers; }
    List<String[]> rawRows() { return rows; }
    public List<Row> rows() {
        List<Row> out = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) out.add(new Row(i));
        return Collections.unmodifiableList(out);
    }
    public int size() { return rows.size(); }
    public int rowCount() { return size(); }
    public int columnCount() { return headers.size(); }
    public char delimiter() { return delimiter; }
    public String source() { return source; }
    public int indexOf(String header) { return headers.indexOf(header); }

    public String get(int row, int column) {
        checkRow(row);
        if (column < 0 || column >= headers.size()) throw cellFail(row, column, "column index out of range");
        return rows.get(row)[column];
    }

    public String get(int row, String header) {
        int col = requireColumn(header);
        return get(row, col);
    }

    public int getInt(int row, String header) { return (int) parseIntegral(row, header, Integer.class); }
    public int getInt(int row, int column) { return (int) parseIntegral(row, column, Integer.class); }
    public long getLong(int row, String header) { return parseIntegral(row, header, Long.class); }
    public long getLong(int row, int column) { return parseIntegral(row, column, Long.class); }
    public float getFloat(int row, String header) { return (float) parseFloating(row, header, Float.class); }
    public float getFloat(int row, int column) { return (float) parseFloating(row, column, Float.class); }
    public double getDouble(int row, String header) { return parseFloating(row, header, Double.class); }
    public double getDouble(int row, int column) { return parseFloating(row, column, Double.class); }

    public boolean getBool(int row, String header) { return parseBool(get(row, header), row, header); }
    public boolean getBool(int row, int column) { return parseBool(get(row, column), row, String.valueOf(column)); }

    public List<String> column(String header) {
        int col = requireColumn(header);
        List<String> out = new ArrayList<>(rows.size());
        for (String[] row : rows) out.add(row[col]);
        return Collections.unmodifiableList(out);
    }

    private int requireColumn(String header) {
        int col = indexOf(header);
        if (col < 0) throw new GameException(source + ": CSV: unknown column '" + header + "'");
        return col;
    }

    private void checkRow(int row) {
        if (row < 0 || row >= rows.size()) {
            throw new GameException(source + ": CSV: row " + row + " out of range (0.." + (rows.size() - 1) + ")");
        }
    }

    private long parseIntegral(int row, String header, Class<?> type) {
        return parseIntegral(row, requireColumn(header), type);
    }

    private long parseIntegral(int row, int column, Class<?> type) {
        String raw = get(row, column).trim();
        try {
            long value = Long.parseLong(raw);
            if (type == Integer.class && (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE)) {
                throw new NumberFormatException("int overflow");
            }
            return value;
        } catch (NumberFormatException e) {
            throw cellFail(row, column, "'" + raw + "' is not a valid " + type.getSimpleName());
        }
    }

    private double parseFloating(int row, String header, Class<?> type) {
        return parseFloating(row, requireColumn(header), type);
    }

    private double parseFloating(int row, int column, Class<?> type) {
        String raw = get(row, column).trim();
        try {
            double value = Double.parseDouble(raw);
            if (!Double.isFinite(value)) throw new NumberFormatException("non-finite value");
            if (type == Float.class && (value > Float.MAX_VALUE || value < -Float.MAX_VALUE)) {
                throw new NumberFormatException("float overflow");
            }
            return value;
        } catch (NumberFormatException e) {
            throw cellFail(row, column, "'" + raw + "' is not a valid " + type.getSimpleName());
        }
    }

    private boolean parseBool(String raw, int row, String label) {
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if (v.equals("true") || v.equals("1") || v.equals("yes") || v.equals("y") || v.equals("on")) return true;
        if (v.equals("false") || v.equals("0") || v.equals("no") || v.equals("n") || v.equals("off")) return false;
        throw new GameException(source + ": CSV row " + row + " column '" + label + "': '"
                + raw + "' is not a boolean");
    }

    private GameException cellFail(int row, int column, String problem) {
        String label = column >= 0 && column < headers.size() ? headers.get(column) : String.valueOf(column);
        return new GameException(source + ": CSV row " + row + " (line " + rowLines.get(row) + ") column '"
                + label + "': " + problem);
    }

    /** A header-keyed view of one row, with typed getters. */
    public final class Row extends AbstractMap<String, String> {
        private final int row;
        private final String[] cells;

        private Row(int row) { this.row = row; this.cells = rows.get(row); }

        public int index() { return row; }
        public String get(int column) { return Table.this.get(row, column); }
        @Override public String get(Object key) {
            if (key instanceof Integer i) return get(i);
            return Table.this.get(row, String.valueOf(key));
        }
        public int getInt(String header) { return Table.this.getInt(row, header); }
        public long getLong(String header) { return Table.this.getLong(row, header); }
        public float getFloat(String header) { return Table.this.getFloat(row, header); }
        public double getDouble(String header) { return Table.this.getDouble(row, header); }
        public boolean getBool(String header) { return Table.this.getBool(row, header); }
        public String getString(String header) { return get(header); }

        @Override public Set<Entry<String, String>> entrySet() {
            Set<Entry<String, String>> out = new LinkedHashSet<>();
            for (int i = 0; i < headers.size(); i++) {
                out.add(new AbstractMap.SimpleImmutableEntry<>(headers.get(i), cells[i]));
            }
            return Collections.unmodifiableSet(out);
        }

        public Iterator<Entry<String, String>> iterator() { return entrySet().iterator(); }
    }

    // ------------------------------------------------------------------ write

    /** Writes this table as UTF-8 CSV (no BOM), quoting only when RFC 4180 requires it. */
    public void save(Path path) { save(path, delimiter); }

    public void save(Path path, char delimiter) {
        String name = String.valueOf(path);
        checkDelimiter(delimiter, name);
        Data.writeAtomic(path, Data.toCsv(this, delimiter, name).getBytes(StandardCharsets.UTF_8));
    }

    /** Streams this table as UTF-8 CSV; used by the IO exporter. */
    public void write(OutputStream out, char delimiter) throws IOException {
        checkDelimiter(delimiter, source);
        out.write(Data.toCsv(this, delimiter, source).getBytes(StandardCharsets.UTF_8));
    }

    @Override public String toString() { return "Table" + headers + " (" + rows.size() + " rows)"; }
}

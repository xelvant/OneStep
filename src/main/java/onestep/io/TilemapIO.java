package onestep.io;

import onestep.core.GameException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tiled TMX/TMJ import and export. XML is parsed with external entities and DTD loading
 * completely disabled, and every document is bounded by {@link IoLimits} before and after
 * parsing. Failures are always {@link GameException}s naming the file and the problem.
 */
public final class TilemapIO {
    /** A rectangular tile layer with one 32-bit gid per cell. */
    public record Layer(String name, int width, int height, int[] data,
                        boolean visible, float opacity, Map<String, String> properties) {
        public Layer {
            if (data == null) throw fail(String.valueOf(name), "null layer data");
            if ((long) width * height != data.length) {
                throw fail(String.valueOf(name), "layer data length does not match dimensions");
            }
            data = data.clone();
            properties = properties == null ? Map.of() : Map.copyOf(properties);
        }

        public int tile(int x, int y) {
            if (x < 0 || y < 0 || x >= width || y >= height) return 0;
            return data[y * width + x];
        }
    }

    /** Minimal Tiled map: dimensions plus ordered tile layers and string properties. */
    public record Tilemap(int width, int height, int tileWidth, int tileHeight,
                          List<Layer> layers, Map<String, String> properties) {
        public Tilemap {
            if (layers == null) throw fail("tilemap", "null layer list");
            layers = List.copyOf(layers);
            properties = properties == null ? Map.of() : Map.copyOf(properties);
        }

        public Layer layer(String name) {
            for (Layer l : layers) if (l.name().equals(name)) return l;
            return null;
        }
    }

    private TilemapIO() { }

    // ------------------------------------------------------------------ API

    /** Imports Tiled TMX/TSX XML or Tiled JSON ({@code .tmj}/{@code .json}). */
    public static Tilemap importTiled(String path) {
        if (path == null || path.isBlank()) throw fail("path", "empty input path");
        String text = FontIO.readText(path);
        String label = FontIO.checkPathSyntax(path, path, true);
        String ext = IoPaths.extension(path);
        String trimmed = text.trim();
        if (ext.equals("tmx") || ext.equals("tsx") || trimmed.startsWith("<")) {
            if (ext.equals("tsx")) throw fail(label, "TSX is a tileset, not a map");
            return parseTmx(text, label, parentOf(label));
        }
        if (ext.equals("tmj") || ext.equals("json") || trimmed.startsWith("{")) {
            return parseTiledJson(text, label);
        }
        throw fail(label, "unrecognized Tiled format (expected .tmx/.tmj/.json)");
    }

    public static Tilemap importTiled(Path path) {
        return importTiled(path == null ? null : path.toString());
    }

    /** LDtk import is intentionally not implemented. */
    public static Tilemap importLdtk(String path) {
        String label = path == null || path.isBlank() ? "path" : FontIO.checkPathSyntax(path, path, true);
        throw new GameException(label + ": LDtk import NOT DONE");
    }

    public static Tilemap importLdtk(Path path) {
        return importLdtk(path == null ? null : path.toString());
    }

    /** Writes TMX for any path except .json/.tmj, which are written as Tiled JSON. */
    public static void exportTiled(Tilemap map, Path out) {
        if (out == null) throw fail("out", "missing output path");
        String label = FontIO.checkOutputPath(out.toString(), "out");
        if (map == null) throw fail(label, "null tilemap");
        validateMap(map, label);
        String ext = IoPaths.extension(label);
        String text = ext.equals("json") || ext.equals("tmj") ? toTiledJson(map) : toTmx(map);
        try {
            Files.writeString(out, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new GameException(label + ": cannot write tilemap: " + e.getMessage(), e);
        }
    }

    public static void exportTiled(Tilemap map, String out) {
        exportTiled(map, FontIO.toPath(out, "out"));
    }

    /** Registers Tiled formats with the central IO registry. */
    public static void registerIO() {
        IO.registerLoader("tmx", (in, name) -> parseTmx(FontIO.readText(in, name), name, parentOf(name)));
        IO.registerLoader("tsx", (in, name) -> parseTsx(FontIO.readText(in, name), name));
        IO.registerLoader("tmj", (in, name) -> parseTiledJson(FontIO.readText(in, name), name));
        IO.<Tilemap>registerExporter("tmx", (map, out, name) -> {
            validateMap(map, String.valueOf(name));
            try {
                out.write(toTmx(map).getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException e) {
                throw new GameException(name + ": cannot write TMX: " + e.getMessage(), e);
            }
        });
        IO.<Tilemap>registerExporter("tmj", (map, out, name) -> {
            validateMap(map, String.valueOf(name));
            try {
                out.write(toTiledJson(map).getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException e) {
                throw new GameException(name + ": cannot write tilemap JSON: " + e.getMessage(), e);
            }
        });
    }

    // ------------------------------------------------------------------- TMX

    private static Tilemap parseTmx(String text, String file, Path parent) {
        String label = FontIO.checkPathSyntax(file, file, true);
        Document doc = secureXml(text, label);
        checkDomLimits(doc, label);
        Element root = doc.getDocumentElement();
        if (root == null || !"map".equals(root.getTagName())) {
            throw fail(label, "root element is not <map>");
        }
        int w = intAttr(root, "width", 1, IoLimits.maxImageDimension, label);
        int h = intAttr(root, "height", 1, IoLimits.maxImageDimension, label);
        int tw = intAttr(root, "tilewidth", 1, IoLimits.maxImageDimension, label);
        int th = intAttr(root, "tileheight", 1, IoLimits.maxImageDimension, label);
        Map<String, String> props = new HashMap<>();
        List<Layer> layers = new ArrayList<>();

        for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() != Node.ELEMENT_NODE) continue;
            Element child = (Element) n;
            switch (child.getTagName()) {
                case "properties" -> readPropertyElements(child, props, "", label);
                case "tileset" -> parseTilesetRef(child, label, parent, props);
                case "layer" -> layers.add(parseTmxLayer(child, label));
                case "objectgroup", "imagelayer" -> { /* metadata only; no tile gids */ }
                default -> throw fail(label, "unsupported map element <" + child.getTagName() + ">");
            }
            if (layers.size() > IoLimits.maxElements) throw fail(label, "too many layers");
        }
        return new Tilemap(w, h, tw, th, layers, props);
    }

    private static Layer parseTmxLayer(Element element, String file) {
        String name = element.getAttribute("name");
        if (name.isBlank()) name = "layer";
        int w = intAttr(element, "width", 1, IoLimits.maxImageDimension, file);
        int h = intAttr(element, "height", 1, IoLimits.maxImageDimension, file);
        boolean visible = !element.getAttribute("visible").equals("0");
        float opacity = 1f;
        if (element.hasAttribute("opacity")) {
            try {
                opacity = Float.parseFloat(element.getAttribute("opacity").trim());
            } catch (NumberFormatException e) {
                throw fail(file, "invalid layer opacity");
            }
            if (!Float.isFinite(opacity) || opacity < 0f || opacity > 1f) {
                throw fail(file, "layer opacity out of range");
            }
        }
        Element data = firstChild(element, "data");
        if (data == null) throw fail(file, "layer '" + name + "' has no <data>");
        int[] gids = parseTmxData(data, w, h, file);
        Map<String, String> props = new HashMap<>();
        for (Node n = element.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE && ((Element) n).getTagName().equals("properties")) {
                readPropertyElements((Element) n, props, "", file);
            }
        }
        return new Layer(name, w, h, gids, visible, opacity, props);
    }

    private static int[] parseTmxData(Element data, int w, int h, String file) {
        long expected = (long) w * h;
        if (expected > IoLimits.maxElements) throw fail(file, "layer has too many tiles: " + expected);
        String encoding = data.getAttribute("encoding").trim().toLowerCase(Locale.ROOT);
        String compression = data.getAttribute("compression").trim().toLowerCase(Locale.ROOT);
        int[] gids;
        if (encoding.equals("csv")) {
            gids = parseCsv(data.getTextContent(), expected, file);
        } else if (encoding.equals("base64")) {
            gids = parseBase64(data.getTextContent(), compression, expected, file);
        } else if (encoding.isEmpty()) {
            List<Integer> values = new ArrayList<>();
            for (Node n = data.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (n.getNodeType() != Node.ELEMENT_NODE || !((Element) n).getTagName().equals("tile")) continue;
                long gid = longAttr((Element) n, "gid", file);
                if (gid > 0xFFFFFFFFL) throw fail(file, "tile gid out of range");
                values.add((int) gid);
                if (values.size() > expected) throw fail(file, "too many <tile> entries");
            }
            if (values.size() != expected) throw fail(file, "tile count " + values.size() + " != " + expected);
            gids = new int[values.size()];
            for (int i = 0; i < gids.length; i++) gids[i] = values.get(i);
        } else {
            throw fail(file, "unsupported TMX data encoding '" + encoding + "'");
        }
        return gids;
    }

    private static int[] parseCsv(String text, long expected, String file) {
        String s = text.trim();
        if (s.endsWith(",")) throw fail(file, "malformed CSV tile data");
        int[] out = new int[(int) expected];
        int index = 0, i = 0;
        while (i < s.length()) {
            while (i < s.length() && (s.charAt(i) == ',' || isSpace(s.charAt(i)))) i++;
            if (i >= s.length()) break;
            int start = i;
            while (i < s.length() && s.charAt(i) != ',') i++;
            String token = s.substring(start, i).trim();
            long value;
            try {
                value = Long.parseLong(token);
            } catch (NumberFormatException e) {
                throw fail(file, "invalid tile gid '" + token + "'");
            }
            if (value < 0 || value > 0xFFFFFFFFL) throw fail(file, "tile gid out of range: " + token);
            if (index >= expected) throw fail(file, "too many tile gids");
            out[index++] = (int) value;
        }
        if (index != expected) throw fail(file, "tile count " + index + " != " + expected);
        return out;
    }

    private static int[] parseBase64(String text, String compression, long expected, String file) {
        StringBuilder clean = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isSpace(c)) continue;
            if (!(c >= 'A' && c <= 'Z') && !(c >= 'a' && c <= 'z') && !(c >= '0' && c <= '9')
                    && c != '+' && c != '/' && c != '=') {
                throw fail(file, "invalid base64 tile data");
            }
            clean.append(c);
        }
        if (clean.length() == 0 || clean.length() % 4 != 0) throw fail(file, "malformed base64 tile data");
        if (clean.length() > IoLimits.maxInflateBytes * 2) throw fail(file, "base64 tile data too large");
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(clean.toString());
        } catch (IllegalArgumentException e) {
            throw fail(file, "malformed base64 tile data");
        }
        long needLong = expected * 4L;
        if (needLong > IoLimits.maxInflateBytes || needLong > Integer.MAX_VALUE) {
            throw fail(file, "decoded tile data too large: " + needLong);
        }
        int need = (int) needLong;
        byte[] bytes = switch (compression) {
            case "", "none" -> raw;
            case "zlib" -> inflate(raw, need, file, true);
            case "gzip" -> inflate(raw, need, file, false);
            default -> throw fail(file, "unsupported TMX compression '" + compression + "'");
        };
        if (bytes.length != need) throw fail(file, "decoded tile data size mismatch");
        ByteReader reader = ByteReader.of(bytes, file).littleEndian();
        int[] out = new int[(int) expected];
        for (int i = 0; i < out.length; i++) {
            long gid = Integer.toUnsignedLong(reader.readInt());
            if (gid > 0xFFFFFFFFL) throw fail(file, "tile gid out of range");
            out[i] = (int) gid;
        }
        return out;
    }

    private static byte[] inflate(byte[] raw, int need, String file, boolean zlib) {
        byte[] out = new byte[need];
        int total = 0;
        try (java.io.InputStream in = zlib
                ? new java.util.zip.InflaterInputStream(new ByteArrayInputStream(raw))
                : new java.util.zip.GZIPInputStream(new ByteArrayInputStream(raw))) {
            while (total < need) {
                int n = in.read(out, total, need - total);
                if (n < 0) break;
                total += n;
            }
            if (total != need || in.read() != -1) throw fail(file, "compressed tile data size mismatch");
            return out;
        } catch (IOException e) {
            throw new GameException(file + ": cannot decompress tile data: " + e.getMessage(), e);
        }
    }

    private static void parseTilesetRef(Element element, String file, Path parent,
                                        Map<String, String> props) {
        if (!element.hasAttribute("source")) {
            collectProperties(element, props, "tileset.", file);
            return;
        }
        String source = embeddedPath(element.getAttribute("source"), file);
        if (parent == null) return; // stream loader: no filesystem root available
        Path resolved = IoPaths.resolveUnder(parent, source, file);
        if (!Files.isRegularFile(resolved)) return;
        String tsxText = FontIO.readText(resolved.toString());
        Document tsxDoc = secureXml(tsxText, resolved.toString());
        checkDomLimits(tsxDoc, resolved.toString());
        Element root = tsxDoc.getDocumentElement();
        if (root == null || !"tileset".equals(root.getTagName())) {
            throw fail(resolved.toString(), "root element is not <tileset>");
        }
        collectProperties(root, props, "tileset." + source + ".", resolved.toString());
        for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() != Node.ELEMENT_NODE || !((Element) n).getTagName().equals("tile")) continue;
            Element tile = (Element) n;
            long id = longAttr(tile, "id", resolved.toString());
            collectProperties(tile, props, "tile." + id + ".", resolved.toString());
        }
    }

    private static void collectProperties(Element element, Map<String, String> out,
                                          String prefix, String file) {
        Element container = firstChild(element, "properties");
        if (container != null) readPropertyElements(container, out, prefix, file);
    }

    private static void readPropertyElements(Element container, Map<String, String> out,
                                             String prefix, String file) {
        for (Node n = container.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() != Node.ELEMENT_NODE || !((Element) n).getTagName().equals("property")) continue;
            Element p = (Element) n;
            String name = p.getAttribute("name");
            String value = p.hasAttribute("value") ? p.getAttribute("value") : p.getTextContent().trim();
            if (name.isBlank() || name.length() > IoLimits.maxStringBytes
                    || value.length() > IoLimits.maxStringBytes) {
                throw fail(file, "invalid tilemap property");
            }
            out.put(prefix + name, value);
            if (out.size() > IoLimits.maxElements) throw fail(file, "too many tilemap properties");
        }
    }

    /** Parses a TSX document on its own, exposing its properties as a map-like result. */
    private static Map<String, String> parseTsx(String text, String file) {
        String label = FontIO.checkPathSyntax(file, file, true);
        Document doc = secureXml(text, label);
        checkDomLimits(doc, label);
        Element root = doc.getDocumentElement();
        if (root == null || !"tileset".equals(root.getTagName())) {
            throw fail(label, "root element is not <tileset>");
        }
        Map<String, String> out = new HashMap<>();
        collectProperties(root, out, "", label);
        return out;
    }

    // -------------------------------------------------------------- Tiled JSON

    private static Tilemap parseTiledJson(String text, String file) {
        String label = FontIO.checkPathSyntax(file, file, true);
        Object root = SpriteIO.Json.parse(text, label);
        Map<String, Object> obj = SpriteIO.obj(root, label, "root");
        int w = SpriteIO.intVal(obj.get("width"), label, "width");
        int h = SpriteIO.intVal(obj.get("height"), label, "height");
        int tw = SpriteIO.intVal(obj.get("tilewidth"), label, "tilewidth");
        int th = SpriteIO.intVal(obj.get("tileheight"), label, "tileheight");
        IoLimits.checkDimension(w, h, label);
        IoLimits.checkDimension(tw, th, label);
        Map<String, String> props = jsonProperties(obj.get("properties"), label);
        if (obj.get("tilesets") instanceof List<?> tilesets) {
            for (Object value : tilesets) {
                Map<String, Object> ts = SpriteIO.obj(value, label, "tileset");
                if (ts.get("source") instanceof String src) {
                    String safe = embeddedPath(src, label);
                    Path parent = parentOf(label);
                    if (parent != null) {
                        Path resolved = IoPaths.resolveUnder(parent, safe, label);
                        if (Files.isRegularFile(resolved)) {
                            FontIO.readText(resolved.toString());
                        }
                    }
                }
            }
        }
        List<Layer> layers = new ArrayList<>();
        if (obj.get("layers") instanceof List<?> list) {
            for (Object value : list) {
                Map<String, Object> l = SpriteIO.obj(value, label, "layer");
                String type = l.containsKey("type") ? SpriteIO.str(l.get("type"), label, "layer.type") : "tilelayer";
                Map<String, String> layerProps = jsonProperties(l.get("properties"), label);
                if (!type.equals("tilelayer")) continue;
                String name = l.containsKey("name") ? SpriteIO.str(l.get("name"), label, "layer.name") : "layer";
                int lw = SpriteIO.intVal(l.get("width"), label, "layer.width");
                int lh = SpriteIO.intVal(l.get("height"), label, "layer.height");
                if (lw <= 0 || lh <= 0 || lw > IoLimits.maxImageDimension || lh > IoLimits.maxImageDimension) {
                    throw fail(label, "invalid layer dimensions for '" + name + "'");
                }
                long expected = (long) lw * lh;
                if (expected > IoLimits.maxElements) throw fail(label, "layer has too many tiles");
                int[] gids;
                Object data = l.get("data");
                if (data instanceof List<?> values) {
                    if (values.size() != expected) throw fail(label, "layer data length mismatch");
                    gids = new int[(int) expected];
                    for (int i = 0; i < gids.length; i++) {
                        long gid = SpriteIO.intVal(values.get(i), label, "layer.data[" + i + "]");
                        if (gid < 0 || gid > 0xFFFFFFFFL) throw fail(label, "tile gid out of range");
                        gids[i] = (int) gid;
                    }
                } else if (data instanceof String encoded) {
                    String compression = l.containsKey("compression")
                            ? SpriteIO.str(l.get("compression"), label, "layer.compression") : "";
                    gids = parseBase64(encoded, compression, expected, label);
                } else {
                    throw fail(label, "layer '" + name + "' has no data array");
                }
                boolean visible = !l.containsKey("visible") || SpriteIO.boolVal(l.get("visible"), label, "layer.visible");
                float opacity = 1f;
                if (l.containsKey("opacity")) {
                    Object o = l.get("opacity");
                    double d = o instanceof Double dd ? dd : SpriteIO.intVal(o, label, "layer.opacity");
                    if (!Double.isFinite(d) || d < 0 || d > 1) throw fail(label, "layer opacity out of range");
                    opacity = (float) d;
                }
                layers.add(new Layer(name, lw, lh, gids, visible, opacity, layerProps));
                if (layers.size() > IoLimits.maxElements) throw fail(label, "too many layers");
            }
        }
        return new Tilemap(w, h, tw, th, layers, props);
    }

    private static Map<String, String> jsonProperties(Object node, String file) {
        Map<String, String> out = new HashMap<>();
        if (node instanceof List<?> list) {
            for (Object value : list) {
                Map<String, Object> p = SpriteIO.obj(value, file, "property");
                String name = SpriteIO.str(p.get("name"), file, "property.name");
                Object v = p.get("value");
                String text = v instanceof String s ? s : String.valueOf(v);
                if (name.length() > IoLimits.maxStringBytes || text.length() > IoLimits.maxStringBytes) {
                    throw fail(file, "property too large");
                }
                out.put(name, text);
                if (out.size() > IoLimits.maxElements) throw fail(file, "too many properties");
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ export

    private static void validateMap(Tilemap map, String file) {
        if (map == null) throw fail(file, "null tilemap");
        IoLimits.checkDimension(map.width(), map.height(), file);
        IoLimits.checkDimension(map.tileWidth(), map.tileHeight(), file);
        for (Layer layer : map.layers()) {
            if (layer == null) throw fail(file, "null layer");
            if (layer.width() <= 0 || layer.height() <= 0
                    || layer.width() > IoLimits.maxImageDimension || layer.height() > IoLimits.maxImageDimension) {
                throw fail(file, "invalid layer dimensions");
            }
            if ((long) layer.width() * layer.height() != layer.data().length) {
                throw fail(file, "layer data length mismatch");
            }
        }
    }

    private static String toTmx(Tilemap map) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<map version=\"1.2\" orientation=\"orthogonal\" renderorder=\"right-down\" ")
                .append("width=\"").append(map.width()).append("\" height=\"").append(map.height())
                .append("\" tilewidth=\"").append(map.tileWidth())
                .append("\" tileheight=\"").append(map.tileHeight()).append("\">\n");
        writeXmlProperties(sb, map.properties(), "", "  ");
        for (Layer layer : map.layers()) {
            sb.append("  <layer name=\"").append(xml(layer.name()))
                    .append("\" width=\"").append(layer.width())
                    .append("\" height=\"").append(layer.height())
                    .append("\" visible=\"").append(layer.visible() ? 1 : 0)
                    .append("\" opacity=\"").append(layer.opacity()).append("\">\n");
            writeXmlProperties(sb, layer.properties(), "", "    ");
            sb.append("    <data encoding=\"csv\">");
            int[] d = layer.data();
            for (int i = 0; i < d.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(Integer.toUnsignedString(d[i]));
            }
            sb.append("</data>\n  </layer>\n");
        }
        return sb.append("</map>\n").toString();
    }

    private static void writeXmlProperties(StringBuilder sb, Map<String, String> props,
                                           String prefix, String indent) {
        if (props.isEmpty()) return;
        sb.append(indent).append("<properties>\n");
        for (Map.Entry<String, String> e : props.entrySet()) {
            if (!e.getKey().startsWith(prefix)) continue;
            sb.append(indent).append("  <property name=\"")
                    .append(xml(e.getKey().substring(prefix.length())))
                    .append("\" value=\"").append(xml(e.getValue())).append("\"/>\n");
        }
        sb.append(indent).append("</properties>\n");
    }

    private static String toTiledJson(Tilemap map) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"compressionlevel\":-1,\"height\":").append(map.height())
                .append(",\"infinite\":false,\"layers\":[");
        for (int i = 0; i < map.layers().size(); i++) {
            Layer l = map.layers().get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"data\":[");
            int[] d = l.data();
            for (int j = 0; j < d.length; j++) {
                if (j > 0) sb.append(',');
                sb.append(Integer.toUnsignedString(d[j]));
            }
            sb.append("],\"height\":").append(l.height())
                    .append(",\"id\":").append(i + 1)
                    .append(",\"name\":").append(SpriteIO.Json.quote(l.name()))
                    .append(",\"opacity\":").append(l.opacity())
                    .append(",\"type\":\"tilelayer\",\"visible\":").append(l.visible())
                    .append(",\"width\":").append(l.width()).append(",\"x\":0,\"y\":0");
            if (!l.properties().isEmpty()) {
                sb.append(",\"properties\":[");
                boolean first = true;
                for (Map.Entry<String, String> e : l.properties().entrySet()) {
                    if (!first) sb.append(',');
                    first = false;
                    sb.append("{\"name\":").append(SpriteIO.Json.quote(e.getKey()))
                            .append(",\"type\":\"string\",\"value\":")
                            .append(SpriteIO.Json.quote(e.getValue())).append('}');
                }
                sb.append(']');
            }
            sb.append('}');
        }
        sb.append("],\"orientation\":\"orthogonal\",\"tileheight\":").append(map.tileHeight())
                .append(",\"tilewidth\":").append(map.tileWidth())
                .append(",\"type\":\"map\",\"version\":\"1.10\",\"width\":").append(map.width());
        if (!map.properties().isEmpty()) {
            sb.append(",\"properties\":[");
            boolean first = true;
            for (Map.Entry<String, String> e : map.properties().entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"name\":").append(SpriteIO.Json.quote(e.getKey()))
                        .append(",\"type\":\"string\",\"value\":")
                        .append(SpriteIO.Json.quote(e.getValue())).append('}');
            }
            sb.append(']');
        }
        return sb.append('}').toString();
    }

    // ------------------------------------------------------------ XML safety

    private static Document secureXml(String text, String file) {
        String label = FontIO.checkPathSyntax(file, file, true);
        preScanXml(text, label);
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            setFeature(factory, XMLConstants.FEATURE_SECURE_PROCESSING, true, label);
            setFeature(factory, "http://apache.org/xml/features/disallow-doctype-decl", true, label);
            setFeature(factory, "http://xml.org/sax/features/external-general-entities", false, label);
            setFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false, label);
            setFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false, label);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setValidating(false);
            factory.setNamespaceAware(false);
            factory.setIgnoringComments(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            builder.setErrorHandler(new ErrorHandler() {
                @Override public void warning(SAXParseException e) { }
                @Override public void error(SAXParseException e) throws SAXException { throw e; }
                @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
            });
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            return builder.parse(new ByteArrayInputStream(bytes));
        } catch (ParserConfigurationException e) {
            throw new GameException(label + ": cannot disable XML external entities: " + e.getMessage(), e);
        } catch (SAXException e) {
            String where = e instanceof SAXParseException p
                    ? " at line " + p.getLineNumber() + ", column " + p.getColumnNumber() : "";
            throw new GameException(label + ": malformed/hostile XML" + where + ": " + e.getMessage(), e);
        } catch (IOException e) {
            throw new GameException(label + ": cannot parse XML: " + e.getMessage(), e);
        }
    }

    private static void setFeature(DocumentBuilderFactory factory, String name,
                                   boolean value, String file) throws ParserConfigurationException {
        try {
            factory.setFeature(name, value);
        } catch (ParserConfigurationException e) {
            // Fail closed: a parser that cannot disable DTDs/external entities is unusable here.
            throw new ParserConfigurationException(file + ": unsupported XML safety feature " + name);
        }
    }

    /** Cheap linear pre-scan: rejects DTDs and pathological nesting before a DOM is built. */
    private static void preScanXml(String text, String file) {
        int depth = 0, elements = 0;
        int i = 0, n = text.length();
        while (i < n) {
            int lt = text.indexOf('<', i);
            if (lt < 0) break;
            if (text.startsWith("<!--", lt)) {
                int end = text.indexOf("-->", lt + 4);
                if (end < 0) throw fail(file, "unterminated XML comment");
                i = end + 3;
                continue;
            }
            if (text.startsWith("<![CDATA[", lt)) {
                int end = text.indexOf("]]>", lt + 9);
                if (end < 0) throw fail(file, "unterminated XML CDATA");
                i = end + 3;
                continue;
            }
            if (text.regionMatches(true, lt, "<!DOCTYPE", 0, 9)) {
                throw fail(file, "XML DOCTYPE is not allowed");
            }
            if (text.startsWith("<?", lt)) {
                int end = text.indexOf('>', lt + 2);
                if (end < 0) throw fail(file, "unterminated XML declaration");
                i = end + 1;
                continue;
            }
            if (text.startsWith("<!", lt)) throw fail(file, "XML declarations other than elements are not allowed");
            int end = lt + 1;
            char quote = 0;
            while (end < n) {
                char c = text.charAt(end++);
                if (quote != 0) {
                    if (c == quote) quote = 0;
                } else if (c == '"' || c == '\'') quote = c;
                else if (c == '>') break;
            }
            if (end > n) throw fail(file, "unterminated XML tag");
            boolean closing = text.charAt(lt + 1) == '/';
            boolean selfClosing = end >= 2 && text.charAt(end - 2) == '/';
            if (closing) depth--;
            else {
                elements++;
                if (elements > IoLimits.maxElements) throw fail(file, "too many XML elements");
                depth++;
            }
            if (selfClosing && !closing) depth--;
            if (depth < 0 || depth > IoLimits.maxNestingDepth) {
                throw fail(file, "XML nesting depth " + depth + " out of range");
            }
            i = end;
        }
        if (depth != 0) throw fail(file, "unbalanced XML nesting");
    }

    private static void checkDomLimits(Document doc, String file) {
        ArrayDeque<Object[]> stack = new ArrayDeque<>();
        stack.push(new Object[]{doc, 0});
        int elements = 0;
        while (!stack.isEmpty()) {
            Object[] item = stack.pop();
            Node node = (Node) item[0];
            int depth = (Integer) item[1];
            if (depth > IoLimits.maxNestingDepth) throw fail(file, "XML nesting too deep");
            if (node.getNodeType() == Node.ELEMENT_NODE) {
                if (++elements > IoLimits.maxElements) throw fail(file, "too many XML elements");
            }
            String value = node.getNodeValue();
            if (value != null && value.length() > IoLimits.maxStringBytes) {
                throw fail(file, "XML text node exceeds string limit");
            }
            NodeList children = node.getChildNodes();
            for (int i = children.getLength() - 1; i >= 0; i--) {
                stack.push(new Object[]{children.item(i), depth + 1});
            }
        }
    }

    // ----------------------------------------------------------------- utils

    private static Element firstChild(Element parent, String tag) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE && ((Element) n).getTagName().equals(tag)) return (Element) n;
        }
        return null;
    }

    private static int intAttr(Element e, String name, int min, int max, String file) {
        long v = longAttr(e, name, file);
        if (v < min || v > max) throw fail(file, "attribute '" + name + "' out of range: " + v);
        return (int) v;
    }

    private static long longAttr(Element e, String name, String file) {
        if (!e.hasAttribute(name)) throw fail(file, "missing attribute '" + name + "' on <" + e.getTagName() + ">");
        String raw = e.getAttribute(name).trim();
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            throw fail(file, "invalid integer for '" + name + "': " + raw);
        }
    }

    private static String embeddedPath(String raw, String file) {
        if (raw == null || raw.isBlank()) throw fail(file, "empty external file reference");
        return FontIO.checkPathSyntax(raw, file, false);
    }

    private static Path parentOf(String file) {
        try {
            Path path = Path.of(file).toAbsolutePath();
            return path.getParent();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String xml(String value) {
        if (value == null) return "";
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> {
                    if (c < 0x20) out.append(' ');
                    else out.append(c);
                }
            }
        }
        return out.toString();
    }

    private static boolean isSpace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    static GameException fail(String file, String problem) {
        return new GameException((file == null || file.isBlank() ? "tilemap" : file) + ": " + problem);
    }
}

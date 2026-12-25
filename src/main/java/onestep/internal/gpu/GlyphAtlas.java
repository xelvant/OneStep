package onestep.internal.gpu;

import onestep.assets.Font;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Packed bitmap/SDF glyph atlas. Glyph objects stay valid across repacks. */
public final class GlyphAtlas {
    private static final int SPACING = 2;
    private static final int INITIAL_SIZE = 1024;
    private static final int MAX_SIZE = 4096;

    private record BakedGlyph(GlyphBaker.Baked baked, Font.Glyph glyph) { }

    private final Font font;
    private int size;
    private final int maxSize;
    private ByteBuffer pixels;
    private final Map<Character, BakedGlyph> glyphs = new LinkedHashMap<>();
    private int penX = SPACING, penY = SPACING, rowHeight;
    private GpuImage image;
    private boolean fullDirty = true;
    private java.util.List<int[]> dirtyRects = new java.util.ArrayList<>();

    public GlyphAtlas(Font font) { this(font, INITIAL_SIZE, MAX_SIZE); }

    /** Package-private size override used by headless growth tests. */
    GlyphAtlas(Font font, int initialSize, int maxSize) {
        this.font = font;
        this.maxSize = maxSize;
        this.size = initialSize;
        this.pixels = blank(size);
        StringBuilder chars = new StringBuilder();
        for (char c = 32; c <= 126; c++) chars.append(c);
        for (char c = 160; c <= 255; c++) chars.append(c);
        chars.append(font.extraCharset());
        for (int i = 0; i < chars.length(); i++) {
            char c = chars.charAt(i);
            if (glyphs.containsKey(c)) continue;
            add(c);
        }
    }

    private static ByteBuffer blank(int size) {
        ByteBuffer b = ByteBuffer.allocate(size * size * 4);
        return b;
    }

    public Font.Glyph glyph(char c) {
        BakedGlyph g = glyphs.get(c);
        return g == null ? null : g.glyph();
    }

    public boolean has(char c) { return glyphs.containsKey(c); }
    public java.util.Collection<Font.Glyph> allGlyphs() {
        java.util.List<Font.Glyph> result = new java.util.ArrayList<>(glyphs.size());
        for (BakedGlyph g : glyphs.values()) result.add(g.glyph());
        return result;
    }
    public int size() { return size; }
    public ByteBuffer pixels() { return pixels.duplicate(); }
    public GpuImage image() { return image; }
    public void image(GpuImage image) { this.image = image; }
    public boolean fullDirty() { return fullDirty; }
    public void clearFullDirty() { fullDirty = false; dirtyRects.clear(); }
    public java.util.List<int[]> dirtyRects() { return dirtyRects; }

    /** Bakes and packs one codepoint. Returns the pre-existing glyph if already present. */
    public Font.Glyph add(char c) {
        BakedGlyph existing = glyphs.get(c);
        if (existing != null) return existing.glyph();
        GlyphBaker.Baked baked = GlyphBaker.bake(font, c);
        Font.Glyph g = new Font.Glyph(c, baked.x0, baked.y0, baked.x1, baked.y1,
                0, 0, 0, 0, baked.advance);
        BakedGlyph entry = new BakedGlyph(baked, g);
        glyphs.put(c, entry);
        pack(entry);
        return g;
    }

    private void pack(BakedGlyph entry) {
        GlyphBaker.Baked b = entry.baked();
        if (b.width <= 0 || b.height <= 0) {
            entry.glyph().update(0, 0, 0, 0, image);
            return;
        }
        if (penX + b.width + SPACING > size) {
            penX = SPACING;
            penY += rowHeight + SPACING;
            rowHeight = 0;
        }
        if (penY + b.height + SPACING > size) {
            if (size >= maxSize) {
                // Exhausted: reuse the replacement glyph's UVs instead of corrupting memory.
                BakedGlyph fallback = glyphs.get('?');
                if (fallback != null) entry.glyph().update(fallback.glyph().u0, fallback.glyph().v0,
                        fallback.glyph().u1, fallback.glyph().v1, image);
                return;
            }
            grow();
            pack(entry);
            return;
        }
        write(penX, penY, b);
        rowHeight = Math.max(rowHeight, b.height);
        float u0 = (float) penX / size, v0 = (float) penY / size;
        float u1 = (float) (penX + b.width) / size, v1 = (float) (penY + b.height) / size;
        entry.glyph().update(u0, v0, u1, v1, image);
        dirtyRects.add(new int[]{penX, penY, b.width, b.height});
        penX += b.width + SPACING;
    }

    private void write(int x, int y, GlyphBaker.Baked b) {
        for (int row = 0; row < b.height; row++) {
            pixels.position(((y + row) * size + x) * 4);
            pixels.put(b.rgba, row * b.width * 4, b.width * 4);
        }
        pixels.position(0);
    }

    /** Doubles the atlas and re-bakes every glyph into new slots; Glyph objects are updated. */
    private void grow() {
        size *= 2;
        pixels = blank(size);
        penX = SPACING;
        penY = SPACING;
        rowHeight = 0;
        fullDirty = true;
        for (Map.Entry<Character, BakedGlyph> e : new HashMap<>(glyphs).entrySet()) {
            GlyphBaker.Baked b = e.getValue().baked();
            if (b.width <= 0 || b.height <= 0) continue;
            if (penX + b.width + SPACING > size) {
                penX = SPACING;
                penY += rowHeight + SPACING;
                rowHeight = 0;
            }
            write(penX, penY, b);
            Font.Glyph g = e.getValue().glyph();
            g.update((float) penX / size, (float) penY / size,
                    (float) (penX + b.width) / size, (float) (penY + b.height) / size, image);
            penX += b.width + SPACING;
            rowHeight = Math.max(rowHeight, b.height);
        }
    }
}

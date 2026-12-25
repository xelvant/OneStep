package onestep.assets;

import onestep.internal.gpu.FontManager;
import onestep.internal.gpu.GpuImage;
import org.lwjgl.stb.STBTTFontinfo;
import org.lwjgl.stb.STBTruetype;
import org.lwjgl.system.MemoryUtil;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;

/**
 * Real stb_truetype font. Glyphs are packed into a bitmap or SDF atlas and uploaded
 * through the GPU staging ring when a Vulkan context is active; metrics and kerning
 * work headless as well.
 */
public final class Font implements AutoCloseable {
    /** One baked glyph: atlas region, offsets relative to the pen/baseline and advance. */
    public static class Glyph {
        public final char c;
        public float x0, y0, x1, y1;
        public float u0, v0, u1, v1;
        public float xadvance;
        /** GPU image behind the atlas; null in headless/tool use. */
        public GpuImage image;

        public Glyph(char c, float x0, float y0, float x1, float y1,
                     float u0, float v0, float u1, float v1, float xa) {
            this.c = c;
            this.x0 = x0; this.y0 = y0; this.x1 = x1; this.y1 = y1;
            this.u0 = u0; this.v0 = v0; this.u1 = u1; this.v1 = v1;
            this.xadvance = xa;
        }

        public float xoff() { return x0; }
        public float yoff() { return y0; }
        public float advance() { return xadvance; }
        public float[] region() { return new float[]{u0, v0, u1, v1}; }
        public GpuImage texture() { return image; }

        /** Called by the font atlas packer when a glyph is placed or repacked. */
        public void update(float u0, float v0, float u1, float v1, GpuImage image) {
            this.u0 = u0; this.v0 = v0; this.u1 = u1; this.v1 = v1; this.image = image;
        }
    }

    public final String path;
    public final float size;
    private final ByteBuffer fontBytes;
    private final STBTTFontinfo info = STBTTFontinfo.create();
    private boolean inited;
    private float scale;
    private int ascent, descent, lineGap;
    private boolean sdf;
    private String charset = "";
    private boolean closed;

    public Font(String path, float size) {
        this.path = path;
        this.size = size;
        ByteBuffer bytes = loadFont(path);
        this.fontBytes = bytes;
        if (bytes == null || bytes.capacity() < 4) return;
        int offset = STBTruetype.stbtt_GetFontOffsetForIndex(bytes, 0);
        if (offset < 0 || !STBTruetype.stbtt_InitFont(info, bytes, offset)) return;
        inited = true;
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            java.nio.IntBuffer a = stack.mallocInt(1), d = stack.mallocInt(1), lg = stack.mallocInt(1);
            STBTruetype.stbtt_GetFontVMetrics(info, a, d, lg);
            ascent = a.get(0);
            descent = d.get(0);
            lineGap = lg.get(0);
        }
        scale = STBTruetype.stbtt_ScaleForPixelHeight(info, size);
    }

    public static Font sdf(String path, float size) { return new Font(path, size).sdf(true); }

    /** Convenience overload: 32 px baseline size, suitable for UI text. */
    public static Font sdf(String path) { return new Font(path, 32f).sdf(true); }

    /** Selects SDF baking instead of a plain bitmap atlas. */
    public Font sdf(boolean value) {
        if (closed) throw new IllegalStateException("font is closed");
        if (this.sdf != value) FontManager.invalidate(this);
        this.sdf = value;
        return this;
    }

    /** Additional characters appended to ASCII + Latin-1. */
    public Font charset(String extra) {
        if (closed) throw new IllegalStateException("font is closed");
        String next = extra == null ? "" : extra;
        if (!next.equals(charset)) FontManager.invalidate(this);
        charset = next;
        return this;
    }

    public boolean isSdf() { return sdf; }
    public String extraCharset() { return charset; }
    public boolean valid() { return inited && !closed; }
    public ByteBuffer fontData() { return fontBytes; }
    public STBTTFontinfo fontInfo() { return info; }
    public float scale() { return scale; }

    public float lineHeight() { return inited ? (ascent - descent + lineGap) * scale : size * 1.2f; }
    public float ascent() { return inited ? ascent * scale : size; }
    public float descent() { return inited ? descent * scale : 0f; }

    public float measure(String text) {
        if (text == null || !inited) return text == null ? 0 : text.length() * size * 0.5f;
        float pen = 0;
        int prev = -1;
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            java.nio.IntBuffer adv = stack.mallocInt(1), lsb = stack.mallocInt(1);
            for (int i = 0; i < text.length(); i++) {
                int cp = text.charAt(i);
                STBTruetype.stbtt_GetCodepointHMetrics(info, cp, adv, lsb);
                if (prev >= 0) pen += STBTruetype.stbtt_GetCodepointKernAdvance(info, prev, cp) * scale;
                pen += adv.get(0) * scale;
                prev = cp;
            }
        }
        return pen;
    }

    public Glyph glyph(char c) {
        if (!inited || closed) return new Glyph(c, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f);
        return FontManager.glyph(this, c);
    }

    public float kerning(char a, char b) {
        if (!inited) return 0f;
        return STBTruetype.stbtt_GetCodepointKernAdvance(info, a, b) * scale;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        FontManager.release(this);
        info.free();
        MemoryUtil.memFree(fontBytes);
    }

    private static ByteBuffer loadFont(String path) {
        InputStream in = path == null ? null : Font.class.getClassLoader().getResourceAsStream(path);
        if (in == null && path != null) {
            File f = new File(path);
            if (f.exists()) {
                try { in = new FileInputStream(f); } catch (Exception ignored) { }
            }
        }
        if (in == null) return null;
        return readAll(in);
    }

    private static ByteBuffer readAll(InputStream in) {
        try (InputStream s = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) != -1) bos.write(buf, 0, n);
            byte[] b = bos.toByteArray();
            if (b.length == 0) return null;
            ByteBuffer bb = MemoryUtil.memAlloc(b.length);
            bb.put(b).flip();
            return bb;
        } catch (Exception e) {
            return null;
        }
    }
}

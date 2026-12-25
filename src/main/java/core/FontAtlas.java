package core;

import org.lwjgl.stb.STBTTAlignedQuad;
import org.lwjgl.stb.STBTTBakedChar;
import org.lwjgl.stb.STBTTFontinfo;
import org.lwjgl.stb.STBTruetype;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkQueue;
import vulkan.Texture;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;

import static org.lwjgl.stb.STBTruetype.stbtt_BakeFontBitmap;
import static org.lwjgl.stb.STBTruetype.stbtt_GetBakedQuad;
import static org.lwjgl.stb.STBTruetype.stbtt_GetFontOffsetForIndex;
import static org.lwjgl.stb.STBTruetype.stbtt_InitFont;

/** Bakes a TTF into a glyph atlas with stb_truetype; ASCII printable range. */
public final class FontAtlas {
    // stbtt_GetBakedQuad indexes the baked array by absolute char code, so bake from 0.
    public static final int FIRST_CHAR = 0;
    public static final int CHAR_COUNT = 256;

    private static final int ATLAS_W = 512;
    private static final int ATLAS_H = 512;
    private static final float BAKE_SIZE = 32f;

    private final STBTTFontinfo fontInfo = STBTTFontinfo.create();
    private final STBTTBakedChar.Buffer chars = STBTTBakedChar.malloc(CHAR_COUNT);
    private final STBTTAlignedQuad quad = STBTTAlignedQuad.create();
    private final float[] penX = new float[1];
    private final float[] penY = new float[1];
    private final String name;

    private ByteBuffer fontBytes;
    private ByteBitmap bitmap;
    private Texture texture;

    public FontAtlas(VkDevice device, VkPhysicalDevice phys, long commandPool, VkQueue queue, String... candidates) {
        this.name = candidates.length > 0 ? candidates[0] : "font";
        fontBytes = loadFont(candidates);
        int offset = stbtt_GetFontOffsetForIndex(fontBytes, 0);
        if (!stbtt_InitFont(fontInfo, fontBytes, offset)) {
            throw new RuntimeException("stbtt_InitFont failed for " + name);
        }

        ByteBuffer mono = MemoryUtil.memAlloc(ATLAS_W * ATLAS_H);
        while (mono.hasRemaining()) mono.put((byte) 0);
        mono.flip();
        int result = stbtt_BakeFontBitmap(fontBytes, BAKE_SIZE, mono, ATLAS_W, ATLAS_H, FIRST_CHAR, chars);
        if (result <= 0) {
            MemoryUtil.memFree(mono);
            throw new RuntimeException("Font atlas too small for " + name);
        }
        bitmap = new ByteBitmap(mono, ATLAS_W, ATLAS_H);

        Core.ImageDataHolder holder = toRGBA(mono);
        Loader.ImageData img = new Loader.ImageData();
        img.width = ATLAS_W;
        img.height = ATLAS_H;
        img.channels = 4;
        img.pixels = holder.rgba;
        texture = Texture.create(device, phys, commandPool, queue, img);
        MemoryUtil.memFree(holder.rgba);
        MemoryUtil.memFree(mono);
        bitmap = null;
    }

    public Texture texture() {
        return texture;
    }

    public float widthOf(String text, float size) {
        float scale = size / BAKE_SIZE;
        float pen = 0f;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < FIRST_CHAR || c >= FIRST_CHAR + CHAR_COUNT) c = '?';
            pen += chars.get(c - FIRST_CHAR).xadvance() * scale;
        }
        return pen;
    }

    /**
     * Fills the supplied arrays with a glyph quad positioned at (penX, penY).
     * Query with a fresh float[1] for both x and y.
     */
    public void glyph(char c, float x, float y, float[] out) {
        if (c < FIRST_CHAR || c >= FIRST_CHAR + CHAR_COUNT) c = '?';
        penX[0] = x;
        penY[0] = y;
        stbtt_GetBakedQuad(chars, ATLAS_W, ATLAS_H, c, penX, penY, quad, true);
        out[0] = quad.x0(); out[1] = quad.y0();
        out[2] = quad.x1(); out[3] = quad.y1();
        out[4] = quad.s0(); out[5] = quad.t0();
        out[6] = quad.s1(); out[7] = quad.t1();
        out[8] = chars.get(c - FIRST_CHAR).xadvance();
    }

    public float bakeSize() {
        return BAKE_SIZE;
    }

    public void destroy(VkDevice device) {
        chars.free();
        quad.free();
        fontInfo.free();
        if (fontBytes != null) {
            MemoryUtil.memFree(fontBytes);
            fontBytes = null;
        }
        if (texture != null) {
            texture.destroy(device);
            texture = null;
        }
    }

    // ------------------------------------------------------------- helpers

    private static ByteBuffer loadFont(String... candidates) {
        String[] classpath = {"fonts/Inter-Regular.ttf", "fonts/DejaVuSans.ttf", "font.ttf"};
        for (String path : classpath) {
            InputStream in = FontAtlas.class.getClassLoader().getResourceAsStream(path);
            if (in != null) return readAll(in, path);
        }
        for (String path : candidates) {
            if (path == null) continue;
            File f = new File(path);
            if (f.exists()) {
                try {
                    return readAll(new FileInputStream(f), path);
                } catch (Exception ignored) {
                    // try the next candidate
                }
            }
        }
        throw new RuntimeException("No TTF font found. Tried: " + String.join(", ", classpath) + ", " + String.join(", ", candidates));
    }

    private static ByteBuffer readAll(InputStream in, String label) {
        try (InputStream stream = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) != -1) bos.write(buf, 0, n);
            byte[] bytes = bos.toByteArray();
            ByteBuffer bb = MemoryUtil.memAlloc(bytes.length);
            bb.put(bytes).flip();
            return bb;
        } catch (Exception e) {
            throw new RuntimeException("Failed to read font: " + label, e);
        }
    }

    private static Core.ImageDataHolder toRGBA(ByteBuffer mono) {
        int pixels = ATLAS_W * ATLAS_H;
        ByteBuffer rgba = MemoryUtil.memAlloc(pixels * 4);
        for (int i = 0; i < pixels; i++) {
            int a = mono.get(i) & 0xFF;
            int o = i * 4;
            rgba.put(o, (byte) 255);
            rgba.put(o + 1, (byte) 255);
            rgba.put(o + 2, (byte) 255);
            rgba.put(o + 3, (byte) a);
        }
        return new Core.ImageDataHolder(rgba);
    }

    /** Tiny holder to avoid returning a raw buffer with ambiguous ownership. */
    private static final class Core {
        private static final class ImageDataHolder {
            final ByteBuffer rgba;
            ImageDataHolder(ByteBuffer rgba) { this.rgba = rgba; }
        }
    }

    private static final class ByteBitmap {
        @SuppressWarnings("unused")
        final ByteBuffer pixels;
        final int width, height;
        ByteBitmap(ByteBuffer pixels, int width, int height) {
            this.pixels = pixels;
            this.width = width;
            this.height = height;
        }
    }
}

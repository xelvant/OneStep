package onestep.internal.gpu;

import onestep.assets.Font;
import org.lwjgl.stb.STBTruetype;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

/** Bakes one codepoint with stb_truetype into an RGBA glyph image plus real metrics. */
public final class GlyphBaker {
    public static final class Baked {
        public final int width, height;
        public final float x0, y0, x1, y1;
        public final float advance;
        public final byte[] rgba;

        Baked(int width, int height, float x0, float y0, float x1, float y1,
              float advance, byte[] rgba) {
            this.width = width;
            this.height = height;
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
            this.advance = advance;
            this.rgba = rgba;
        }
    }

    private GlyphBaker() { }

    public static Baked bake(Font font, char c) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer x0 = stack.mallocInt(1), y0 = stack.mallocInt(1);
            IntBuffer x1 = stack.mallocInt(1), y1 = stack.mallocInt(1);
            STBTruetype.stbtt_GetCodepointBitmapBox(font.fontInfo(), c,
                    font.scale(), font.scale(), x0, y0, x1, y1);
            IntBuffer w = stack.mallocInt(1), h = stack.mallocInt(1);
            IntBuffer xoff = stack.mallocInt(1), yoff = stack.mallocInt(1);
            ByteBuffer alpha = STBTruetype.stbtt_GetCodepointBitmap(font.fontInfo(),
                    font.scale(), font.scale(), c, w, h, xoff, yoff);
            int width = Math.max(0, w.get(0));
            int height = Math.max(0, h.get(0));
            byte[] rgba = new byte[Math.max(0, width * height * 4)];
            if (alpha != null) {
                byte[] mask = new byte[width * height];
                alpha.duplicate().get(mask); // keep position 0: memAddress() uses it when freeing
                if (font.isSdf()) {
                    rgba = SdfBaker.bake(mask, width, height, 8f);
                } else {
                    for (int i = 0; i < mask.length; i++) {
                        rgba[i * 4] = (byte) 255;
                        rgba[i * 4 + 1] = (byte) 255;
                        rgba[i * 4 + 2] = (byte) 255;
                        rgba[i * 4 + 3] = mask[i];
                    }
                }
                STBTruetype.stbtt_FreeBitmap(alpha);
            }
            IntBuffer advance = stack.mallocInt(1), lsb = stack.mallocInt(1);
            STBTruetype.stbtt_GetCodepointHMetrics(font.fontInfo(), c, advance, lsb);
            return new Baked(width, height, x0.get(0), y0.get(0), x1.get(0), y1.get(0),
                    advance.get(0) * font.scale(), rgba);
        }
    }
}

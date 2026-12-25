package onestep.internal.gpu;

import onestep.assets.Font;
import onestep.assets.Texture;
import onestep.assets.TextureOptions;
import onestep.assets.TextureRegion;
import onestep.gfx2d.BlendMode;
import onestep.internal.gfx2d.Canvas2DBatcher;
import onestep.internal.gfx2d.CanvasEngine;
import onestep.internal.gfx2d.CanvasQueue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkExtent2D;

import java.util.ArrayList;
import java.util.List;

/**
 * Compatibility drawing surface used by M1 samples. Calls are queued during the game loop,
 * converted into Canvas commands at frame start and recorded through the real Canvas batcher.
 */
public final class Overlay {
    /** POS/UV/COLOR quad; image is the shared atlas page, never a per-texture image. */
    public record Quad(GpuImage image, boolean sdf,
                       TextureOptions.Filter filter, TextureOptions.Wrap wrap,
                       float anisotropy, boolean mips,
                       float x, float y, float w, float h,
                       float u0, float v0, float u1, float v1,
                       float r, float g, float b, float a) { }

    private static final List<Quad> QUEUE = new ArrayList<>();
    private static final TextureOptions FONT_SAMPLER = new TextureOptions()
            .filter(TextureOptions.Filter.LINEAR).wrap(TextureOptions.Wrap.CLAMP)
            .mipmaps(false).anisotropy(1f);

    private Overlay() { }

    public static void clear(){ QUEUE.clear(); }
    public static List<Quad> quads(){ return QUEUE; }
    public static int pending(){ return QUEUE.size(); }

    public static void draw(Texture texture, float x, float y, float w, float h, float[] color){
        if (texture == null || !FrameGpu.isInitialized()) return;
        TextureBinding b = FrameGpu.textures().binding(texture);
        if (b == null) return; // not uploaded yet; appears next frame
        add(b.image(), false, texture.options(), x, y, w, h, b.u0(), b.v0(), b.u1(), b.v1(), color);
    }

    /** Draws the whole backing atlas page (including padding) for diagnostics/samples. */
    public static void drawAtlasPage(int pageIndex, float x, float y, float w, float h, float[] color){
        if (!FrameGpu.isInitialized()) return;
        List<TexturePage> pages = FrameGpu.textures().pages();
        if (pageIndex < 0 || pageIndex >= pages.size()) return;
        add(pages.get(pageIndex).image(), false, new TextureOptions(),
                x, y, w, h, 0f, 0f, 1f, 1f, color);
    }

    public static void draw(TextureRegion region, float x, float y, float w, float h, float[] color){
        if (region == null || region.texture == null || !FrameGpu.isInitialized()) return;
        TextureBinding b = FrameGpu.textures().binding(region.texture);
        if (b == null) return;
        float du0 = b.u0() + region.u0 * (b.u1() - b.u0());
        float du1 = b.u0() + region.u1 * (b.u1() - b.u0());
        float dv0 = b.v0() + region.v0 * (b.v1() - b.v0());
        float dv1 = b.v0() + region.v1 * (b.v1() - b.v0());
        if (region.flipX) { float t = du0; du0 = du1; du1 = t; }
        if (region.flipY) { float t = dv0; dv0 = dv1; dv1 = t; }
        add(b.image(), false, region.texture.options(), x, y, w, h, du0, dv0, du1, dv1, color);
    }

    /**
     * Draws text. {@code sdf} should match {@link Font#isSdf()}; scale multiplies the
     * font's baked size (2f renders the SDF example at twice its atlas resolution).
     */
    public static void drawText(Font font, String text, float x, float y,
                                float scale, float[] color, boolean sdf){
        if (font == null || text == null || !FrameGpu.isInitialized()) return;
        float s = scale / Math.max(1f, font.size);
        float pen = x, baseline = y;
        float startX = x;
        char prev = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                pen = startX;
                baseline += font.lineHeight() * s;
                prev = 0;
                continue;
            }
            Font.Glyph g = font.glyph(c);
            if (g == null || g.image == null) continue;
            if (prev != 0) pen += font.kerning(prev, c) * s;
            float gw = (g.x1 - g.x0) * s, gh = (g.y1 - g.y0) * s;
            if (gw > 0 && gh > 0) {
                add(g.image, sdf || font.isSdf(), FONT_SAMPLER,
                        pen + g.x0 * s, baseline + g.y0 * s,
                        gw, gh, g.u0, g.v0, g.u1, g.v1, color);
            }
            pen += g.xadvance * s;
            prev = c;
        }
    }

    private static void add(GpuImage image, boolean sdf, TextureOptions options,
                            float x, float y, float w, float h,
                            float u0, float v0, float u1, float v1, float[] color){
        TextureOptions o = options == null ? new TextureOptions() : options;
        float r = 1, g = 1, b = 1, a = 1;
        if (color != null && color.length >= 4) { r = color[0]; g = color[1]; b = color[2]; a = color[3]; }
        QUEUE.add(new Quad(image, sdf, o.filter, o.wrap, o.anisotropy, o.mipmaps,
                x, y, w, h, u0, v0, u1, v1, r, g, b, a));
    }

    /** Converts queued M1 quads into Canvas commands; called on the render thread. */
    public static void flushToCanvas(CanvasQueue queue) {
        if (!FrameGpu.isInitialized() || queue == null) return;
        float[] xy = new float[8];
        float[] uv = new float[8];
        int[] colors = new int[4];
        float[] params = new float[4];
        float[] geom = {0, 0, 0, 0};
        for (int i = 0; i < QUEUE.size(); i++) {
            Quad q = QUEUE.get(i);
            if (q.image() == null) continue;
            xy[0]=q.x(); xy[1]=q.y(); xy[2]=q.x()+q.w(); xy[3]=q.y();
            xy[4]=q.x(); xy[5]=q.y()+q.h(); xy[6]=q.x()+q.w(); xy[7]=q.y()+q.h();
            uv[0]=q.u0(); uv[1]=q.v0(); uv[2]=q.u1(); uv[3]=q.v0();
            uv[4]=q.u0(); uv[5]=q.v1(); uv[6]=q.u1(); uv[7]=q.v1();
            int r = Math.max(0, Math.min(255, Math.round(q.r() * 255f)));
            int g = Math.max(0, Math.min(255, Math.round(q.g() * 255f)));
            int b = Math.max(0, Math.min(255, Math.round(q.b() * 255f)));
            int a = Math.max(0, Math.min(255, Math.round(q.a() * 255f)));
            colors[0]=colors[1]=colors[2]=colors[3]=(r<<24)|(g<<16)|(b<<8)|a;
            params[0]=q.sdf() ? 0.08f : 0f;
            params[1]=params[2]=params[3]=0f;
            long key = Canvas2DBatcher.samplerKey(q.filter(), q.wrap(), q.anisotropy(), q.mips());
            queue.addWithSampler(q.sdf() ? Canvas2DBatcher.SHADER_SDF : Canvas2DBatcher.SHADER_TEXTURED,
                    BlendMode.ALPHA, 0, q.image(), key, xy, uv, colors, params, geom,
                    0, 0, 0, 0, 0, false);
        }
    }

    /** Called by the single allowed hook inside the composite render pass. */
    public static void record(VkCommandBuffer cmd, int imageIndex, VkExtent2D extent){
        if (!FrameGpu.isInitialized() || extent == null) return;
        CanvasEngine.recordScreen(cmd);
    }
}

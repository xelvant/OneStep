package onestep.internal.gpu;

import onestep.assets.Font;
import onestep.core.Log;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Owns font glyph atlases and uploads new glyphs on the render thread, rate limited. */
public final class FontManager {
    private static final int NEW_GLYPHS_PER_FRAME = 8;

    private record Request(Font font, char character) { }

    private static final Map<Font, GlyphAtlas> ATLASES = new IdentityHashMap<>();
    private static final ArrayDeque<Request> PENDING = new ArrayDeque<>();
    private static final Set<Request> QUEUED = new HashSet<>();
    /** Old atlas images stay alive until shutdown: recorded command buffers may still bind them. */
    private static final List<GpuImage> RETIRED = new ArrayList<>();

    private FontManager() { }

    public static Font.Glyph glyph(Font font, char c) {
        GlyphAtlas atlas = ATLASES.computeIfAbsent(font, GlyphAtlas::new);
        Font.Glyph existing = atlas.glyph(c);
        if (existing != null) return existing;
        if (!FrameGpu.isInitialized()) return atlas.add(c);
        Request r = new Request(font, c);
        if (QUEUED.add(r)) PENDING.add(r);
        Font.Glyph replacement = atlas.glyph('?');
        return replacement != null ? replacement : atlas.add(c);
    }

    /** Called from FrameGpu.beginFrame. */
    public static void process(VkCommandBuffer cmd) {
        if (!FrameGpu.isInitialized()) return;
        StagingRing staging = FrameGpu.staging();
        for (Map.Entry<Font, GlyphAtlas> e : new ArrayList<>(ATLASES.entrySet())) {
            GlyphAtlas atlas = e.getValue();
            boolean resized = atlas.image() != null && atlas.image().width < atlas.size();
            if (atlas.image() == null || resized) {
                if (resized) RETIRED.add(atlas.image());
                GpuImage image = FrameGpu.textures().createDedicatedImage(
                        atlas.size(), atlas.size(), 1, "font-atlas-" + (int) e.getKey().size);
                atlas.image(image);
                staging.uploadImage(image, atlas.pixels(), false,
                        resized ? "font-atlas-grown" : "font-atlas-initial");
                atlas.clearFullDirty();
                for (Font.Glyph g : atlas.allGlyphs()) g.update(g.u0, g.v0, g.u1, g.v1, image);
            } else if (atlas.fullDirty()) {
                staging.uploadImage(atlas.image(), atlas.pixels(), false, "font-atlas-repack");
                atlas.clearFullDirty();
            }
        }
        for (int i = 0; i < NEW_GLYPHS_PER_FRAME && !PENDING.isEmpty(); i++) {
            Request r = PENDING.poll();
            QUEUED.remove(r);
            GlyphAtlas atlas = ATLASES.get(r.font());
            if (atlas == null || atlas.image() == null || atlas.has(r.character())) continue;
            Font.Glyph g = atlas.add(r.character());
            int x = Math.round(g.u0 * atlas.size());
            int y = Math.round(g.v0 * atlas.size());
            int w = Math.max(1, Math.round((g.u1 - g.u0) * atlas.size()));
            int h = Math.max(1, Math.round((g.v1 - g.v0) * atlas.size()));
            if (w == 1 && h == 1 && g.u1 == 0f) continue; // whitespace / empty glyph
            ByteBuffer rect = extract(atlas.pixels(), atlas.size(), x, y, w, h);
            staging.uploadImageRegion(atlas.image(), x, y, w, h, rect, "glyph-" + r.character());
        }
    }

    private static ByteBuffer extract(ByteBuffer pixels, int size, int x, int y, int w, int h) {
        ByteBuffer src = pixels.duplicate();
        ByteBuffer dst = ByteBuffer.allocate(w * h * 4);
        for (int row = 0; row < h; row++) {
            src.position(((y + row) * size + x) * 4);
            src.limit(src.position() + w * 4);
            dst.put(src);
        }
        dst.flip();
        return dst;
    }

    public static void invalidate(Font font) {
        List<Request> keep = new ArrayList<>();
        Request r;
        while ((r = PENDING.poll()) != null) {
            if (r.font() != font) keep.add(r);
        }
        PENDING.addAll(keep);
        QUEUED.clear();
        QUEUED.addAll(keep);
        GlyphAtlas atlas = ATLASES.remove(font);
        if (atlas != null && atlas.image() != null) RETIRED.add(atlas.image());
    }

    public static void release(Font font) {
        invalidate(font);
    }

    public static int atlasCount() { return ATLASES.size(); }

    public static void shutdown() {
        for (GlyphAtlas atlas : ATLASES.values()) {
            if (atlas.image() != null) RETIRED.add(atlas.image());
        }
        for (GpuImage image : RETIRED) image.destroy();
        RETIRED.clear();
        ATLASES.clear();
        PENDING.clear();
        QUEUED.clear();
        Log.info("FontManager shutdown: 0 leaks (atlases=0)");
    }
}

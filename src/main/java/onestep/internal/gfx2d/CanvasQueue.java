package onestep.internal.gfx2d;

import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.gfx2d.BlendMode;
import onestep.internal.gpu.FrameGpu;
import onestep.internal.gpu.GpuImage;
import onestep.internal.gpu.TextureBinding;

import java.util.Arrays;

/** Mutable, reusable CPU command buffer feeding {@link Canvas2DBatcher}. */
public final class CanvasQueue {
    private static final BlendMode[] BLEND_MODES = BlendMode.values();
    private int count;
    private int[] shader = new int[256];
    private int[] blend = new int[256];
    private int[] layer = new int[256];
    private Object[] source = new Object[256];
    private Object[] custom = new Object[256];
    private float[] localUv = new float[256 * 4];
    private float[] xy = new float[256 * 8];
    private float[] uv = new float[256 * 8];
    private int[] colors = new int[256 * 4];
    private float[] params = new float[256 * 4];
    private float[] geom = new float[256 * 4];
    private float[] clip = new float[256 * 5];
    private boolean[] clipEnabled = new boolean[256];
    private long[] samplerKey = new long[256];
    private boolean[] explicitSampler = new boolean[256];
    private final float[] scratchXy = new float[8];
    private final float[] scratchUv = new float[8];
    private final int[] scratchColors = new int[4];
    private final float[] scratchParams = new float[4];
    private final float[] scratchGeom = new float[4];

    public void clear(){ count = 0; }
    public int size(){ return count; }

    /** Readback used by headless tests and stats; no allocation. */
    public int shaderAt(int i){ return shader[i]; }
    public int blendAt(int i){ return blend[i]; }
    public int layerAt(int i){ return layer[i]; }
    /** Custom CanvasShader attached to this command, or null for built-in shading. */
    public Object customShaderAt(int i){ return custom[i]; }
    public int colorAt(int i, int corner){ return colors[i * 4 + corner]; }
    public boolean clipEnabledAt(int i){ return clipEnabled[i]; }
    public float quadXAt(int i, int corner){ return xy[i * 8 + corner * 2]; }
    public float quadYAt(int i, int corner){ return xy[i * 8 + corner * 2 + 1]; }
    public float localU0At(int i){ return localUv[i * 4]; }
    public float localV0At(int i){ return localUv[i * 4 + 1]; }
    public float localU1At(int i){ return localUv[i * 4 + 2]; }
    public float localV1At(int i){ return localUv[i * 4 + 3]; }

    public void add(int shader, BlendMode blend, int layer, Object source,
                    float u0, float v0, float u1, float v1,
                    float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                    float clipX0, float clipY0, float clipX1, float clipY1,
                    float clipRadius, boolean clipEnabled) {
        add(shader, blend, layer, source, u0, v0, u1, v1, xy, uv, colors, params, geom,
                clipX0, clipY0, clipX1, clipY1, clipRadius, clipEnabled, null);
    }

    /** Records a draw together with the custom CanvasShader active at emit time. */
    public void add(int shader, BlendMode blend, int layer, Object source,
                    float u0, float v0, float u1, float v1,
                    float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                    float clipX0, float clipY0, float clipX1, float clipY1,
                    float clipRadius, boolean clipEnabled, Object customShader) {
        grow();
        int n = count++;
        this.shader[n]=shader; this.blend[n]=blend.ordinal(); this.layer[n]=layer;
        this.source[n]=source; this.custom[n]=customShader;
        int ui=n*4;
        localUv[ui]=u0; localUv[ui+1]=v0; localUv[ui+2]=u1; localUv[ui+3]=v1;
        System.arraycopy(xy, 0, this.xy, n*8, 8);
        System.arraycopy(uv, 0, this.uv, n*8, 8);
        System.arraycopy(colors, 0, this.colors, n*4, 4);
        System.arraycopy(params, 0, this.params, n*4, 4);
        System.arraycopy(geom, 0, this.geom, n*4, 4);
        int ci=n*5;
        this.clip[ci]=clipX0; this.clip[ci+1]=clipY0; this.clip[ci+2]=clipX1;
        this.clip[ci+3]=clipY1; this.clip[ci+4]=clipRadius;
        this.clipEnabled[n]=clipEnabled;
        this.explicitSampler[n]=false;
    }

    public void addWithSampler(int shader, BlendMode blend, int layer, Object source, long samplerKey,
                               float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                               float clipX0, float clipY0, float clipX1, float clipY1,
                               float clipRadius, boolean clipEnabled) {
        addWithSampler(shader, blend, layer, source, samplerKey, xy, uv, colors, params, geom,
                clipX0, clipY0, clipX1, clipY1, clipRadius, clipEnabled, null);
    }

    /** Sampler-explicit variant that also carries the active custom shader. */
    public void addWithSampler(int shader, BlendMode blend, int layer, Object source, long samplerKey,
                               float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                               float clipX0, float clipY0, float clipX1, float clipY1,
                               float clipRadius, boolean clipEnabled, Object customShader) {
        add(shader, blend, layer, source, 0, 0, 1, 1, xy, uv, colors, params, geom,
                clipX0, clipY0, clipX1, clipY1, clipRadius, clipEnabled, customShader);
        this.samplerKey[count - 1] = samplerKey;
        this.explicitSampler[count - 1] = true;
    }

    /** Flushes into the GPU batcher and empties the queue. Called only on the render thread. */
    public void flush(Canvas2DBatcher batcher) {
        for (int i = 0; i < count; i++) {
            float u0=localUv[i*4], v0=localUv[i*4+1], u1=localUv[i*4+2], v1=localUv[i*4+3];
            GpuImage image = null;
            Object src = source[i];
            if (src instanceof GpuImage img) {
                image = img;
            } else if (src instanceof TextureRegion r) {
                TextureBinding b = binding(r.texture);
                if (b == null) continue;
                image = b.image();
                u0 = b.u0() + r.u0 * (b.u1()-b.u0());
                v0 = b.v0() + r.v0 * (b.v1()-b.v0());
                u1 = b.u0() + r.u1 * (b.u1()-b.u0());
                v1 = b.v0() + r.v1 * (b.v1()-b.v0());
                if (r.flipX) { float t=u0; u0=u1; u1=t; }
                if (r.flipY) { float t=v0; v0=v1; v1=t; }
            } else if (src instanceof Texture t) {
                TextureBinding b = binding(t);
                if (b == null) continue;
                image = b.image();
                // Map the source-local UV rect through the atlas binding. Normal
                // full-image draws pass 0..1 and are unchanged; region/flip/cover
                // draws rely on this rect being honoured.
                u0 = b.u0() + u0 * (b.u1() - b.u0());
                v0 = b.v0() + v0 * (b.v1() - b.v0());
                u1 = b.u0() + u1 * (b.u1() - b.u0());
                v1 = b.v0() + v1 * (b.v1() - b.v0());
            }
            int vi=i*8;
            System.arraycopy(xy, vi, scratchXy, 0, 8);
            System.arraycopy(uv, vi, scratchUv, 0, 8);
            // Remap normalized local UVs into the atlas rect.
            for (int c = 0; c < 4; c++) {
                scratchUv[c*2]   = u0 + scratchUv[c*2]   * (u1-u0);
                scratchUv[c*2+1] = v0 + scratchUv[c*2+1] * (v1-v0);
            }
            System.arraycopy(colors, i*4, scratchColors, 0, 4);
            System.arraycopy(params, i*4, scratchParams, 0, 4);
            System.arraycopy(geom, i*4, scratchGeom, 0, 4);
            int ci=i*5;
            long key = explicitSampler[i] ? samplerKey[i] : samplerKey(src);
            batcher.addQuad(shader[i], BLEND_MODES[blend[i]], layer[i], image,
                    key, scratchXy, scratchUv, scratchColors, scratchParams, scratchGeom,
                    clip[ci], clip[ci+1], clip[ci+2], clip[ci+3], clip[ci+4], clipEnabled[i],
                    custom[i]);
        }
        count = 0;
    }

    private static TextureBinding binding(Texture t) {
        if (t == null || !FrameGpu.isInitialized()) return null;
        TextureBinding b = FrameGpu.textures().binding(t);
        return b != null && b.image() != null ? b : null;
    }

    /** Resolves the GPU sampler key from a texture/region so every 2D path honors texture options. */
    static long samplerKey(Object src) {
        if (src instanceof Texture t) return Canvas2DBatcher.samplerKey(
                t.options().filter, t.options().wrap, t.options().anisotropy, t.options().mipmaps);
        if (src instanceof TextureRegion r) return samplerKey(r.texture);
        // Raw GpuImage sources (RenderTexture blits) follow the pixelArt default: crisp on resize.
        return Canvas2DBatcher.samplerKey(onestep.assets.TextureOptions.Filter.NEAREST,
                onestep.assets.TextureOptions.Wrap.CLAMP, 1f, false);
    }

    private void grow() {
        if (count < shader.length) return;
        int cap = shader.length * 2;
        shader=Arrays.copyOf(shader,cap); blend=Arrays.copyOf(blend,cap); layer=Arrays.copyOf(layer,cap);
        source=Arrays.copyOf(source,cap); custom=Arrays.copyOf(custom,cap); localUv=Arrays.copyOf(localUv,cap*4);
        xy=Arrays.copyOf(xy,cap*8); uv=Arrays.copyOf(uv,cap*8); colors=Arrays.copyOf(colors,cap*4);
        params=Arrays.copyOf(params,cap*4); geom=Arrays.copyOf(geom,cap*4);
        clip=Arrays.copyOf(clip,cap*5); clipEnabled=Arrays.copyOf(clipEnabled,cap);
        samplerKey=Arrays.copyOf(samplerKey,cap); explicitSampler=Arrays.copyOf(explicitSampler,cap);
    }
}

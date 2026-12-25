package onestep.internal.gpu;

import onestep.assets.Texture;
import onestep.assets.TextureOptions;
import onestep.world.BlockType;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

/**
 * CPU-side, Vulkan-free registry shared by the worker mesher and the render thread.
 *
 * <p>Workers may assign a stable array layer / material slot while building a chunk;
 * the render thread observes the high-water marks and grows the GPU arrays on demand.
 * Layer 0 is a white fallback, material 0 is a neutral fallback.</p>
 */
public final class BlockTextureTable {
    public static final int MAX_LAYERS = 8192;
    public static final int MAX_MATERIALS = 4096;
    public static final int MATERIAL_FLOATS = 12; // std430: ivec4+ivec2+uint+uint+vec4 = 48 bytes

    public static final BlockTextureTable INSTANCE = new BlockTextureTable();

    private final AtomicInteger nextLayer = new AtomicInteger(1);
    private final AtomicInteger nextMaterial = new AtomicInteger(1);
    private final AtomicInteger version = new AtomicInteger();
    private final Map<Integer, Integer> layerByHandle = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> materialByType = new ConcurrentHashMap<>();
    private final AtomicReferenceArray<Texture> textures = new AtomicReferenceArray<>(MAX_LAYERS);
    private final AtomicReferenceArray<BlockType> types = new AtomicReferenceArray<>(MAX_MATERIALS);
    private final Layer[] cache = new Layer[MAX_LAYERS];

    private static final class Layer {
        final Texture texture;
        ByteBuffer pixels;
        int cachedSize, cachedW, cachedH;
        boolean cachedLoaded;

        Layer(Texture texture) { this.texture = texture; }
    }

    private BlockTextureTable() { }

    /** Stable layer for a texture; null maps to the white fallback layer 0. */
    public int register(Texture texture) {
        if (texture == null) return 0;
        int handle = texture.handle();
        Integer known = layerByHandle.get(handle);
        if (known != null) return known;
        synchronized (this) {
            known = layerByHandle.get(handle);
            if (known != null) return known;
            int layer = nextLayer.get();
            if (layer >= MAX_LAYERS) return 0;
            nextLayer.incrementAndGet();
            layerByHandle.put(handle, layer);
            textures.set(layer, texture);
            cache[layer] = new Layer(texture);
            version.incrementAndGet();
            return layer;
        }
    }

    /** Looks up without registering; used for material face tables on the render thread. */
    public int layer(Texture texture) {
        return texture == null ? 0 : layerByHandle.getOrDefault(texture.handle(), 0);
    }

    public int layerOrRegister(Texture texture) { return register(texture); }

    public Texture texture(int layer) {
        return layer >= 0 && layer < textures.length() ? textures.get(layer) : null;
    }

    public int material(BlockType type) {
        if (type == null) return 0;
        int key = type.id & 0xFFFF;
        Integer known = materialByType.get(key);
        if (known != null) return known;
        synchronized (this) {
            known = materialByType.get(key);
            if (known != null) return known;
            int index = nextMaterial.get();
            if (index >= MAX_MATERIALS) return 0;
            nextMaterial.incrementAndGet();
            materialByType.put(key, index);
            types.set(index, type);
            version.incrementAndGet();
            return index;
        }
    }

    public BlockType materialType(int index) {
        return index >= 0 && index < types.length() ? types.get(index) : null;
    }

    public int layerCount() { return nextLayer.get(); }
    public int materialCount() { return nextMaterial.get(); }
    public int version() { return version.get(); }

    public boolean isNearest(int layer) {
        Texture t = texture(layer);
        if (t == null) return true;
        TextureOptions o = t.options();
        return o.pixelArt || o.filter == TextureOptions.Filter.NEAREST;
    }

    public boolean isSrgb(int layer) {
        Texture t = texture(layer);
        return t != null && t.options().srgb;
    }

    public float roughness(int layer) {
        Texture t = texture(layer);
        if (t == null) return 0.85f;
        return t.options().pixelArt ? 1f : 0.85f;
    }

    /** RGBA8 pixels resampled to size x size; cached until the source dimensions change. */
    public synchronized ByteBuffer pixels(int layer, int size) {
        if (layer < 0 || layer >= cache.length) return null;
        Layer slot = cache[layer];
        if (slot == null) slot = cache[layer] = new Layer(null);
        Texture t = slot.texture;
        int w = t == null ? 0 : t.width();
        int h = t == null ? 0 : t.height();
        boolean loaded = t != null && t.loaded();
        if (slot.pixels != null && slot.cachedSize == size && slot.cachedW == w
                && slot.cachedH == h && slot.cachedLoaded == loaded) return slot.pixels;

        ByteBuffer src = t == null ? null : t.pixels();
        if (src != null) src.rewind();
        boolean nearest = t == null || isNearest(layer);
        ByteBuffer dst = ByteBuffer.allocate(size * size * 4);
        if (src == null || w <= 0 || h <= 0) {
            while (dst.hasRemaining()) dst.put((byte) 255);
        } else {
            int srcBytes = w * h * 4;
            int available = Math.min(src.remaining(), srcBytes);
            if (available < srcBytes) {
                while (dst.hasRemaining()) dst.put((byte) 255);
            } else {
                byte[] out = dst.array();
                byte[] in = src.hasArray() ? src.array() : new byte[srcBytes];
                if (!src.hasArray()) src.get(in);
                int base = src.hasArray() ? src.arrayOffset() : 0;
                resample(in, base, w, h, out, size, nearest);
            }
        }
        dst.flip();
        slot.pixels = dst;
        slot.cachedSize = size;
        slot.cachedW = w;
        slot.cachedH = h;
        slot.cachedLoaded = loaded;
        return dst;
    }

    private static void resample(byte[] src, int base, int sw, int sh, byte[] dst, int size, boolean nearest) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int di = (y * size + x) * 4;
                int si;
                if (nearest) {
                    int sx = Math.min(sw - 1, x * sw / size);
                    int sy = Math.min(sh - 1, y * sh / size);
                    si = base + (sy * sw + sx) * 4;
                    dst[di] = src[si]; dst[di + 1] = src[si + 1];
                    dst[di + 2] = src[si + 2]; dst[di + 3] = src[si + 3];
                } else {
                    float fx = (x + 0.5f) * sw / size - 0.5f;
                    float fy = (y + 0.5f) * sh / size - 0.5f;
                    int x0 = (int) Math.floor(fx), y0 = (int) Math.floor(fy);
                    float ax = fx - x0, ay = fy - y0;
                    int xa = clamp(x0, sw), xb = clamp(x0 + 1, sw);
                    int ya = clamp(y0, sh), yb = clamp(y0 + 1, sh);
                    int i00 = base + (ya * sw + xa) * 4, i10 = base + (ya * sw + xb) * 4;
                    int i01 = base + (yb * sw + xa) * 4, i11 = base + (yb * sw + xb) * 4;
                    for (int c = 0; c < 4; c++) {
                        float a = lerp(src[i00 + c] & 0xFF, src[i10 + c] & 0xFF, ax);
                        float b = lerp(src[i01 + c] & 0xFF, src[i11 + c] & 0xFF, ax);
                        dst[di + c] = (byte) Math.round(lerp(a, b, ay));
                    }
                }
            }
        }
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }
    private static int clamp(int v, int max) { return v < 0 ? 0 : (v >= max ? max - 1 : v); }

    /** Writes one std430 material entry (12 x 4 bytes) at the buffer's current position. */
    public void writeMaterial(int index, ByteBuffer dst) {
        BlockType type = materialType(index);
        for (int face = 0; face < 4; face++) {
            Texture tex = type == null ? null : type.face(face);
            dst.putInt(layerOrRegister(tex));
        }
        for (int face = 4; face < 6; face++) {
            Texture tex = type == null ? null : type.face(face);
            dst.putInt(layerOrRegister(tex));
        }
        int firstLayer = type == null ? 0 : layerOrRegister(type.face(0));
        float roughness = index == 0 ? 0.85f : roughness(firstLayer);
        boolean nearest = isNearest(firstLayer);
        boolean srgb = isSrgb(firstLayer);
        dst.putInt(Float.floatToRawIntBits(roughness));
        dst.putInt((nearest ? 1 : 0) | (srgb ? 2 : 0));
        dst.putFloat(roughness);
        dst.putFloat(nearest ? 1f : 0f);
        dst.putFloat(srgb ? 1f : 0f);
        dst.putFloat(0f);
    }
}

package onestep.world;

import onestep.core.GameException;
import onestep.math.Noise;

/**
 * Terrain palette and height profile used by {@link WorldGen}.
 *
 * <p>All heights are integer voxel counts (1/64 unit). Every noise call uses an explicit
 * seed overload; this class never reads or writes {@link Noise#seed(long)} state.
 */
public final class Biome {
    /** Decoration callback evaluated by WorldGen.decorate when no global callback is set. */
    @FunctionalInterface
    public interface DecorationFn {
        BlockState decorate(int x, int y, int z, long seed, Biome biome);
    }

    private static final long HEIGHT_SALT = 0x486549474854L;
    private static final float DEFAULT_NOISE_SCALE = 1f / 2048f;

    private final String name;
    private BlockType surface, filler, stone;
    private float heightScale = 128f, heightOffset = 512f, noiseScale = DEFAULT_NOISE_SCALE;
    private DecorationFn decoration;

    public Biome(String name) {
        if (name == null || name.isBlank()) throw new GameException("Biome name must not be blank");
        this.name = name;
    }

    public static Biome create(String name) { return new Biome(name); }

    public String name() { return name; }

    public Biome surface(BlockType t) { surface = t; return this; }
    public Biome filler(BlockType t) { filler = t; return this; }
    public Biome stone(BlockType t) { stone = t; return this; }
    public Biome blocks(BlockType surface, BlockType filler, BlockType stone) {
        return surface(surface).filler(filler).stone(stone);
    }
    public Biome heightScale(float s) { heightScale = s; return this; }
    public Biome heightOffset(float o) { heightOffset = o; return this; }
    public Biome heightOffsetVoxels(int o) { heightOffset = o; return this; }
    public Biome noiseScale(float s) { noiseScale = s > 0f ? s : DEFAULT_NOISE_SCALE; return this; }
    public Biome decoration(DecorationFn fn) { decoration = fn; return this; }

    public BlockType surface() { return surface; }
    public BlockType filler() { return filler; }
    public BlockType stone() { return stone; }
    public float heightScale() { return heightScale; }
    public float heightOffset() { return heightOffset; }
    public float noiseScale() { return noiseScale; }
    public DecorationFn decoration() { return decoration; }

    /** Deterministic height in voxels at the given voxel x/z. */
    public float height(float x, float z, long seed) {
        float n = fbm(x * noiseScale, z * noiseScale, 4, 2f, 0.5f, seed ^ HEIGHT_SALT);
        return heightOffset + heightScale * n;
    }

    /**
     * Smoothly blends two biome heights. The blend weight itself comes from explicit-seed
     * low-frequency noise, so borders are continuous and independent of chunk order.
     */
    public static float blend(Biome a, Biome b, float x, float z, long seed) {
        if (a == null) return b == null ? 0f : b.height(x, z, seed);
        if (b == null || a == b) return a.height(x, z, seed);
        float t = blendWeight(a, b, x, z, seed);
        return a.height(x, z, seed) * (1f - t) + b.height(x, z, seed) * t;
    }

    /** Smoothstep weight in [0,1] for the border between two biomes. */
    public static float blendWeight(Biome a, Biome b, float x, float z, long seed) {
        if (a == null || b == null || a == b) return 0f;
        float n = Noise.value(x * DEFAULT_NOISE_SCALE * 0.5f, z * DEFAULT_NOISE_SCALE * 0.5f,
                seed ^ HEIGHT_SALT ^ 0x424C4E44L);
        float t = n * 0.5f + 0.5f;
        return smoothstep(0.44f, 0.56f, t);
    }

    public static float smoothstep(float a, float b, float v) {
        if (b <= a) return v < a ? 0f : 1f;
        float t = (v - a) / (b - a);
        t = t < 0f ? 0f : t > 1f ? 1f : t;
        return t * t * (3f - 2f * t);
    }

    /** Seeded fbm built only from explicit-seed Noise.value overloads. */
    public static float fbm(float x, float z, int octaves, float lacunarity, float gain, long seed) {
        int oct = Math.max(1, Math.min(8, octaves));
        float sum = 0f, amp = 1f, freq = 1f, norm = 0f;
        for (int i = 0; i < oct; i++) {
            sum += amp * Noise.value(x * freq, z * freq, seed + i * 0x9E3779B97F4A7C15L);
            norm += amp;
            amp *= gain;
            freq *= lacunarity;
        }
        return norm > 0f ? sum / norm : 0f;
    }

    @Override public String toString() { return "Biome(" + name + ")"; }
}

package onestep.world;

import onestep.core.GameException;
import onestep.math.Aabb;
import onestep.math.Noise;
import onestep.math.Random;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Deterministic, order-independent voxel world generator.
 *
 * <p>Every random decision is derived from {@link Random#hash(int,int,int,long)} or an explicit
 * seed overload of {@link Noise}; no shared stateful {@code Random} and no global
 * {@code Noise.seed} is ever used. The same seed therefore produces the same blocks whether a
 * caller generates a whole region or many chunks in any order or on any thread.
 *
 * <h2>Generation contract</h2>
 * {@link Aabb} bounds are voxel space and max-exclusive; voxel coordinates are integers on the
 * 1/64-unit grid. Terrain is emitted on the coarsest common footprint of the configured block
 * types (64 voxels for normal blocks, smaller for explicitly sized ones). Structures use their
 * own exact voxel footprints.
 *
 * <h2>Structure placement</h2>
 * Each structure occupies a seeded cell grid. For every cell a hash decides presence
 * ({@code frequency}), two more hashes jitter the origin within the cell, and the Y origin is
 * derived from the terrain height at that jittered point. A whole structure is emitted whenever
 * its footprint overlaps the requested bounds, including across chunk borders. Candidate
 * placements are stored in a {@link TreeMap} keyed by a deterministic
 * {@code (seed, structure index, cell)} key, so a structure that is discovered from several
 * chunks is emitted exactly once and conflicting placements always resolve in the same order.
 */
public final class WorldGen {
    private static final long HEIGHT_SALT = 0x574F524C444854L;
    private static final long BIOME_SALT = 0x42494F4D4553414CL;
    private static final long CAVE_SALT = 0x4341564553414C54L;
    private static final long CAVE_DETAIL_SALT = 0x4341564544455441L;
    private static final long ORE_SALT = 0x4F524553414C5445L;
    private static final long POP_SALT = 0x504F50554C415445L;
    private static final long DECORATE_SALT = 0x4445434F52415445L;
    private static final long STRUCT_SALT = 0x5354525543545341L;
    private static final float BIOME_SELECT_SCALE = 1f / 4096f;
    private static final long GOLDEN = 0x9E3779B97F4A7C15L;

    // ------------------------------------------------------------- callbacks

    /** Context object passed to {@link GeneratorFn}. All coordinates are voxel-space ints. */
    public static final class GenContext {
        public final int x, y, z;
        public final long seed;
        public final Biome biome;
        public GenContext(int x, int y, int z, long seed, Biome biome) {
            this.x = x; this.y = y; this.z = z; this.seed = seed; this.biome = biome;
        }
    }

    @FunctionalInterface
    public interface GeneratorFn { BlockState generate(GenContext context); }

    /** Arity overload so {@code (x,y,z,seed,biome) -> ...} lambdas also work with layer(). */
    @FunctionalInterface
    public interface GeneratorFn5 { BlockState generate(int x, int y, int z, long seed, Biome biome); }

    public static final class PopContext {
        public final int x, y, z;
        public final long seed;
        public final Biome biome;
        public PopContext(int x, int y, int z, long seed, Biome biome) {
            this.x = x; this.y = y; this.z = z; this.seed = seed; this.biome = biome;
        }
    }

    @FunctionalInterface
    public interface PopulatorFn { BlockState place(PopContext context); }

    @FunctionalInterface
    public interface PopulatorFn4 { BlockState place(int x, int y, int z, long seed); }

    @FunctionalInterface
    public interface PopulatorFn3 { BlockState place(int x, int y, int z); }

    @FunctionalInterface
    public interface NoiseFn { float sample(float x, float z, long seed); }

    @FunctionalInterface
    public interface NoiseFn3 { float sample(float x, float y, float z, long seed); }

    // ------------------------------------------------------------- options

    public static final class CavesOptions {
        private float scale = 1f / 96f, threshold = -0.55f;
        private int minY = Integer.MIN_VALUE, maxY = Integer.MAX_VALUE;

        public static CavesOptions create() { return new CavesOptions(); }
        public CavesOptions scale(float s) { scale = s > 0f ? s : 1f / 96f; return this; }
        public float scale() { return scale; }
        public CavesOptions threshold(float t) { threshold = t; return this; }
        public float threshold() { return threshold; }
        public CavesOptions density(float d) { return threshold(1f - 2f * d); }
        public CavesOptions minY(int y) { minY = y; return this; }
        public int minY() { return minY; }
        public CavesOptions maxY(int y) { maxY = y; return this; }
        public int maxY() { return maxY; }
    }

    public static final class OreOptions {
        private BlockType type;
        private float frequency = 0.02f;
        private int clusterSize = 1, minY = Integer.MIN_VALUE, maxY = Integer.MAX_VALUE;

        public static OreOptions create() { return new OreOptions(); }
        public OreOptions type(BlockType t) { type = t; return this; }
        public OreOptions block(BlockType t) { return type(t); }
        public BlockType type() { return type; }
        public OreOptions frequency(float f) { frequency = Math.max(0f, f); return this; }
        public OreOptions threshold(float f) { return frequency(f); }
        public float frequency() { return frequency; }
        public OreOptions clusterSize(int n) { clusterSize = Math.max(1, n); return this; }
        public int clusterSize() { return clusterSize; }
        public OreOptions minY(int y) { minY = y; return this; }
        public int minY() { return minY; }
        public OreOptions maxY(int y) { maxY = y; return this; }
        public int maxY() { return maxY; }
    }

    // ------------------------------------------------------------- state

    private static final class StructureEntry {
        final Structure structure;
        final float frequency;
        final long salt;
        StructureEntry(Structure structure, float frequency, long salt) {
            this.structure = structure; this.frequency = frequency; this.salt = salt;
        }
    }

    private static final class Placement {
        final Structure structure;
        final int ox, oy, oz;
        Placement(Structure structure, int ox, int oy, int oz) {
            this.structure = structure; this.ox = ox; this.oy = oy; this.oz = oz;
        }
    }

    private final long seed;
    private final float caveOffsetX, caveOffsetY, caveOffsetZ;
    private final List<GeneratorFn> layers = new ArrayList<>();
    private final List<Biome> biomes = new ArrayList<>();
    private final List<StructureEntry> structures = new ArrayList<>();
    private final List<PopulatorFn> populateFns = new ArrayList<>();
    private final List<PopulatorFn> decorateFns = new ArrayList<>();
    private CavesOptions caves;
    private OreOptions ores;
    private BlockType liquid;
    private int waterLevel = Integer.MIN_VALUE;
    private NoiseFn heightFn;
    private NoiseFn3 heightFn3;
    private float heightScale = 1f, heightAmplitude = 1f;
    private int terraces;

    private WorldGen(long seed) {
        this.seed = seed;
        caveOffsetX = rand01(7, 11, 13, seed) * 4096f;
        caveOffsetY = rand01(17, 19, 23, seed) * 4096f;
        caveOffsetZ = rand01(29, 31, 37, seed) * 4096f;
        biomes.add(defaultBiome());
    }

    public static WorldGen create(long seed) { return new WorldGen(seed); }

    public long seed() { return seed; }

    // ------------------------------------------------------------- fluent configuration

    public WorldGen layer(GeneratorFn fn) {
        if (fn == null) throw new GameException("GeneratorFn must not be null");
        layers.add(fn); return this;
    }

    public WorldGen layer(GeneratorFn5 fn) {
        if (fn == null) throw new GameException("GeneratorFn5 must not be null");
        return layer((GenContext c) -> fn.generate(c.x, c.y, c.z, c.seed, c.biome));
    }

    public WorldGen biome(Biome b) {
        if (b == null) throw new GameException("Biome must not be null");
        if (biomes.size() == 1 && isEmptyPalette(biomes.get(0))) biomes.clear();
        biomes.add(b);
        return this;
    }

    public WorldGen structure(Structure s, float frequency) {
        if (s == null) throw new GameException("Structure must not be null");
        if (frequency < 0f || frequency > 1f) {
            throw new GameException("Structure frequency must be in [0,1]: " + frequency);
        }
        structures.add(new StructureEntry(s, frequency, seed ^ STRUCT_SALT ^ (structures.size() * GOLDEN)));
        return this;
    }

    public WorldGen caves(CavesOptions opts) { caves = opts; return this; }

    public WorldGen ores(OreOptions opts) { ores = opts; return this; }

    public WorldGen water(int levelVoxels, BlockType liquidType) {
        if (liquidType == null) throw new GameException("Water liquid type must not be null");
        waterLevel = levelVoxels; liquid = liquidType;
        return this;
    }

    public WorldGen heightmap(NoiseFn fn, float scale, float amplitude) {
        heightFn = fn; heightFn3 = null;
        heightScale = scale > 0f ? scale : 1f; heightAmplitude = amplitude;
        return this;
    }

    public WorldGen heightmap(NoiseFn3 fn, float scale, float amplitude) {
        heightFn3 = fn; heightFn = null;
        heightScale = scale > 0f ? scale : 1f; heightAmplitude = amplitude;
        return this;
    }

    public WorldGen terraces(int n) { terraces = Math.max(0, n); return this; }

    public WorldGen populate(PopulatorFn fn) {
        if (fn == null) throw new GameException("PopulatorFn must not be null");
        populateFns.add(fn); return this;
    }

    public WorldGen populate(PopulatorFn4 fn) {
        if (fn == null) throw new GameException("PopulatorFn4 must not be null");
        return populate((PopContext c) -> fn.place(c.x, c.y, c.z, c.seed));
    }

    public WorldGen populate(PopulatorFn3 fn) {
        if (fn == null) throw new GameException("PopulatorFn3 must not be null");
        return populate((PopContext c) -> fn.place(c.x, c.y, c.z));
    }

    public WorldGen decorate(PopulatorFn fn) {
        if (fn == null) throw new GameException("PopulatorFn must not be null");
        decorateFns.add(fn); return this;
    }

    public WorldGen decorate(PopulatorFn4 fn) {
        if (fn == null) throw new GameException("PopulatorFn4 must not be null");
        return decorate((PopContext c) -> fn.place(c.x, c.y, c.z, c.seed));
    }

    public WorldGen decorate(PopulatorFn3 fn) {
        if (fn == null) throw new GameException("PopulatorFn3 must not be null");
        return decorate((PopContext c) -> fn.place(c.x, c.y, c.z));
    }

    // ------------------------------------------------------------- queries / generation

    /** Dominant biome at voxel x/z; the selector is seeded low-frequency noise. */
    public Biome biomeAt(float x, float z) {
        if (biomes.isEmpty()) return defaultBiome();
        if (biomes.size() == 1) return biomes.get(0);
        float selector = biomeSelector(x, z) * biomes.size();
        int idx = (int) Math.floor(selector);
        if (idx < 0) idx = 0;
        if (idx >= biomes.size()) idx = biomes.size() - 1;
        return biomes.get(idx);
    }

    /** Generates blocks in a voxel-space Aabb (max-exclusive). */
    public List<PlacedBlock> generate(Aabb voxelBounds) {
        if (voxelBounds == null) throw new GameException("Generation bounds must not be null");
        int minX = (int) Math.floor(voxelBounds.minX), minY = (int) Math.floor(voxelBounds.minY),
                minZ = (int) Math.floor(voxelBounds.minZ);
        int maxX = (int) Math.ceil(voxelBounds.maxX), maxY = (int) Math.ceil(voxelBounds.maxY),
                maxZ = (int) Math.ceil(voxelBounds.maxZ);
        if (minX >= maxX || minY >= maxY || minZ >= maxZ) return new ArrayList<>();

        int cell = terrainCellSize();
        int x0 = ceilDiv(minX, cell) * cell, y0 = ceilDiv(minY, cell) * cell, z0 = ceilDiv(minZ, cell) * cell;
        HashMap<Long, BlockState> map = new HashMap<>();

        for (int z = z0; z < maxZ; z += cell) {
            for (int x = x0; x < maxX; x += cell) {
                float cx = x + cell * 0.5f, cz = z + cell * 0.5f;
                Biome biome = biomeAt(cx, cz);
                int surface = quantizedHeight(heightAt(cx, cz), cell);
                for (int y = y0; y <= surface && y < maxY; y += cell) {
                    if (caves != null && isCave(x + cell / 2, y + cell / 2, z + cell / 2)) continue;
                    BlockType type = pickTerrain(biome, y, surface, cell);
                    if (type == null || type == BlockType.AIR) continue;
                    map.put(voxelKey(x, y, z), BlockState.of(type));
                }
                if (liquid != null && liquid != BlockType.AIR && waterLevel > y0) {
                    int stop = Math.min(maxY, floorDiv(waterLevel, cell) * cell);
                    for (int y = y0; y < stop; y += cell) {
                        if (!map.containsKey(voxelKey(x, y, z))) map.put(voxelKey(x, y, z), BlockState.of(liquid));
                    }
                }
            }
        }

        applyOres(map);
        applyLayers(map, x0, y0, z0, maxX, maxY, maxZ, cell);
        applyStructures(map, minX, minY, minZ, maxX, maxY, maxZ);
        applyPopulators(map, x0, y0, z0, maxX, maxY, maxZ, cell);
        return emit(map);
    }

    /** Generates exactly the voxel region of chunk (cx,cy,cz); 1024 voxels per chunk edge. */
    public List<PlacedBlock> generateChunk(int cx, int cy, int cz) {
        int edge = Grid.CHUNK_VOXELS;
        return generate(new Aabb((float) cx * edge, (float) cy * edge, (float) cz * edge,
                (float) (cx + 1) * edge, (float) (cy + 1) * edge, (float) (cz + 1) * edge));
    }

    // ------------------------------------------------------------- terrain helpers

    private static Biome defaultBiome() {
        BlockType surface = resolve("grass", "grass_block", "dirt", "stone");
        BlockType filler = resolve("dirt", "stone");
        BlockType stone = resolve("stone", "dirt");
        return Biome.create("default").blocks(surface, filler, stone);
    }

    private static boolean isEmptyPalette(Biome b) {
        return (b.surface() == null || b.surface() == BlockType.AIR)
                && (b.filler() == null || b.filler() == BlockType.AIR)
                && (b.stone() == null || b.stone() == BlockType.AIR);
    }

    private static BlockType resolve(String... names) {
        for (String n : names) {
            BlockType t = BlockType.byName(n);
            if (t != null && t != BlockType.AIR) return t;
        }
        for (BlockType t : BlockType.all()) if (t != BlockType.AIR) return t;
        return BlockType.AIR;
    }

    private int terrainCellSize() {
        int cell = Grid.VOXELS_PER_UNIT;
        for (Biome b : biomes) cell = Math.min(cell, minSize(b.surface(), cell));
        for (Biome b : biomes) {
            cell = Math.min(cell, minSize(b.filler(), cell));
            cell = Math.min(cell, minSize(b.stone(), cell));
        }
        if (liquid != null) cell = Math.min(cell, minSize(liquid, cell));
        if (ores != null && ores.type() != null) cell = Math.min(cell, minSize(ores.type(), cell));
        return Math.max(1, cell);
    }

    private static int minSize(BlockType type, int fallback) {
        if (type == null || type == BlockType.AIR) return fallback;
        int s = Math.min(Math.min(type.sizeX(), type.sizeY()), type.sizeZ());
        return s > 0 ? s : fallback;
    }

    private static BlockType pickTerrain(Biome biome, int y, int surface, int cell) {
        if (y >= surface) return biome.surface();
        if (y > surface - 4 * cell) return biome.filler();
        return biome.stone();
    }

    private float biomeSelector(float x, float z) {
        float n = Noise.value(x * BIOME_SELECT_SCALE, z * BIOME_SELECT_SCALE, seed ^ BIOME_SALT);
        return n * 0.5f + 0.5f;
    }

    private float heightAt(float x, float z) {
        if (heightFn3 != null) return heightAmplitude * heightFn3.sample(x * heightScale, 0f, z * heightScale, seed);
        if (heightFn != null) return heightAmplitude * heightFn.sample(x * heightScale, z * heightScale, seed);
        if (biomes.isEmpty()) return 0f;
        if (biomes.size() == 1) return biomes.get(0).height(x, z, seed);
        float selector = biomeSelector(x, z) * biomes.size();
        int idx = (int) Math.floor(selector);
        if (idx < 0) idx = 0;
        if (idx >= biomes.size()) idx = biomes.size() - 1;
        Biome a = biomes.get(idx), b = biomes.get(Math.min(idx + 1, biomes.size() - 1));
        if (a == b) return a.height(x, z, seed);
        float frac = selector - idx;
        float t = Biome.smoothstep(0.78f, 0.98f, frac);
        return a.height(x, z, seed) * (1f - t) + b.height(x, z, seed) * t;
    }

    private int quantizedHeight(float h, int cell) {
        if (terraces > 0) h = Math.round(h / terraces) * (float) terraces;
        return floorDiv((int) Math.floor(h), cell) * cell;
    }

    private boolean isCave(int x, int y, int z) {
        CavesOptions c = caves;
        if (c == null || y < c.minY() || y > c.maxY()) return false;
        float fx = x * c.scale() + caveOffsetX, fy = y * c.scale() + caveOffsetY, fz = z * c.scale() + caveOffsetZ;
        if (Noise.value(fx, fy, fz, seed ^ CAVE_SALT) >= c.threshold()) return false;
        return Noise.value(fx * 2.3f + 11f, fy * 2.3f - 7f, fz * 2.3f + 23f, seed ^ CAVE_DETAIL_SALT) < 0.45f;
    }

    private void applyOres(Map<Long, BlockState> map) {
        OreOptions o = ores;
        if (o == null || o.type() == null || o.type() == BlockType.AIR || o.frequency() <= 0f) return;
        int cluster = o.clusterSize();
        for (Map.Entry<Long, BlockState> e : map.entrySet()) {
            int[] xyz = decode(e.getKey());
            if (xyz[1] < o.minY() || xyz[1] > o.maxY()) continue;
            int cx = floorDiv(xyz[0], cluster), cy = floorDiv(xyz[1], cluster), cz = floorDiv(xyz[2], cluster);
            float h = rand01(cx, cy, cz, seed ^ ORE_SALT);
            if (h >= o.frequency()) continue;
            int variant = randomVariant(xyz[0], xyz[1], xyz[2], Math.max(1, o.type().variants()));
            map.put(e.getKey(), BlockState.of(o.type()).rotation(0).variant(variant));
        }
    }

    private void applyLayers(Map<Long, BlockState> map, int x0, int y0, int z0,
                             int maxX, int maxY, int maxZ, int cell) {
        if (layers.isEmpty()) return;
        for (int z = z0; z < maxZ; z += cell) {
            for (int x = x0; x < maxX; x += cell) {
                Biome biome = biomeAt(x, z);
                for (int y = y0; y < maxY; y += cell) {
                    GenContext context = new GenContext(x, y, z, seed, biome);
                    for (GeneratorFn fn : layers) {
                        BlockState state = fn.generate(context);
                        if (state == null || state.type() == null || state.type() == BlockType.AIR) continue;
                        map.put(voxelKey(x, y, z), state);
                    }
                }
            }
        }
    }

    private void applyStructures(Map<Long, BlockState> map,
                                 int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        if (structures.isEmpty()) return;
        TreeMap<Long, Placement> placements = new TreeMap<>();
        for (int si = 0; si < structures.size(); si++) {
            StructureEntry entry = structures.get(si);
            Structure s = entry.structure;
            Aabb b = s.bounds();
            int spanX = (int) Math.ceil(b.maxX - b.minX), spanY = (int) Math.ceil(b.maxY - b.minY),
                    spanZ = (int) Math.ceil(b.maxZ - b.minZ);
            int cellSize = Math.max(Grid.CHUNK_VOXELS, 2 * Math.max(spanX, Math.max(spanY, spanZ)));
            int loX = floorDiv(minX - spanX - cellSize, cellSize), hiX = floorDiv(maxX + spanX + cellSize, cellSize);
            int loZ = floorDiv(minZ - spanZ - cellSize, cellSize), hiZ = floorDiv(maxZ + spanZ + cellSize, cellSize);
            for (int cx = loX; cx <= hiX; cx++) {
                for (int cz = loZ; cz <= hiZ; cz++) {
                    if (rand01(cx, 0, cz, entry.salt) >= entry.frequency) continue;
                    int jx = (int) (rand01(cx, 1, cz, entry.salt) * Math.max(1, cellSize - spanX));
                    int jz = (int) (rand01(cx, 2, cz, entry.salt) * Math.max(1, cellSize - spanZ));
                    int ox = cx * cellSize + jx, oz = cz * cellSize + jz;
                    float ground = heightAt(ox + spanX * 0.5f, oz + spanZ * 0.5f);
                    int oy = floorDiv((int) Math.floor(ground - b.minY), Grid.VOXELS_PER_UNIT) * Grid.VOXELS_PER_UNIT;
                    long placementKey = seed ^ (si * GOLDEN) ^ (cx * 0xBF58476D1CE4E5B9L)
                            ^ (cz * 0x94D049BB133111EBL);
                    placements.putIfAbsent(placementKey, new Placement(s, ox, oy, oz));
                }
            }
        }
        HashMap<Long, BlockState> placed = new HashMap<>();
        for (Placement p : placements.values()) {
            List<StructureBlock> blocks = new ArrayList<>(p.structure.blocks());
            blocks.sort(Comparator.comparingLong(b -> voxelKey(b.vx, b.vy, b.vz)));
            for (StructureBlock b : blocks) {
                int x = p.ox + b.vx, y = p.oy + b.vy, z = p.oz + b.vz;
                if (x < minX || x >= maxX || y < minY || y >= maxY || z < minZ || z >= maxZ) continue;
                placed.putIfAbsent(voxelKey(x, y, z), b.state);
            }
        }
        map.putAll(placed);
    }

    private void applyPopulators(Map<Long, BlockState> map, int x0, int y0, int z0,
                                 int maxX, int maxY, int maxZ, int cell) {
        if (populateFns.isEmpty() && decorateFns.isEmpty()) {
            for (Biome b : biomes) if (b.decoration() != null) {
                applyBiomeDecorations(map, x0, z0, maxX, maxY, maxZ, cell);
                return;
            }
            return;
        }
        for (int z = z0; z < maxZ; z += cell) {
            for (int x = x0; x < maxX; x += cell) {
                Biome biome = biomeAt(x, z);
                int surface = quantizedHeight(heightAt(x + cell * 0.5f, z + cell * 0.5f), cell);
                int y = surface + cell;
                if (y < y0 || y >= maxY) continue;
                float p = rand01(x, 0, z, seed ^ POP_SALT);
                if (p < 0.5f) {
                    applyOne(map, populateFns, x, y, z, biome);
                }
                float d = rand01(x, 1, z, seed ^ DECORATE_SALT);
                if (d < 0.35f) {
                    applyOne(map, decorateFns, x, y, z, biome);
                    if (d < 0.15f && biome.decoration() != null) {
                        BlockState state = biome.decoration().decorate(x, y, z, seed, biome);
                        putIfAbsentState(map, x, y, z, state);
                    }
                }
            }
        }
    }

    private void applyBiomeDecorations(Map<Long, BlockState> map, int x0, int z0,
                                       int maxX, int maxY, int maxZ, int cell) {
        for (int z = z0; z < maxZ; z += cell) {
            for (int x = x0; x < maxX; x += cell) {
                Biome biome = biomeAt(x, z);
                if (biome.decoration() == null) continue;
                int surface = quantizedHeight(heightAt(x + cell * 0.5f, z + cell * 0.5f), cell);
                int y = surface + cell;
                if (y < maxY && rand01(x, 2, z, seed ^ DECORATE_SALT) < 0.25f) {
                    BlockState state = biome.decoration().decorate(x, y, z, seed, biome);
                    putIfAbsentState(map, x, y, z, state);
                }
            }
        }
    }

    private void applyOne(Map<Long, BlockState> map, List<PopulatorFn> fns,
                          int x, int y, int z, Biome biome) {
        if (fns.isEmpty()) return;
        PopContext context = new PopContext(x, y, z, seed, biome);
        for (PopulatorFn fn : fns) putIfAbsentState(map, x, y, z, fn.place(context));
    }

    private static void putIfAbsentState(Map<Long, BlockState> map, int x, int y, int z, BlockState state) {
        if (state == null || state.type() == null || state.type() == BlockType.AIR) return;
        map.putIfAbsent(voxelKey(x, y, z), state);
    }

    private List<PlacedBlock> emit(Map<Long, BlockState> map) {
        List<Long> keys = new ArrayList<>(map.keySet());
        keys.sort(Long::compare);
        List<PlacedBlock> out = new ArrayList<>(keys.size());
        for (long k : keys) {
            int[] xyz = decode(k);
            BlockState state = map.get(k);
            PlacedBlock b = new PlacedBlock(state.type(), xyz[0], xyz[1], xyz[2],
                    state.rotation(), state.variant(), 0L);
            b.state = state.copy();
            out.add(b);
        }
        return out;
    }

    // ------------------------------------------------------------- deterministic helpers

    private int randomVariant(int x, int y, int z, int count) {
        return Math.floorMod(Random.hash(x, y, z, seed), count);
    }

    private static float rand01(int x, int y, int z, long seed) {
        return (Random.hash(x, y, z, seed) & 0x7fffffff) / (float) Integer.MAX_VALUE;
    }

    private static int floorDiv(int a, int b) { return Math.floorDiv(a, b); }
    private static int ceilDiv(int a, int b) { return -Math.floorDiv(-a, b); }

    private static long voxelKey(int x, int y, int z) {
        return (((long) x & 0x1FFFFFL) << 42) | (((long) y & 0x1FFFFFL) << 21) | ((long) z & 0x1FFFFFL);
    }

    private static int[] decode(long key) {
        int x = (int) ((key >>> 42) & 0x1FFFFFL), y = (int) ((key >>> 21) & 0x1FFFFFL), z = (int) (key & 0x1FFFFFL);
        if ((x & 0x100000) != 0) x |= ~0x1FFFFF;
        if ((y & 0x100000) != 0) y |= ~0x1FFFFF;
        if ((z & 0x100000) != 0) z |= ~0x1FFFFF;
        return new int[]{x, y, z};
    }
}

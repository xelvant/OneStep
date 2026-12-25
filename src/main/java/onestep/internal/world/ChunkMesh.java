package onestep.internal.world;

import onestep.assets.Texture;
import onestep.world.PlacedBlock;
import onestep.world.World;

/**
 * Worker-produced CPU mesh. One submesh per opaque/transparent phase; no Vulkan types
 * cross into this class. The vertex format carries the block texture array layer and
 * material slot, flags and face index in floats 12..15, and the packed light/AO value in
 * float 11 (the vertex alpha slot). Float 11 is 1.0 in FLAT mode, so legacy meshes and the
 * M3a golden hash are unchanged.
 */
public final class ChunkMesh {
    public static final int VERTEX_FLOATS = 16; // pos3 normal3 uv2 color4 layer material flags face
    public static final int VERTEX_STRIDE = VERTEX_FLOATS * Float.BYTES;
    /** Halo edge in cells: one chunk of cells plus one cell of neighbours on each side. */
    public static final int HALO_CELLS = 18;

    public static final class Part {
        /** Legacy field retained for callers that still group by texture; render path ignores it. */
        public final Texture texture;
        public final int layer;
        public final int material;
        public final int indexOffset, indexCount;
        public final boolean transparent;

        public Part(Texture texture, int indexOffset, int indexCount, boolean transparent) {
            this(texture, 0, 0, indexOffset, indexCount, transparent);
        }

        public Part(Texture texture, int layer, int material, int indexOffset, int indexCount,
                    boolean transparent) {
            this.texture = texture;
            this.layer = layer;
            this.material = material;
            this.indexOffset = indexOffset;
            this.indexCount = indexCount;
            this.transparent = transparent;
        }
    }

    public static final class Data {
        public final float[] vertices;
        public final int[] indices;
        public final Part[] parts;

        public Data(float[] vertices, int[] indices, Part[] parts) {
            this.vertices = vertices;
            this.indices = indices;
            this.parts = parts;
        }
    }

    public final int cx, cy, cz;
    public final long generation;
    public final World.LightingMode lighting;
    public final PlacedBlock[] blocks;
    /** Blocks overlapping this chunk plus a one-voxel halo; used for true corner AO only. */
    public final PlacedBlock[] halo;
    /** Sky and block nibbles over {@link #HALO_CELLS} cubed cells, one byte each. */
    public final byte[] lightSky, lightBlock;
    public final float lightCurve, skyStrength;
    public final float blockColorR, blockColorG, blockColorB;
    public final Data opaque;
    public final Data transparent;
    public final long bytes;
    public final double buildMs;
    public final int faces;
    public final int triangles;

    public ChunkMesh(int cx, int cy, int cz, long generation, World.LightingMode lighting,
                     PlacedBlock[] blocks, Data opaque, Data transparent,
                     long bytes, double buildMs, int faces) {
        this(cx, cy, cz, generation, lighting, blocks, blocks, null, null, 2.2f, 1f,
                1f, 0.72f, 0.42f, opaque, transparent, bytes, buildMs, faces);
    }

    public ChunkMesh(int cx, int cy, int cz, long generation, World.LightingMode lighting,
                     PlacedBlock[] blocks, PlacedBlock[] halo, byte[] lightSky, byte[] lightBlock,
                     float lightCurve, float skyStrength,
                     float blockColorR, float blockColorG, float blockColorB,
                     Data opaque, Data transparent, long bytes, double buildMs, int faces) {
        this.cx = cx; this.cy = cy; this.cz = cz;
        this.generation = generation;
        this.lighting = lighting;
        this.blocks = blocks;
        this.halo = halo == null ? blocks : halo;
        this.lightSky = lightSky;
        this.lightBlock = lightBlock;
        this.lightCurve = lightCurve;
        this.skyStrength = skyStrength;
        this.blockColorR = blockColorR;
        this.blockColorG = blockColorG;
        this.blockColorB = blockColorB;
        this.opaque = opaque;
        this.transparent = transparent;
        this.bytes = bytes;
        this.buildMs = buildMs;
        this.faces = faces;
        this.triangles = faces * 2;
    }

    /** Drops the snapshot reference after the GPU upload has been recorded. */
    public void releaseCpuCache() { }
}

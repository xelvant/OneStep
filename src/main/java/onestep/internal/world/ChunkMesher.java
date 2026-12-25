package onestep.internal.world;

import onestep.assets.Texture;
import onestep.internal.gpu.BlockTextureTable;
import onestep.math.Mathf;
import onestep.world.BlockState;
import onestep.world.BlockType;
import onestep.world.Grid;
import onestep.world.PlacedBlock;
import onestep.world.VoxelBox;
import onestep.world.World;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;

/** Builds immutable chunk meshes off the render thread. */
public final class ChunkMesher {
    /** Vulkan-free registry: workers assign stable array layers/material slots. */
    private static final BlockTextureTable TEXTURES = BlockTextureTable.INSTANCE;

    private final ExecutorService workers;
    private final ConcurrentLinkedQueue<ChunkMesh> ready = new ConcurrentLinkedQueue<>();
    private final double[] recentMs = new double[256];
    private int recentCount, recentCursor;
    private long totalBytes;
    private long totalFaces;

    public ChunkMesher(ExecutorService workers) { this.workers = workers; }

    public void submit(ChunkMesh job, Runnable onDone) {
        workers.execute(() -> {
            long t0 = System.nanoTime();
            ChunkMesh built = build(job);
            double ms = (System.nanoTime() - t0) / 1_000_000.0;
            synchronized (this) {
                recentMs[recentCursor] = ms;
                recentCursor = (recentCursor + 1) % recentMs.length;
                recentCount = Math.min(recentCount + 1, recentMs.length);
                totalBytes += built.bytes;
                totalFaces += built.faces;
            }
            ready.offer(built);
            if (onDone != null) onDone.run();
        });
    }

    public ChunkMesh poll() { return ready.poll(); }
    public boolean hasPending() { return !ready.isEmpty(); }

    /** Builds a job inline for CPU tests; the render path always uses {@link #submit}. */
    public ChunkMesh buildNow(ChunkMesh job) { return build(job); }

    public synchronized float averageMs() {
        if (recentCount == 0) return 0f;
        double sum = 0;
        for (int i = 0; i < recentCount; i++) sum += recentMs[i];
        return (float) (sum / recentCount);
    }

    public synchronized float p99Ms() {
        if (recentCount == 0) return 0f;
        double[] copy = new double[recentCount];
        System.arraycopy(recentMs, 0, copy, 0, recentCount);
        java.util.Arrays.sort(copy);
        int idx = Math.max(0, (int) Math.ceil(0.99 * recentCount) - 1);
        return (float) copy[idx];
    }

    public synchronized long totalBytes() { return totalBytes; }
    public synchronized long totalFaces() { return totalFaces; }

    public String stats() {
        return String.format("mesh avg=%.2fms p99=%.2fms faces=%d bytes=%d pending=%d",
                averageMs(), p99Ms(), totalFaces, totalBytes, ready.size());
    }

    public void shutdown() {
        workers.shutdownNow();
        ready.clear();
    }

    // ------------------------------------------------------------------ build

    private static final class Box {
        int x0, y0, z0, x1, y1, z1;
        BlockType type;
        BlockState state;
        int variant;

        boolean opaque() { return type != null && type.opaque() && !type.liquid(); }
        boolean solid() { return type != null && type.solid(); }
        boolean contains(int x, int y, int z) {
            return x >= x0 && x < x1 && y >= y0 && y < y1 && z >= z0 && z < z1;
        }
    }

    private static final class Rect {
        int u0, v0, u1, v1;
        Rect(int u0, int v0, int u1, int v1) {
            this.u0 = u0; this.v0 = v0; this.u1 = u1; this.v1 = v1;
        }
        boolean valid() { return u1 > u0 && v1 > v0; }
    }

    private static final class Builder {
        float[] vertices = new float[256 * ChunkMesh.VERTEX_FLOATS];
        int[] indices = new int[384];
        int vertexCount, indexCount;
        final List<ChunkMesh.Part> parts = new ArrayList<>();
        Texture currentTexture;
        boolean currentTransparent;
        int currentLayer, currentMaterial;
        int currentStart, currentEnd;

        void ensureVertices(int extra) {
            int need = (vertexCount + extra) * ChunkMesh.VERTEX_FLOATS;
            if (need <= vertices.length) return;
            vertices = java.util.Arrays.copyOf(vertices, Math.max(need, vertices.length * 2));
        }

        void ensureIndices(int extra) {
            int need = indexCount + extra;
            if (need <= indices.length) return;
            indices = java.util.Arrays.copyOf(indices, Math.max(need, indices.length * 2));
        }

        void beginPart(Texture texture, boolean transparent, int layer, int material) {
            if (currentTransparent == transparent && currentEnd > currentStart) return;
            if (currentEnd > currentStart) {
                parts.add(new ChunkMesh.Part(currentTexture, currentLayer, currentMaterial,
                        currentStart, currentEnd - currentStart, currentTransparent));
            }
            currentTexture = texture;
            currentTransparent = transparent;
            currentLayer = layer;
            currentMaterial = material;
            currentStart = currentEnd = indexCount;
        }

        void quad(float[] pos, float nx, float ny, float nz, float[] uv,
                  float[] cr, float[] cg, float[] cb, float[] light, boolean flip,
                  Texture texture, boolean transparent, int layer, int material,
                  int flags, int face) {
            beginPart(texture, transparent, layer, material);
            ensureVertices(4);
            ensureIndices(6);
            int base = vertexCount;
            for (int i = 0; i < 4; i++) {
                int o = (base + i) * ChunkMesh.VERTEX_FLOATS;
                vertices[o] = pos[i * 3];
                vertices[o + 1] = pos[i * 3 + 1];
                vertices[o + 2] = pos[i * 3 + 2];
                vertices[o + 3] = nx;
                vertices[o + 4] = ny;
                vertices[o + 5] = nz;
                vertices[o + 6] = uv[i * 2];
                vertices[o + 7] = uv[i * 2 + 1];
                vertices[o + 8] = cr[i];
                vertices[o + 9] = cg[i];
                vertices[o + 10] = cb[i];
                vertices[o + 11] = light[i];
                vertices[o + 12] = layer;
                vertices[o + 13] = material;
                vertices[o + 14] = flags;
                vertices[o + 15] = face;
            }
            if (flip) {
                indices[indexCount++] = base; indices[indexCount++] = base + 2; indices[indexCount++] = base + 1;
                indices[indexCount++] = base; indices[indexCount++] = base + 3; indices[indexCount++] = base + 2;
            } else {
                indices[indexCount++] = base; indices[indexCount++] = base + 1; indices[indexCount++] = base + 2;
                indices[indexCount++] = base; indices[indexCount++] = base + 2; indices[indexCount++] = base + 3;
            }
            vertexCount += 4;
            currentEnd = indexCount;
        }

        ChunkMesh.Data finish() {
            if (currentEnd > currentStart) {
                parts.add(new ChunkMesh.Part(currentTexture, currentLayer, currentMaterial,
                        currentStart, currentEnd - currentStart, currentTransparent));
                currentStart = currentEnd;
            }
            return new ChunkMesh.Data(
                    java.util.Arrays.copyOf(vertices, vertexCount * ChunkMesh.VERTEX_FLOATS),
                    java.util.Arrays.copyOf(indices, indexCount),
                    parts.toArray(new ChunkMesh.Part[0]));
        }
    }

    private ChunkMesh build(ChunkMesh job) {
        List<Box> boxes = boxesOf(job.blocks);
        // Halo boxes are only occlusion witnesses for corner AO; they never emit faces.
        List<Box> occluders = job.halo == job.blocks ? boxes : boxesOf(job.halo);

        Builder opaque = new Builder();
        Builder transparent = new Builder();
        int faces = 0;
        int originX = job.cx * Grid.CHUNK_VOXELS;
        int originY = job.cy * Grid.CHUNK_VOXELS;
        int originZ = job.cz * Grid.CHUNK_VOXELS;

        for (int bi = 0; bi < boxes.size(); bi++) {
            Box box = boxes.get(bi);
            boolean isTransparent = !box.opaque();
            Builder out = isTransparent ? transparent : opaque;
            for (int face = 0; face < 6; face++) {
                int plane = facePlane(box, face);
                Rect full = faceRect(box, face);
                List<Rect> pieces = new ArrayList<>();
                pieces.add(full);
                for (int ni = 0; ni < boxes.size(); ni++) {
                    if (ni == bi) continue;
                    Box other = boxes.get(ni);
                    // Only opaque neighbours hide faces. A transparent box still keeps
                    // its other faces when one side touches an opaque block.
                    if (!other.opaque()) continue;
                    if (otherFacePlane(other, opposite(face)) != plane) continue;
                    Rect cover = faceRect(other, opposite(face));
                    List<Rect> next = new ArrayList<>();
                    for (Rect r : pieces) subtract(r, cover, next);
                    pieces = next;
                    if (pieces.isEmpty()) break;
                }
                if (pieces.isEmpty()) continue;
                for (Rect r : pieces) {
                    emitQuad(out, job, occluders, box, face, plane, r,
                            originX, originY, originZ, isTransparent);
                    faces++;
                }
            }
        }

        long bytes = (long) (opaque.vertices.length + transparent.vertices.length) * Float.BYTES
                + (long) (opaque.indices.length + transparent.indices.length) * Integer.BYTES;
        return new ChunkMesh(job.cx, job.cy, job.cz, job.generation, job.lighting,
                job.blocks, opaque.finish(), transparent.finish(), bytes, job.buildMs, faces);
    }

    private static int opposite(int face) { return face ^ 1; }

    private static int facePlane(Box b, int face) {
        return switch (face) {
            case 0 -> b.x1;
            case 1 -> b.x0;
            case 2 -> b.y1;
            case 3 -> b.y0;
            case 4 -> b.z1;
            default -> b.z0;
        };
    }

    private static int otherFacePlane(Box b, int face) { return facePlane(b, face); }

    private static Rect faceRect(Box b, int face) {
        return switch (face) {
            case 0, 1 -> new Rect(b.y0, b.z0, b.y1, b.z1);
            case 2, 3 -> new Rect(b.x0, b.z0, b.x1, b.z1);
            default -> new Rect(b.x0, b.y0, b.x1, b.y1);
        };
    }

    private static void subtract(Rect r, Rect cut, List<Rect> out) {
        int iu0 = Math.max(r.u0, cut.u0), iu1 = Math.min(r.u1, cut.u1);
        int iv0 = Math.max(r.v0, cut.v0), iv1 = Math.min(r.v1, cut.v1);
        if (iu0 >= iu1 || iv0 >= iv1) { out.add(r); return; }
        if (r.u0 < iu0) out.add(new Rect(r.u0, r.v0, iu0, r.v1));
        if (iu1 < r.u1) out.add(new Rect(iu1, r.v0, r.u1, r.v1));
        if (r.v0 < iv0) out.add(new Rect(iu0, r.v0, iu1, iv0));
        if (iv1 < r.v1) out.add(new Rect(iu0, iv1, iu1, r.v1));
    }

    private void emitQuad(Builder out, ChunkMesh job, List<Box> boxes, Box box, int face, int plane, Rect r,
                          int ox, int oy, int oz, boolean transparent) {
        float[] pos = new float[12];
        float[] uv = new float[8];
        float scale = Grid.UNIT_PER_VOXEL;
        int boxU0, boxU1, boxV0, boxV1;
        switch (face) {
            case 0, 1 -> { boxU0 = box.y0; boxU1 = box.y1; boxV0 = box.z0; boxV1 = box.z1; }
            case 2, 3 -> { boxU0 = box.x0; boxU1 = box.x1; boxV0 = box.z0; boxV1 = box.z1; }
            default -> { boxU0 = box.x0; boxU1 = box.x1; boxV0 = box.y0; boxV1 = box.y1; }
        }
        float invU = 1f / Math.max(1, boxU1 - boxU0);
        float invV = 1f / Math.max(1, boxV1 - boxV0);
        int[][] corners = {{r.u0, r.v0}, {r.u1, r.v0}, {r.u1, r.v1}, {r.u0, r.v1}};
        for (int i = 0; i < 4; i++) {
            int u = corners[i][0], v = corners[i][1];
            switch (face) {
                case 0, 1 -> { pos[i*3] = (plane - ox) * scale; pos[i*3+1] = (u - oy) * scale; pos[i*3+2] = (v - oz) * scale; }
                case 2, 3 -> { pos[i*3] = (u - ox) * scale; pos[i*3+1] = (plane - oy) * scale; pos[i*3+2] = (v - oz) * scale; }
                default -> { pos[i*3] = (u - ox) * scale; pos[i*3+1] = (v - oy) * scale; pos[i*3+2] = (plane - oz) * scale; }
            }
            if (box.type.uvMode() == BlockType.UvMode.WORLD || box.type.uvMode() == BlockType.UvMode.TILE) {
                float s = box.type.textureScale() * (box.type.uvMode() == BlockType.UvMode.WORLD ? 1f : 1f);
                uv[i*2] = u * scale * s;
                uv[i*2+1] = v * scale * s;
            } else {
                uv[i*2] = (u - boxU0) * invU;
                uv[i*2+1] = (v - boxV0) * invV;
            }
        }
        float[] n = switch (face) {
            case 0 -> new float[]{1,0,0};
            case 1 -> new float[]{-1,0,0};
            case 2 -> new float[]{0,1,0};
            case 3 -> new float[]{0,-1,0};
            case 4 -> new float[]{0,0,1};
            default -> new float[]{0,0,-1};
        };
        float[] light = new float[4];
        float[] cr = new float[4], cg = new float[4], cb = new float[4];
        onestep.math.Color tint = box.type.tint();
        boolean ao = job.lighting != World.LightingMode.FLAT;
        boolean propagated = job.lighting == World.LightingMode.PROPAGATED;
        float blockLum = job.blockColorR * 0.30f + job.blockColorG * 0.59f + job.blockColorB * 0.11f;
        for (int i = 0; i < 4; i++) {
            int u = corners[i][0], v = corners[i][1];
            float factor = ao ? ambient(face, plane, u, v, r, boxes) : 1f;
            float value = 1f;
            cr[i] = tint.r; cg[i] = tint.g; cb[i] = tint.b;
            if (propagated && job.lightSky != null) {
                int vx = face <= 1 ? plane : u;
                int vy = face <= 1 ? u : (face <= 3 ? plane : v);
                int vz = face <= 1 ? v : (face <= 3 ? v : plane);
                int li = haloIndex(job, vx, vy, vz);
                float sky = (job.lightSky[li] & 0xFF) / 15f;
                float block = (job.lightBlock[li] & 0xFF) / 15f;
                float skyL = Mathf.clamp((float) Math.pow(sky, job.lightCurve) * job.skyStrength, 0f, 1f);
                float blockL = Mathf.clamp((float) Math.pow(block, job.lightCurve), 0f, 1f);
                float blockContribution = blockL * blockLum;
                value = Math.max(skyL, blockContribution);
                float mix = blockContribution > skyL ? blockContribution : 0f;
                cr[i] = tint.r * (1f + (job.blockColorR - 1f) * mix);
                cg[i] = tint.g * (1f + (job.blockColorG - 1f) * mix);
                cb[i] = tint.b * (1f + (job.blockColorB - 1f) * mix);
            }
            light[i] = Mathf.clamp(factor * value, 0f, 1f);
        }
        // BlockState.face(int) returns the mapped block face (identity by default).
        int sourceFace = box.state == null ? face : box.state.face(face);
        Texture tex = box.type.face(sourceFace);
        int layer = TEXTURES.register(tex);
        int material = TEXTURES.material(box.type);
        int flags = (TEXTURES.isNearest(layer) ? 1 : 0)
                | (TEXTURES.isSrgb(layer) ? 2 : 0)
                | (box.state != null && box.state.hasFaceRemap() ? 4 : 0);
        boolean flip = face == 1 || face == 2 || face == 5;
        // Per-corner light travels in vertex alpha; FLAT writes exactly 1.0 as before.
        out.quad(pos, n[0], n[1], n[2], uv, cr, cg, cb, light,
                flip, tex, transparent || box.type.transparent(), layer, material,
                flags, sourceFace);
    }

    private static List<Box> boxesOf(PlacedBlock[] source) {
        List<Box> boxes = new ArrayList<>(source.length * 2);
        for (int i = 0; i < source.length; i++) {
            PlacedBlock b = source[i];
            VoxelBox[] shape = b.type.shapeBoxes(b.rotation());
            for (int j = 0; j < shape.length; j++) {
                VoxelBox s = shape[j];
                Box box = new Box();
                box.x0 = b.vx + s.x; box.y0 = b.vy + s.y; box.z0 = b.vz + s.z;
                box.x1 = box.x0 + s.sx; box.y1 = box.y0 + s.sy; box.z1 = box.z0 + s.sz;
                box.type = b.type;
                box.state = b.state;
                box.variant = b.variant();
                boxes.add(box);
            }
        }
        return boxes;
    }

    private static int haloIndex(ChunkMesh job, int vx, int vy, int vz) {
        int n = ChunkMesh.HALO_CELLS;
        int x = Math.max(0, Math.min(n - 1, Math.floorDiv(vx, Grid.VOXELS_PER_UNIT)
                - job.cx * Grid.CHUNK_UNITS + 1));
        int y = Math.max(0, Math.min(n - 1, Math.floorDiv(vy, Grid.VOXELS_PER_UNIT)
                - job.cy * Grid.CHUNK_UNITS + 1));
        int z = Math.max(0, Math.min(n - 1, Math.floorDiv(vz, Grid.VOXELS_PER_UNIT)
                - job.cz * Grid.CHUNK_UNITS + 1));
        return (y * n + z) * n + x;
    }

    private float ambient(int face, int plane, int u, int v, Rect r, List<Box> boxes) {
        int su = u == r.u0 ? -1 : 1;
        int sv = v == r.v0 ? -1 : 1;
        int outPlane = plane + ((face & 1) == 0 ? 1 : -1);
        boolean s1, s2, c;
        switch (face) {
            case 0, 1 -> {
                s1 = occupied(boxes, outPlane, u + su, v);
                s2 = occupied(boxes, outPlane, u, v + sv);
                c = occupied(boxes, outPlane, u + su, v + sv);
            }
            case 2, 3 -> {
                s1 = occupied(boxes, u + su, outPlane, v);
                s2 = occupied(boxes, u, outPlane, v + sv);
                c = occupied(boxes, u + su, outPlane, v + sv);
            }
            default -> {
                s1 = occupied(boxes, u + su, v, outPlane);
                s2 = occupied(boxes, u, v + sv, outPlane);
                c = occupied(boxes, u + su, v + sv, outPlane);
            }
        }
        int level = (s1 && s2) ? 0 : 3 - ((s1?1:0) + (s2?1:0) + (c?1:0));
        return 0.55f + level * 0.15f;
    }

    private static boolean occupied(List<Box> boxes, int x, int y, int z) {
        for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).contains(x, y, z)) return true;
        return false;
    }
}

package onestep.io;

import onestep.core.GameException;
import onestep.gfx.Camera;
import onestep.gfx.Mesh;
import onestep.gfx.MeshBuilder;
import onestep.internal.world.ChunkMesh;
import onestep.internal.world.ChunkMesher;
import onestep.math.Aabb;
import onestep.math.Vec3;
import onestep.world.BlockType;
import onestep.world.Grid;
import onestep.world.PlacedBlock;
import onestep.world.Structure;
import onestep.world.World;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;

/**
 * World-region export/import helpers.
 *
 * <p><b>No game content:</b> import helpers only use {@link BlockType} values already supplied
 * by the caller (or already present on a {@link PlacedBlock}); they never create or register
 * block types. Types must exist before the first {@link World} is constructed because that
 * freezes the registry. The only names interpreted as "empty" are format air/void markers
 * ({@code air}, {@code cave_air}, {@code void_air}, {@code structure_void}), which is a format
 * rule, not a default palette.</p>
 *
 * <p>Mesh export uses the real {@link ChunkMesher#buildNow(ChunkMesh)} pipeline on a worker
 * thread with a headless lighting context. It writes OBJ, binary STL or ASCII PLY from the
 * resulting triangles. glTF world export is NOT DONE (use {@link ModelIO#exportGltf}).</p>
 */
public final class WorldIO {
    private static final ChunkMesher HEADLESS_MESHER = new ChunkMesher(null);
    private static final ChunkMesh.Data EMPTY_DATA =
            new ChunkMesh.Data(new float[0], new int[0], new ChunkMesh.Part[0]);

    private WorldIO() { }

    /** Triangle file formats produced by {@link #exportMesh(Aabb, Path, MeshFormat, Map)}. */
    public enum MeshFormat {
        OBJ, STL, PLY;

        public static MeshFormat parse(String raw) {
            if (raw == null) throw new GameException("WorldIO: null mesh format");
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        }
    }

    /** Registers world exporters/loaders with the central {@link IO} registry. */
    public static void registerIO() {
        // World import/export needs a World instance, voxel bounds and a format; those requests
        // are intentionally served by the explicit helpers rather than the generic byte registry.
    }

    /** Options for mesh export; null means defaults (4x4 voxel blocks, no bounds shift). */
    public static final class MeshOptions {
        /** Voxels per meshing cell; must divide the native 1024-voxel chunk size. Faces
         *  between separate cells are not culled across jobs, so larger cells cost more per
         *  mesher call but produce fewer internal seam faces. */
        public int cellVoxels = Grid.VOXELS_PER_UNIT / 4;
        /** Kept for compatibility: the mesher already emits flat per-face normals. */
        public boolean flatNormals;
        /** Include the mesher's per-vertex colour attribute in formats that support it. */
        public boolean colors = true;
        /** Include the mesher's UV attribute. */
        public boolean uvs = true;
        /** Number of worker threads for headless meshing; 0 uses the common pool. */
        public int workerThreads = 1;

        public MeshOptions cellVoxels(int value) { cellVoxels = value; return this; }
        public MeshOptions flatNormals(boolean value) { flatNormals = value; return this; }
        public MeshOptions colors(boolean value) { colors = value; return this; }
        public MeshOptions uvs(boolean value) { uvs = value; return this; }
        public MeshOptions workerThreads(int value) { workerThreads = Math.max(0, value); return this; }
    }

    // ------------------------------------------------------------- mesh output

    /** Exports a world voxel region as a triangle mesh using the real headless chunk mesher. */
    public static void exportMesh(Aabb voxelBounds, Path path, MeshFormat format) {
        exportMesh(voxelBounds, path, format, null);
    }

    /** @see #exportMesh(Aabb, Path, MeshFormat) */
    public static void exportMesh(Aabb voxelBounds, String path, MeshFormat format) {
        exportMesh(voxelBounds, Path.of(path), format, null);
    }

    /** Exports a world voxel region using {@code options}. */
    public static void exportMesh(Aabb voxelBounds, Path path, MeshFormat format, MeshOptions options) {
        exportMesh(voxelBounds, World.current(), path, format, options);
    }

    /** Exports a region of an explicit world (useful in headless tests/tools). */
    public static void exportMesh(Aabb voxelBounds, World world, Path path, MeshFormat format, MeshOptions options) {
        if (world == null) throw new GameException("WorldIO: no current World for mesh export");
        if (path == null) throw new GameException("WorldIO: null mesh export path");
        if (format == null) throw new GameException("WorldIO: null mesh format");
        MeshOptions opt = options == null ? new MeshOptions() : options;
        Aabb v = Voxel.bounds(voxelBounds, path.toString());
        Mesh mesh = buildMeshInternal(v, world, opt, path.toString());
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            try (OutputStream out = new java.io.BufferedOutputStream(Files.newOutputStream(path))) {
                writeMesh(mesh, out, format, path.toString(), opt);
            }
            writeCameraSidecar(path);
        } catch (IOException e) {
            throw new GameException(path + ": cannot write world mesh: " + e.getMessage(), e);
        }
    }

    /** Builds a world-region mesh in memory using the headless {@link ChunkMesher}. */
    public static Mesh buildMesh(Aabb voxelBounds, World world, MeshOptions options, String label) {
        if (world == null) throw new GameException("WorldIO: null world");
        Aabb v = Voxel.bounds(voxelBounds, label == null ? "world" : label);
        MeshOptions opt = options == null ? new MeshOptions() : options;
        return buildMeshInternal(v, world, opt, label == null ? "world" : label);
    }

    private static Mesh buildMeshInternal(Aabb box, World world, MeshOptions opt, String file) {
        if (opt.cellVoxels <= 0 || opt.cellVoxels > Grid.CHUNK_VOXELS
                || Grid.CHUNK_VOXELS % opt.cellVoxels != 0) {
            throw new GameException(file + ": invalid mesh cellVoxels " + opt.cellVoxels
                    + " (must divide " + Grid.CHUNK_VOXELS + ")");
        }
        int cs = opt.cellVoxels;
        int minX = Voxel.floorDiv((int) box.minX, cs), minY = Voxel.floorDiv((int) box.minY, cs);
        int minZ = Voxel.floorDiv((int) box.minZ, cs);
        int maxX = Voxel.floorDiv((int) Math.ceil(box.maxX) - 1, cs);
        int maxY = Voxel.floorDiv((int) Math.ceil(box.maxY) - 1, cs);
        int maxZ = Voxel.floorDiv((int) Math.ceil(box.maxZ) - 1, cs);
        long cells = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        if (cells > IoLimits.maxElements) {
            throw new GameException(file + ": mesh cell count " + cells + " exceeds limit");
        }

        // Snapshot only blocks overlapping the region; the mesher consumes immutable data.
        List<PlacedBlock> region = new ArrayList<>();
        try {
            world.forEachBlock(b -> {
                if (b == null || b.type == BlockType.AIR) return;
                if (b.maxVx() <= box.minX || b.vx >= box.maxX || b.maxVy() <= box.minY || b.vy >= box.maxY
                        || b.maxVz() <= box.minZ || b.vz >= box.maxZ) return;
                PlacedBlock copy = new PlacedBlock();
                copy.copyFrom(b);
                // Clip to the requested region so boundary faces and vertices stay inside it.
                int x0 = Math.max(copy.vx, (int) box.minX), x1 = Math.min(copy.vx + copy.sx, (int) box.maxX);
                int y0 = Math.max(copy.vy, (int) box.minY), y1 = Math.min(copy.vy + copy.sy, (int) box.maxY);
                int z0 = Math.max(copy.vz, (int) box.minZ), z1 = Math.min(copy.vz + copy.sz, (int) box.maxZ);
                if (x1 <= x0 || y1 <= y0 || z1 <= z0) return;
                copy.vx = x0; copy.vy = y0; copy.vz = z0;
                copy.sx = x1 - x0; copy.sy = y1 - y0; copy.sz = z1 - z0;
                region.add(copy);
            });
        } catch (RuntimeException e) {
            throw new GameException(file + ": cannot read world blocks: " + e.getMessage(), e);
        }
        if (region.size() > IoLimits.maxElements) {
            throw new GameException(file + ": too many blocks in region " + region.size());
        }

        MeshAccumulator accumulated = new MeshAccumulator(file);
        ForkJoinPool pool = opt.workerThreads == 1 ? null
                : opt.workerThreads <= 0 ? ForkJoinPool.commonPool()
                : new ForkJoinPool(opt.workerThreads);
        try {
            List<CompletableFuture<Geometry>> jobs = new ArrayList<>();
            for (int cy = minY; cy <= maxY; cy++) {
                for (int cz = minZ; cz <= maxZ; cz++) {
                    for (int cx = minX; cx <= maxX; cx++) {
                        final int fx = cx, fy = cy, fz = cz;
                        if (pool == null) {
                            accumulated.add(meshCell(region, cs, fx, fy, fz, box, opt, file));
                        } else {
                            jobs.add(CompletableFuture.supplyAsync(
                                    () -> meshCell(region, cs, fx, fy, fz, box, opt, file), pool));
                        }
                    }
                }
            }
            // Futures are joined in submission order so output is deterministic.
            for (CompletableFuture<Geometry> job : jobs) {
                try { accumulated.add(job.get()); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new GameException(file + ": mesh export interrupted");
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof GameException ge) throw ge;
                    throw new GameException(file + ": mesh worker failed: " + cause, cause);
                }
            }
        } finally {
            if (pool != null && opt.workerThreads > 0) pool.shutdown();
        }
        return accumulated.finish();
    }

    /** Generates one mesher cell and returns its packed triangles. */
    private static Geometry meshCell(List<PlacedBlock> region, int cs, int cx, int cy, int cz,
                                     Aabb box, MeshOptions opt, String file) {
        int cellVx = cx * cs, cellVy = cy * cs, cellVz = cz * cs;
        int chunkX = Voxel.floorDiv(cellVx, Grid.CHUNK_VOXELS);
        int chunkY = Voxel.floorDiv(cellVy, Grid.CHUNK_VOXELS);
        int chunkZ = Voxel.floorDiv(cellVz, Grid.CHUNK_VOXELS);
        int originVx = chunkX * Grid.CHUNK_VOXELS;
        int originVy = chunkY * Grid.CHUNK_VOXELS;
        int originVz = chunkZ * Grid.CHUNK_VOXELS;
        int localCellX = cellVx - originVx, localCellY = cellVy - originVy, localCellZ = cellVz - originVz;

        List<PlacedBlock> inside = new ArrayList<>();
        for (PlacedBlock b : region) {
            if (b.maxVx() <= cellVx || b.vx >= cellVx + cs || b.maxVy() <= cellVy || b.vy >= cellVy + cs
                    || b.maxVz() <= cellVz || b.vz >= cellVz + cs) continue;
            PlacedBlock copy = new PlacedBlock();
            copy.copyFrom(b);
            copy.vx -= originVx; copy.vy -= originVy; copy.vz -= originVz;
            int x0 = Math.max(copy.vx, localCellX), x1 = Math.min(copy.vx + copy.sx, localCellX + cs);
            int y0 = Math.max(copy.vy, localCellY), y1 = Math.min(copy.vy + copy.sy, localCellY + cs);
            int z0 = Math.max(copy.vz, localCellZ), z1 = Math.min(copy.vz + copy.sz, localCellZ + cs);
            if (x1 <= x0 || y1 <= y0 || z1 <= z0) continue;
            copy.vx = x0; copy.vy = y0; copy.vz = z0;
            copy.sx = x1 - x0; copy.sy = y1 - y0; copy.sz = z1 - z0;
            inside.add(copy);
        }
        PlacedBlock[] blocks = inside.toArray(PlacedBlock[]::new);
        ChunkMesh job = new ChunkMesh(chunkX, chunkY, chunkZ, 0L, World.LightingMode.FLAT,
                blocks, EMPTY_DATA, EMPTY_DATA, 0L, 0.0, 0);
        ChunkMesh built;
        synchronized (HEADLESS_MESHER) {
            try { built = HEADLESS_MESHER.buildNow(job); }
            catch (RuntimeException e) {
                throw new GameException(file + ": mesher failed at cell "
                        + cx + "," + cy + "," + cz + ": " + e.getMessage(), e);
            }
        }
        return Geometry.merge(partGeometry(built.opaque, originVx, originVy, originVz, box, opt, file),
                partGeometry(built.transparent, originVx, originVy, originVz, box, opt, file));
    }

    /** Converts one mesher phase to packed 12-float vertices, clipping triangles to the bounds. */
    private static Geometry partGeometry(ChunkMesh.Data part, int originX, int originY, int originZ,
                                         Aabb box, MeshOptions opt, String file) {
        if (part == null || part.vertices == null || part.indices == null) return Geometry.EMPTY;
        int floats = ChunkMesh.VERTEX_FLOATS;
        if (part.vertices.length % floats != 0) {
            throw new GameException(file + ": mesher returned malformed vertex buffer");
        }
        int vc = part.vertices.length / floats;
        if ((long) vc * Mesh.VERTEX_FLOATS > IoLimits.maxElements) {
            throw new GameException(file + ": world mesh vertex limit exceeded");
        }
        float minX = box.minX * Grid.UNIT_PER_VOXEL, minY = box.minY * Grid.UNIT_PER_VOXEL;
        float minZ = box.minZ * Grid.UNIT_PER_VOXEL, maxX = box.maxX * Grid.UNIT_PER_VOXEL;
        float maxY = box.maxY * Grid.UNIT_PER_VOXEL, maxZ = box.maxZ * Grid.UNIT_PER_VOXEL;
        float[] remapped = new float[(long) vc * Mesh.VERTEX_FLOATS > Integer.MAX_VALUE
                ? Integer.MAX_VALUE : vc * Mesh.VERTEX_FLOATS];
        int[] remap = new int[vc];
        java.util.Arrays.fill(remap, -1);
        int next = 0;
        for (int i = 0; i < vc; i++) {
            int o = i * floats;
            float x = part.vertices[o] + originX * Grid.UNIT_PER_VOXEL;
            float y = part.vertices[o + 1] + originY * Grid.UNIT_PER_VOXEL;
            float z = part.vertices[o + 2] + originZ * Grid.UNIT_PER_VOXEL;
            if (x < minX || x > maxX || y < minY || y > maxY || z < minZ || z > maxZ) continue;
            int d = next * Mesh.VERTEX_FLOATS;
            if (d + Mesh.VERTEX_FLOATS > remapped.length) {
                throw new GameException(file + ": world mesh vertex limit exceeded");
            }
            remapped[d] = x; remapped[d + 1] = y; remapped[d + 2] = z;
            remapped[d + 3] = part.vertices[o + 3];
            remapped[d + 4] = part.vertices[o + 4];
            remapped[d + 5] = part.vertices[o + 5];
            remapped[d + 6] = opt.uvs ? part.vertices[o + 6] : 0f;
            remapped[d + 7] = opt.uvs ? part.vertices[o + 7] : 0f;
            remapped[d + 8] = opt.colors ? part.vertices[o + 8] : 1f;
            remapped[d + 9] = opt.colors ? part.vertices[o + 9] : 1f;
            remapped[d + 10] = opt.colors ? part.vertices[o + 10] : 1f;
            remapped[d + 11] = opt.colors ? part.vertices[o + 11] : 1f;
            remap[i] = next++;
        }
        int[] indices = new int[Math.max(0, part.indices.length / 3) * 3];
        int used = 0;
        for (int i = 0; i + 2 < part.indices.length; i += 3) {
            int a = part.indices[i], b = part.indices[i + 1], c = part.indices[i + 2];
            if (a < 0 || b < 0 || c < 0 || a >= vc || b >= vc || c >= vc) {
                throw new GameException(file + ": mesher returned bad triangle index");
            }
            int ai = remap[a], bi = remap[b], ci = remap[c];
            if (ai < 0 || bi < 0 || ci < 0 || ai == bi || bi == ci || ai == ci) continue;
            indices[used++] = ai;
            indices[used++] = bi;
            indices[used++] = ci;
        }
        return new Geometry(java.util.Arrays.copyOf(remapped, next * Mesh.VERTEX_FLOATS),
                java.util.Arrays.copyOf(indices, used));
    }

    private static void writeMesh(Mesh mesh, OutputStream out, MeshFormat format, String file, MeshOptions opt)
            throws IOException {
        int vc = mesh.vertexCount();
        int ic = mesh.indexCount();
        float[] v = mesh.vertices();
        int[] idx = mesh.indices();
        switch (format) {
            case OBJ -> {
                BufferedWriter w = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
                w.write("# onestep world mesh\n");
                for (int i = 0; i < vc; i++) {
                    int o = i * Mesh.VERTEX_FLOATS;
                    w.write("v " + num(v[o]) + " " + num(v[o + 1]) + " " + num(v[o + 2]) + "\n");
                }
                for (int i = 0; i < vc; i++) {
                    int o = i * Mesh.VERTEX_FLOATS + 6;
                    w.write("vt " + num(v[o]) + " " + num(v[o + 1]) + "\n");
                }
                for (int i = 0; i < vc; i++) {
                    int o = i * Mesh.VERTEX_FLOATS + 3;
                    w.write("vn " + num(v[o]) + " " + num(v[o + 1]) + " " + num(v[o + 2]) + "\n");
                }
                int used = ic > 0 ? ic : vc;
                for (int i = 0; i + 2 < used; i += 3) {
                    int a = ic > 0 ? idx[i] : i, b = ic > 0 ? idx[i + 1] : i + 1, c = ic > 0 ? idx[i + 2] : i + 2;
                    if (!valid(a, vc, file) || !valid(b, vc, file) || !valid(c, vc, file)) continue;
                    w.write("f " + (a + 1) + "/" + (a + 1) + "/" + (a + 1)
                            + " " + (b + 1) + "/" + (b + 1) + "/" + (b + 1)
                            + " " + (c + 1) + "/" + (c + 1) + "/" + (c + 1) + "\n");
                }
                w.flush();
            }
            case STL -> {
                int tris = Math.max(0, (ic > 0 ? ic : vc) / 3);
                IoLimits.checkBytes(84L + 50L * tris, file);
                byte[] header = new byte[80];
                byte[] tag = "onestep world".getBytes(StandardCharsets.US_ASCII);
                System.arraycopy(tag, 0, header, 0, tag.length);
                out.write(header);
                ByteWriter bw = ByteWriter.create();
                bw.writeInt(tris);
                int used = ic > 0 ? ic : vc;
                for (int t = 0; t < tris; t++) {
                    int i = t * 3;
                    int a = ic > 0 ? idx[i] : i, b = ic > 0 ? idx[i + 1] : i + 1, c = ic > 0 ? idx[i + 2] : i + 2;
                    if (!valid(a, vc, file) || !valid(b, vc, file) || !valid(c, vc, file)) continue;
                    int oa = a * Mesh.VERTEX_FLOATS, ob = b * Mesh.VERTEX_FLOATS, oc = c * Mesh.VERTEX_FLOATS;
                    float ax = v[oa], ay = v[oa + 1], az = v[oa + 2];
                    float ux = v[ob] - ax, uy = v[ob + 1] - ay, uz = v[ob + 2] - az;
                    float wx = v[oc] - ax, wy = v[oc + 1] - ay, wz = v[oc + 2] - az;
                    float nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nz = ux * wy - uy * wx;
                    float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                    if (!(len > 1e-12f)) { nx = 0f; ny = 1f; nz = 0f; len = 1f; }
                    bw.writeFloat(nx / len).writeFloat(ny / len).writeFloat(nz / len);
                    bw.writeFloat(ax).writeFloat(ay).writeFloat(az);
                    bw.writeFloat(v[ob]).writeFloat(v[ob + 1]).writeFloat(v[ob + 2]);
                    bw.writeFloat(v[oc]).writeFloat(v[oc + 1]).writeFloat(v[oc + 2]);
                    bw.writeShort(0);
                    out.write(bw.toBytes());
                    bw = ByteWriter.create();
                }
            }
            case PLY -> {
                int tris = Math.max(0, (ic > 0 ? ic : vc) / 3);
                IoLimits.checkBytes(320L * vc + 48L * tris, file);
                BufferedWriter w = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
                w.write("ply\nformat ascii 1.0\ncomment onestep world mesh\n");
                w.write("element vertex " + vc + "\n");
                w.write("property float x\nproperty float y\nproperty float z\n");
                w.write("property float nx\nproperty float ny\nproperty float nz\n");
                w.write("property float u\nproperty float v\n");
                w.write("property uchar red\nproperty uchar green\nproperty uchar blue\nproperty uchar alpha\n");
                w.write("element face " + tris + "\nproperty list uchar int vertex_indices\nend_header\n");
                for (int i = 0; i < vc; i++) {
                    int o = i * Mesh.VERTEX_FLOATS;
                    w.write(num(v[o]) + " " + num(v[o + 1]) + " " + num(v[o + 2]) + " "
                            + num(v[o + 3]) + " " + num(v[o + 4]) + " " + num(v[o + 5]) + " "
                            + num(v[o + 6]) + " " + num(v[o + 7]) + " "
                            + byteOf(v[o + 8]) + " " + byteOf(v[o + 9]) + " " + byteOf(v[o + 10])
                            + " " + byteOf(v[o + 11]) + "\n");
                }
                int used = ic > 0 ? ic : vc;
                for (int t = 0; t < tris; t++) {
                    int i = t * 3;
                    int a = ic > 0 ? idx[i] : i, b = ic > 0 ? idx[i + 1] : i + 1, c = ic > 0 ? idx[i + 2] : i + 2;
                    if (!valid(a, vc, file) || !valid(b, vc, file) || !valid(c, vc, file)) continue;
                    w.write("3 " + a + " " + b + " " + c + "\n");
                }
                w.flush();
            }
        }
    }

    // ------------------------------------------------------------ height output

    /** Writes a 16-bit-per-cell heightmap (little endian, voxel units; 0xFFFF = no surface). */
    public static void exportHeightmap(Aabb voxelBounds, Path path, int voxelsPerCell) {
        exportHeightmap(voxelBounds, World.current(), path, voxelsPerCell);
    }

    /** @see #exportHeightmap(Aabb, Path, int) */
    public static void exportHeightmap(Aabb voxelBounds, String path, int voxelsPerCell) {
        exportHeightmap(voxelBounds, Path.of(path), voxelsPerCell);
    }

    /** Writes a 16-bit-per-cell heightmap of an explicit world. */
    public static void exportHeightmap(Aabb voxelBounds, World world, Path path, int voxelsPerCell) {
        if (world == null) throw new GameException("WorldIO: no current World for heightmap export");
        if (path == null) throw new GameException("WorldIO: null heightmap path");
        if (voxelsPerCell <= 0) throw new GameException(path + ": voxelsPerCell must be positive");
        Aabb v = Voxel.bounds(voxelBounds, path.toString());
        int w = (int) Math.ceil((v.maxX - v.minX) / voxelsPerCell);
        int d = (int) Math.ceil((v.maxZ - v.minZ) / voxelsPerCell);
        IoLimits.checkDimension(w, d, path.toString());
        IoLimits.checkBytes(16L + 2L * w * d, path.toString());
        short[] heights = sampleHeights(v, world, voxelsPerCell, path.toString());
        ByteWriter out = ByteWriter.create(16 + 2 * w * d);
        out.writeBytes(new byte[]{'H', 'M', 'A', 'P'}).writeShort(voxelsPerCell);
        out.writeInt(w).writeInt(d);
        for (short height : heights) out.writeShort(height);
        writeBytes(path, out.toBytes(), path.toString());
        writeCameraSidecar(path);
    }

    private static short[] sampleHeights(Aabb v, World world, int cell, String file) {
        int w = (int) Math.ceil((v.maxX - v.minX) / cell);
        int d = (int) Math.ceil((v.maxZ - v.minZ) / cell);
        int[] top = new int[w * d];
        Arrays.fill(top, Integer.MIN_VALUE);
        try {
            world.forEachBlock(b -> {
                if (b == null || b.type == BlockType.AIR) return;
                if (b.maxVx() <= v.minX || b.vx >= v.maxX || b.maxVy() <= v.minY || b.vy >= v.maxY
                        || b.maxVz() <= v.minZ || b.vz >= v.maxZ) return;
                int x = (int) Math.floor((b.vx - v.minX) / (double) cell);
                int z = (int) Math.floor((b.vz - v.minZ) / (double) cell);
                if (x < 0 || z < 0 || x >= w || z >= d) return;
                top[z * w + x] = Math.max(top[z * w + x], b.maxVy());
            });
        } catch (RuntimeException e) {
            throw new GameException(file + ": cannot sample heightmap: " + e.getMessage(), e);
        }
        short[] out = new short[w * d];
        for (int i = 0; i < out.length; i++) {
            out[i] = top[i] == Integer.MIN_VALUE ? (short) 0xFFFF : (short) Math.max(0, Math.min(0xFFFE, top[i]));
        }
        return out;
    }

    /** NOT DONE: PNG heightmaps require an image encoder decision; use the binary HMAP format. */
    public static void exportHeightmap(Aabb voxelBounds, Path path) {
        throw new GameException("WorldIO: PNG heightmap NOT DONE; use exportHeightmap(bounds, path, voxelsPerCell)");
    }

    // -------------------------------------------------------------- slice output

    /** Writes horizontal Y slices as separate binary voxel maps (one byte per cell, 0 = empty). */
    public static void exportSlices(Aabb voxelBounds, Path directory, int voxelsPerCell, int sliceEveryVoxels) {
        exportSlices(voxelBounds, World.current(), directory, voxelsPerCell, sliceEveryVoxels);
    }

    /** @see #exportSlices(Aabb, Path, int, int) */
    public static void exportSlices(Aabb voxelBounds, String directory, int voxelsPerCell, int sliceEveryVoxels) {
        exportSlices(voxelBounds, Path.of(directory), voxelsPerCell, sliceEveryVoxels);
    }

    /** Writes horizontal slices of an explicit world. */
    public static void exportSlices(Aabb voxelBounds, World world, Path directory, int voxelsPerCell, int sliceEveryVoxels) {
        if (world == null) throw new GameException("WorldIO: no current World for slice export");
        if (directory == null) throw new GameException("WorldIO: null slice directory");
        if (voxelsPerCell <= 0 || sliceEveryVoxels <= 0) {
            throw new GameException(directory + ": slice steps must be positive");
        }
        Aabb v = Voxel.bounds(voxelBounds, directory.toString());
        int w = (int) Math.ceil((v.maxX - v.minX) / voxelsPerCell);
        int d = (int) Math.ceil((v.maxZ - v.minZ) / voxelsPerCell);
        IoLimits.checkDimension(w, d, directory.toString());
        IoLimits.checkBytes(16L + w * d, directory.toString());
        try { Files.createDirectories(directory); }
        catch (IOException e) { throw new GameException(directory + ": cannot create slice directory: " + e.getMessage(), e); }

        int slices = (int) Math.ceil((v.maxY - v.minY) / (double) sliceEveryVoxels);
        if (slices > IoLimits.maxElements) throw new GameException(directory + ": too many slices " + slices);
        for (int s = 0; s < slices; s++) {
            float sliceY = v.minY + s * sliceEveryVoxels;
            byte[] cells = new byte[w * d];
            try {
                world.forEachBlock(b -> {
                    if (b == null || b.type == BlockType.AIR) return;
                    if (sliceY < b.vy || sliceY >= b.maxVy()) return;
                    int x = (int) Math.floor((b.vx - v.minX) / (double) voxelsPerCell);
                    int z = (int) Math.floor((b.vz - v.minZ) / (double) voxelsPerCell);
                    if (x >= 0 && z >= 0 && x < w && z < d) cells[z * w + x] = 1;
                });
            } catch (RuntimeException e) {
                throw new GameException(directory + ": cannot sample slice " + s + ": " + e.getMessage(), e);
            }
            ByteWriter out = ByteWriter.create(16 + cells.length);
            out.writeBytes(new byte[]{'S', 'L', 'C', 'E'}).writeInt(s).writeInt(w).writeInt(d).writeBytes(cells);
            writeBytes(directory.resolve(String.format(Locale.ROOT, "slice_%04d.bin", s)), out.toBytes(), directory.toString());
        }
        writeCameraState(directory.resolve("camera.json"));
    }

    // ------------------------------------------------------------ minimap output

    /** Writes a top-down PNG minimap using caller-supplied RGB colours per BlockType. */
    public static void exportMinimap(Aabb voxelBounds, Path path, int voxelsPerCell, Map<BlockType, Integer> colors) {
        exportMinimap(voxelBounds, World.current(), path, voxelsPerCell, colors);
    }

    /** @see #exportMinimap(Aabb, Path, int, Map) */
    public static void exportMinimap(Aabb voxelBounds, String path, int voxelsPerCell, Map<BlockType, Integer> colors) {
        exportMinimap(voxelBounds, Path.of(path), voxelsPerCell, colors);
    }

    /** Writes a top-down PNG minimap of an explicit world; unmapped blocks use {@code 0x202020}. */
    public static void exportMinimap(Aabb voxelBounds, World world, Path path, int voxelsPerCell,
                                     Map<BlockType, Integer> colors) {
        if (world == null) throw new GameException("WorldIO: no current World for minimap export");
        if (path == null) throw new GameException("WorldIO: null minimap path");
        if (voxelsPerCell <= 0) throw new GameException(path + ": voxelsPerCell must be positive");
        Map<BlockType, Integer> palette = colors == null ? Map.of() : colors;
        Aabb v = Voxel.bounds(voxelBounds, path.toString());
        int w = (int) Math.ceil((v.maxX - v.minX) / voxelsPerCell);
        int h = (int) Math.ceil((v.maxZ - v.minZ) / voxelsPerCell);
        IoLimits.checkDimension(w, h, path.toString());
        IoLimits.checkBytes(4L * w * h, path.toString());
        int[] topColor = new int[w * h];
        int[] topY = new int[w * h];
        Arrays.fill(topY, Integer.MIN_VALUE);
        try {
            world.forEachBlock(b -> {
                if (b == null || b.type == BlockType.AIR) return;
                if (b.maxVx() <= v.minX || b.vx >= v.maxX || b.maxVy() <= v.minY || b.vy >= v.maxY
                        || b.maxVz() <= v.minZ || b.vz >= v.maxZ) return;
                int x = (int) Math.floor((b.vx - v.minX) / (double) voxelsPerCell);
                int z = (int) Math.floor((b.vz - v.minZ) / (double) voxelsPerCell);
                if (x < 0 || z < 0 || x >= w || z >= h) return;
                int i = z * w + x;
                if (b.maxVy() <= topY[i]) return;
                topY[i] = b.maxVy();
                topColor[i] = palette.getOrDefault(b.type, 0x202020);
            });
        } catch (RuntimeException e) {
            throw new GameException(path + ": cannot sample minimap: " + e.getMessage(), e);
        }
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int i = 0; i < topColor.length; i++) image.setRGB(i % w, i / w, topColor[i] | 0xFF000000);
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            if (!ImageIO.write(image, "png", path.toFile())) {
                throw new GameException(path + ": no PNG writer available");
            }
        } catch (GameException e) {
            throw e;
        } catch (IOException e) {
            throw new GameException(path + ": cannot write minimap: " + e.getMessage(), e);
        }
        writeCameraSidecar(path);
    }

    // --------------------------------------------------------------- stats output

    /** Writes plain-text world statistics for a voxel region. */
    public static void exportStats(Aabb voxelBounds, Path path) {
        exportStats(voxelBounds, World.current(), path);
    }

    /** @see #exportStats(Aabb, Path) */
    public static void exportStats(Aabb voxelBounds, String path) { exportStats(voxelBounds, Path.of(path)); }

    /** Writes plain-text world statistics of an explicit world. */
    public static void exportStats(Aabb voxelBounds, World world, Path path) {
        if (world == null) throw new GameException("WorldIO: no current World for stats export");
        if (path == null) throw new GameException("WorldIO: null stats path");
        Aabb v = Voxel.bounds(voxelBounds, path.toString());
        long[] blocks = new long[1], opaque = new long[1], transparent = new long[1], voxels = new long[1];
        Map<String, Integer> byType = new LinkedHashMap<>();
        try {
            world.forEachBlock(b -> {
                if (b == null || b.type == BlockType.AIR) return;
                if (b.maxVx() <= v.minX || b.vx >= v.maxX || b.maxVy() <= v.minY || b.vy >= v.maxY
                        || b.maxVz() <= v.minZ || b.vz >= v.maxZ) return;
                blocks[0]++;
                long volume = (long) Math.max(1, b.sx) * Math.max(1, b.sy) * Math.max(1, b.sz);
                voxels[0] += volume;
                if (b.type.opaque()) opaque[0] += volume; else transparent[0] += volume;
                byType.merge(b.type.name, 1, Integer::sum);
            });
        } catch (RuntimeException e) {
            throw new GameException(path + ": cannot compute stats: " + e.getMessage(), e);
        }
        StringBuilder text = new StringBuilder();
        text.append("voxelBounds=").append(v.minX).append(',').append(v.minY).append(',').append(v.minZ)
                .append(" -> ").append(v.maxX).append(',').append(v.maxY).append(',').append(v.maxZ).append('\n');
        text.append("blocks=").append(blocks[0]).append("\nvoxels=").append(voxels[0])
                .append("\nopaqueVoxels=").append(opaque[0]).append("\ntransparentVoxels=")
                .append(transparent[0]).append('\n');
        byType.entrySet().stream().sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .forEach(e -> text.append("block.").append(e.getKey()).append('=').append(e.getValue()).append('\n'));
        writeBytes(path, text.toString().getBytes(StandardCharsets.UTF_8), path.toString());
        writeCameraSidecar(path);
    }

    // ------------------------------------------------------------- height input

    /** Imports the binary HMAP format written by {@link #exportHeightmap}. */
    public static Structure importHeightmap(String path, float scale, BlockType column) {
        return importHeightmap(Path.of(path), scale, column);
    }

    /** @see #importHeightmap(String, float, BlockType) */
    public static Structure importHeightmap(Path path, float scale, BlockType column) {
        if (path == null) throw new GameException("WorldIO: null heightmap path");
        if (column == null || column == BlockType.AIR) {
            throw new GameException(path + ": column BlockType must be a real registered block");
        }
        byte[] bytes = readFile(path);
        if (bytes.length < 16 || bytes[0] != 'H' || bytes[1] != 'M' || bytes[2] != 'A' || bytes[3] != 'P') {
            throw new GameException(path + ": not an onestep binary heightmap");
        }
        ByteReader r = ByteReader.of(bytes, path.toString());
        r.readBytes(4);
        int cell = r.readShort() & 0xFFFF;
        int w = r.readInt(), d = r.readInt();
        if (cell <= 0 || w <= 0 || d <= 0) throw new GameException(path + ": invalid heightmap header");
        IoLimits.checkDimension(w, d, path.toString());
        if (16L + 2L * w * d != bytes.length) throw new GameException(path + ": heightmap length mismatch");
        if (!(scale > 0f) || !Float.isFinite(scale)) throw new GameException(path + ": invalid height scale " + scale);
        long total = 0;
        for (int i = 0; i < w * d; i++) {
            int h = (int) ((r.readShort() & 0xFFFF) * scale);
            if (h > 0) total += h;
            if (total > IoLimits.maxElements) throw new GameException(path + ": heightmap volume exceeds limits");
        }
        Structure out = Structure.create(baseName(path));
        r.seek(16);
        for (int z = 0; z < d; z++) for (int x = 0; x < w; x++) {
            int h = (int) ((r.readShort() & 0xFFFF) * scale);
            for (int y = 0; y < h; y++) out.block(column, x * cell, y, z * cell);
        }
        return out;
    }

    // ------------------------------------------------------------- image input

    /** Imports a directory stack of PNG slices; each distinct ARGB colour maps via {@code palette}. */
    public static Structure importImageStack(String directory, Map<Integer, BlockType> palette) {
        return importImageStack(Path.of(directory), palette);
    }

    /** @see #importImageStack(String, Map) */
    public static Structure importImageStack(Path directory, Map<Integer, BlockType> palette) {
        if (directory == null) throw new GameException("WorldIO: null image-stack directory");
        if (palette == null) throw new GameException(directory + ": null image palette; no default is supplied");
        Path[] files;
        try (var stream = Files.list(directory)) {
            files = stream.filter(p -> {
                String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                return n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".bmp");
            }).sorted().toArray(Path[]::new);
        } catch (IOException e) {
            throw new GameException(directory + ": cannot list image stack: " + e.getMessage(), e);
        }
        if (files.length == 0) throw new GameException(directory + ": no images found");
        Structure out = Structure.create(baseName(directory));
        int tw = -1, th = -1;
        for (int layer = 0; layer < files.length; layer++) {
            BufferedImage image;
            try { image = ImageIO.read(files[layer].toFile()); }
            catch (IOException e) {
                throw new GameException(files[layer] + ": cannot read image: " + e.getMessage(), e);
            }
            if (image == null) throw new GameException(files[layer] + ": unsupported image format");
            if (tw < 0) { tw = image.getWidth(); th = image.getHeight(); IoLimits.checkDimension(tw, th, directory.toString()); }
            if (image.getWidth() != tw || image.getHeight() != th) {
                throw new GameException(files[layer] + ": image size differs from first layer");
            }
            for (int y = 0; y < th; y++) for (int x = 0; x < tw; x++) {
                int argb = image.getRGB(x, th - 1 - y) & 0xFFFFFF;
                BlockType type = palette.get(argb);
                if (type == null) throw new GameException(files[layer] + ": no palette entry for colour #" + Integer.toHexString(argb));
                if (type != BlockType.AIR) out.block(type, x, layer, y);
            }
        }
        return out;
    }

    // --------------------------------------------------------------- mesh input

    /** NOT DONE: reconstructing blocks from arbitrary triangles needs a caller voxelization policy. */
    public static Structure importMesh(String path, int resolution, BlockType filled) {
        throw new GameException("WorldIO: importMesh NOT DONE for " + path
                + " (supply a voxelization policy; no placeholder blocks are created)");
    }

    // ------------------------------------------------------------------ helpers

    /** Immutable packed triangle buffer produced by one worker. */
    private static final class Geometry {
        static final Geometry EMPTY = new Geometry(new float[0], new int[0]);

        final float[] vertices;
        final int[] indices;

        Geometry(float[] vertices, int[] indices) {
            this.vertices = vertices;
            this.indices = indices;
        }

        static Geometry merge(Geometry a, Geometry b) {
            if (a == null || a.vertices.length == 0) return b == null ? EMPTY : b;
            if (b == null || b.vertices.length == 0) return a;
            float[] v = Arrays.copyOf(a.vertices, a.vertices.length + b.vertices.length);
            System.arraycopy(b.vertices, 0, v, a.vertices.length, b.vertices.length);
            int[] idx = Arrays.copyOf(a.indices, a.indices.length + b.indices.length);
            int offset = a.vertices.length / Mesh.VERTEX_FLOATS;
            for (int i = 0; i < b.indices.length; i++) idx[a.indices.length + i] = b.indices[i] + offset;
            return new Geometry(v, idx);
        }
    }

    /** Single-threaded ordered accumulator around {@link MeshBuilder}. */
    private static final class MeshAccumulator {
        private final MeshBuilder builder = MeshBuilder.begin();
        private final String file;
        private int vertices, indices;

        MeshAccumulator(String file) { this.file = file; }

        void add(Geometry geometry) {
            if (geometry == null || geometry.vertices.length == 0) return;
            int addV = geometry.vertices.length / Mesh.VERTEX_FLOATS;
            if ((long) vertices + addV > IoLimits.maxElements) {
                throw new GameException(file + ": world mesh vertex limit exceeded");
            }
            if ((long) indices + geometry.indices.length > IoLimits.maxElements * 3L) {
                throw new GameException(file + ": world mesh index limit exceeded");
            }
            builder.vertices(geometry.vertices);
            int[] shifted = new int[geometry.indices.length];
            for (int i = 0; i < shifted.length; i++) {
                int value = geometry.indices[i] + vertices;
                if (value < 0 || value >= vertices + addV) {
                    throw new GameException(file + ": mesher returned out-of-range index " + value);
                }
                shifted[i] = value;
            }
            if (shifted.length > 0) builder.indices(shifted);
            vertices += addV;
            indices += shifted.length;
        }

        Mesh finish() {
            Mesh mesh = builder.build();
            long bytes = (long) mesh.vertexCount() * Mesh.VERTEX_FLOATS * Float.BYTES
                    + (long) mesh.indexCount() * Integer.BYTES;
            IoLimits.checkBytes(bytes, file);
            return mesh;
        }
    }

    private static final class Voxel {
        static Aabb bounds(Aabb box, String file) {
            if (box == null) throw new GameException(file + ": null voxel bounds");
            if (!Float.isFinite(box.minX) || !Float.isFinite(box.minY) || !Float.isFinite(box.minZ)
                    || !Float.isFinite(box.maxX) || !Float.isFinite(box.maxY) || !Float.isFinite(box.maxZ)) {
                throw new GameException(file + ": non-finite voxel bounds");
            }
            int minX = (int) Math.floor(box.minX), minY = (int) Math.floor(box.minY), minZ = (int) Math.floor(box.minZ);
            int maxX = (int) Math.ceil(box.maxX), maxY = (int) Math.ceil(box.maxY), maxZ = (int) Math.ceil(box.maxZ);
            if (maxX <= minX || maxY <= minY || maxZ <= minZ) throw new GameException(file + ": empty voxel bounds");
            long volume = (long) (maxX - minX) * (maxY - minY) * (maxZ - minZ);
            if (volume > IoLimits.maxElements) throw new GameException(file + ": voxel volume exceeds limit " + volume);
            return new Aabb(minX, minY, minZ, maxX, maxY, maxZ);
        }

        static int floorDiv(int a, int b) {
            int q = a / b;
            return (a % b != 0 && ((a < 0) != (b < 0))) ? q - 1 : q;
        }
    }

    private static byte[] readFile(Path path) {
        try {
            long size = Files.size(path);
            IoLimits.checkBytes(size, path.toString());
            if (size > Integer.MAX_VALUE) throw new GameException(path + ": file too large " + size);
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new GameException(path + ": cannot read file: " + e.getMessage(), e);
        }
    }

    /**
     * Writes camera state alongside a world export. Binary and image formats cannot carry the
     * gameplay camera without breaking their file contracts, so every world export gets a
     * sibling {@code <name>.camera.json} (or {@code camera.json} for slice directories).
     */
    private static void writeCameraSidecar(Path exportPath) {
        writeCameraState(exportPath.resolveSibling(baseName(exportPath) + ".camera.json"));
    }

    private static void writeCameraState(Path sidecar) {
        Map<String, Object> state = new LinkedHashMap<>();
        Camera.current().writeState(state);
        writeBytes(sidecar, Json.write(state).getBytes(StandardCharsets.UTF_8), sidecar.toString());
    }

    private static void writeBytes(Path path, byte[] bytes, String label) {
        try {
            IoLimits.checkBytes(bytes.length, label);
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.write(path, bytes);
        } catch (IOException e) {
            throw new GameException(path + ": cannot write file: " + e.getMessage(), e);
        }
    }

    private static String baseName(Path path) {
        Path f = path == null ? null : path.getFileName();
        if (f == null) return "world";
        String s = f.toString();
        int dot = s.lastIndexOf('.');
        return dot > 0 ? s.substring(0, dot) : s;
    }

    private static String num(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return "0";
        return Float.toString(v);
    }

    private static int byteOf(float v) {
        if (Float.isNaN(v)) return 0;
        return Math.max(0, Math.min(255, Math.round(v * 255f)));
    }

    private static boolean valid(int i, int vc, String file) {
        if (i >= 0 && i < vc) return true;
        throw new GameException(file + ": mesh index " + i + " outside 0.." + (vc - 1));
    }
}

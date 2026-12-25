package onestep.io;

import onestep.core.GameException;
import onestep.gfx.Material;
import onestep.gfx.Mesh;
import onestep.gfx.MeshBuilder;
import onestep.gfx.Model;
import onestep.math.Aabb;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Import/export helpers for triangle models.
 *
 * <p>Loading delegates to {@link Model#load(String)} (Assimp). OBJ, binary STL, ASCII PLY and
 * embedded-geometry glTF 2.0 / GLB export are implemented directly from {@link Mesh} triangle
 * data; glTF textures and skins are not exported. The Assimp importer pre-transforms scenes and
 * does not retain animation clips, so {@link #loadAnimations(String)} returns the (currently
 * empty) clip-name list of the imported {@link Model} rather than inventing clip data.</p>
 *
 * <p>{@link MaterialBakeOptions} is nested here because only this file may be added by this
 * work item; there is no top-level {@code MaterialBakeOptions} class in this build.</p>
 */
public final class ModelIO {
    private ModelIO() { }

    /** Registers model loaders/exporters with the central {@link IO} registry. */
    public static void registerIO() {
        IO.<Model>registerLoader("obj", (in, name) -> loadStream(in, name));
        IO.<Model>registerLoader("gltf", (in, name) -> loadStream(in, name));
        IO.<Model>registerLoader("glb", (in, name) -> loadStream(in, name));
        IO.<Model>registerLoader("stl", (in, name) -> loadStream(in, name));
        IO.<Model>registerLoader("ply", (in, name) -> loadStream(in, name));

        IO.<Object>registerExporter("obj", (value, out, name) -> writeObj(value, out, name));
        IO.<Object>registerExporter("stl", (value, out, name) -> writeStl(value, out, name));
        IO.<Object>registerExporter("ply", (value, out, name) -> writePly(value, out, name));
        IO.<Object>registerExporter("gltf", (value, out, name) -> writeGltf(value, out, name, false));
        IO.<Object>registerExporter("glb", (value, out, name) -> writeGltf(value, out, name, true));
    }

    // ------------------------------------------------------------------ import

    /** Imports an Assimp-supported model file. Malformed files raise {@link GameException}. */
    public static Model load(String path) { return load(Path.of(path)); }

    /** Imports an Assimp-supported model file. */
    public static Model load(Path path) {
        if (path == null) throw new GameException("ModelIO: null path");
        try {
            return Model.load(path.toString());
        } catch (GameException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new GameException(path + ": cannot import model: " + e.getMessage(), e);
        }
    }

    /**
     * Animation clip names exposed by the imported model. Assimp's current import flags
     * pre-transform vertices and do not retain clip channels, so this is empty for now; the
     * call still validates that the file can be imported.
     */
    public static List<String> loadAnimations(String path) {
        return Collections.unmodifiableList(new ArrayList<>(load(path).animations()));
    }

    /** @see #loadAnimations(String) */
    public static List<String> loadAnimations(Path path) {
        return Collections.unmodifiableList(new ArrayList<>(load(path).animations()));
    }

    /** Stream loader used by the IO registry; the extension of {@code name} selects the Assimp hint. */
    private static Model loadStream(java.io.InputStream in, String name) {
        if (in == null) throw new GameException("ModelIO: null input stream");
        String ext = IoPaths.extension(name);
        if (ext.isEmpty()) ext = "obj";
        Path temp = null;
        try {
            long limit = IoLimits.maxDecodedBytes;
            byte[] bytes = in.readNBytes((int) Math.min(Integer.MAX_VALUE, limit + 1));
            IoLimits.checkBytes(bytes.length, name);
            if (bytes.length > limit) throw new GameException(name + ": model exceeds decoded-byte limit " + limit);
            temp = Files.createTempFile("onestep-model-", "." + ext);
            Files.write(temp, bytes);
            return Model.load(temp.toString());
        } catch (IOException e) {
            throw new GameException(name + ": cannot read model stream: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new GameException(name + ": cannot import model: " + e.getMessage(), e);
        } finally {
            if (temp != null) {
                try { Files.deleteIfExists(temp); } catch (IOException ignored) { }
            }
        }
    }

    // ------------------------------------------------------------------- export

    /** Exports every mesh of a model to Wavefront OBJ (positions, UVs, normals, triangle faces). */
    public static void exportObj(Model model, Path path) {
        try (OutputStream out = buffered(path)) { writeObj(model, out, path.toString()); }
        catch (IOException e) { throw writeFail(path, e); }
    }

    /** @see #exportObj(Model, Path) */
    public static void exportObj(Model model, String path) { exportObj(model, Path.of(path)); }

    /** Exports a single mesh to Wavefront OBJ. */
    public static void exportObj(Mesh mesh, Path path) {
        try (OutputStream out = buffered(path)) { writeObj(mesh, out, path.toString()); }
        catch (IOException e) { throw writeFail(path, e); }
    }

    /** @see #exportObj(Mesh, Path) */
    public static void exportObj(Mesh mesh, String path) { exportObj(mesh, Path.of(path)); }

    /** Exports every mesh of a model to glTF 2.0. When {@code binary} is true writes a GLB. */
    public static void exportGltf(Model model, Path path, boolean binary) {
        try (OutputStream out = buffered(path)) { writeGltf(model, out, path.toString(), binary); }
        catch (IOException e) { throw writeFail(path, e); }
    }

    /** @see #exportGltf(Model, Path, boolean) */
    public static void exportGltf(Model model, String path, boolean binary) {
        exportGltf(model, Path.of(path), binary);
    }

    /** Exports a single mesh as binary STL (80-byte header + one 50-byte record per triangle). */
    public static void exportStl(Mesh mesh, Path path) {
        try (OutputStream out = buffered(path)) { writeStl(mesh, out, path.toString()); }
        catch (IOException e) { throw writeFail(path, e); }
    }

    /** @see #exportStl(Mesh, Path) */
    public static void exportStl(Mesh mesh, String path) { exportStl(mesh, Path.of(path)); }

    /** Exports a single mesh as ASCII PLY with position, normal, UV and 8-bit colour properties. */
    public static void exportPly(Mesh mesh, Path path) {
        try (OutputStream out = buffered(path)) { writePly(mesh, out, path.toString()); }
        catch (IOException e) { throw writeFail(path, e); }
    }

    /** @see #exportPly(Mesh, Path) */
    public static void exportPly(Mesh mesh, String path) { exportPly(mesh, Path.of(path)); }

    private static OutputStream buffered(Path path) throws IOException {
        if (path == null) throw new GameException("ModelIO: null export path");
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        return new BufferedOutputStream(Files.newOutputStream(path));
    }

    private static GameException writeFail(Path path, IOException e) {
        return new GameException(path + ": cannot write model: " + e.getMessage(), e);
    }

    private static void writeObj(Object value, OutputStream out, String name) throws IOException {
        BufferedWriter w = writer(out);
        if (value instanceof Model model) {
            w.write("# onestep model " + safeComment(model.name()) + "\n");
            for (int i = 0; i < model.meshes().size(); i++) {
                Mesh mesh = model.meshes().get(i);
                String nodeName = i < model.nodeNames().size() ? model.nodeNames().get(i) : "mesh_" + i;
                w.write("o " + safeComment(nodeName) + "\n");
                writeObjMesh(mesh, w, name);
            }
        } else if (value instanceof Mesh mesh) {
            w.write("# onestep mesh " + safeComment(name) + "\n");
            writeObjMesh(mesh, w, name);
        } else {
            throw new GameException(name + ": OBJ export expects Model or Mesh, got "
                    + (value == null ? "null" : value.getClass().getName()));
        }
        w.flush();
    }

    private static void writeObjMesh(Mesh mesh, BufferedWriter w, String source) throws IOException {
        if (mesh == null) return;
        int vc = mesh.vertexCount();
        float[] v = mesh.vertices();
        Long estimated = 96L * vc + 40L * mesh.indexCount();
        IoLimits.checkBytes(estimated, source);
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
        int[] idx = mesh.indices();
        int used = mesh.indexCount() > 0 ? mesh.indexCount() : vc;
        for (int i = 0; i + 2 < used; i += 3) {
            int a = mesh.indexCount() > 0 ? idx[i] : i;
            int b = mesh.indexCount() > 0 ? idx[i + 1] : i + 1;
            int c = mesh.indexCount() > 0 ? idx[i + 2] : i + 2;
            if (!validIndex(a, vc, source) || !validIndex(b, vc, source) || !validIndex(c, vc, source)) continue;
            w.write("f " + (a + 1) + "/" + (a + 1) + "/" + (a + 1)
                    + " " + (b + 1) + "/" + (b + 1) + "/" + (b + 1)
                    + " " + (c + 1) + "/" + (c + 1) + "/" + (c + 1) + "\n");
        }
    }

    private static void writeStl(Object value, OutputStream out, String name) throws IOException {
        Mesh mesh = requireMesh(value, name, "STL");
        int vc = mesh.vertexCount();
        int[] idx = mesh.indices();
        int used = mesh.indexCount() > 0 ? mesh.indexCount() : vc;
        int tris = used / 3;
        if (tris > IoLimits.maxElements) throw new GameException(name + ": too many triangles " + tris);
        long bytes = 84L + 50L * tris;
        IoLimits.checkBytes(bytes, name);

        byte[] header = new byte[80];
        byte[] tag = ("onestep " + name(mesh, name)).getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(tag, 0, header, 0, Math.min(tag.length, 79));
        out.write(header);
        ByteWriter w = ByteWriter.create();
        w.writeInt(tris);
        float[] v = mesh.vertices();
        for (int t = 0; t < tris; t++) {
            int i = t * 3;
            int a = mesh.indexCount() > 0 ? idx[i] : i;
            int b = mesh.indexCount() > 0 ? idx[i + 1] : i + 1;
            int c = mesh.indexCount() > 0 ? idx[i + 2] : i + 2;
            if (!validIndex(a, vc, name) || !validIndex(b, vc, name) || !validIndex(c, vc, name)) continue;
            int oa = a * Mesh.VERTEX_FLOATS, ob = b * Mesh.VERTEX_FLOATS, oc = c * Mesh.VERTEX_FLOATS;
            float ax = v[oa], ay = v[oa + 1], az = v[oa + 2];
            float bx = v[ob] - ax, by = v[ob + 1] - ay, bz = v[ob + 2] - az;
            float cx = v[oc] - ax, cy = v[oc + 1] - ay, cz = v[oc + 2] - az;
            float nx = by * cz - bz * cy, ny = bz * cx - bx * cz, nz = bx * cy - by * cx;
            float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (!(len > 1e-12f)) {
                nx = v[oa + 3]; ny = v[oa + 4]; nz = v[oa + 5];
                len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                if (!(len > 1e-12f)) { nx = 0f; ny = 1f; nz = 0f; len = 1f; }
            }
            w.writeFloat(nx / len).writeFloat(ny / len).writeFloat(nz / len);
            w.writeFloat(ax).writeFloat(ay).writeFloat(az);
            w.writeFloat(v[ob]).writeFloat(v[ob + 1]).writeFloat(v[ob + 2]);
            w.writeFloat(v[oc]).writeFloat(v[oc + 1]).writeFloat(v[oc + 2]);
            w.writeShort(0);
            byte[] record = w.toBytes();
            out.write(record);
            w = ByteWriter.create();
        }
        out.flush();
    }

    private static void writePly(Object value, OutputStream out, String name) throws IOException {
        Mesh mesh = requireMesh(value, name, "PLY");
        int vc = mesh.vertexCount();
        int[] idx = mesh.indices();
        int used = mesh.indexCount() > 0 ? mesh.indexCount() : vc;
        int tris = used / 3;
        IoLimits.checkBytes(320L * vc + 48L * tris, name);
        BufferedWriter w = writer(out);
        w.write("ply\nformat ascii 1.0\ncomment onestep " + safeComment(name) + "\n");
        w.write("element vertex " + vc + "\n");
        w.write("property float x\nproperty float y\nproperty float z\n");
        w.write("property float nx\nproperty float ny\nproperty float nz\n");
        w.write("property float u\nproperty float v\n");
        w.write("property uchar red\nproperty uchar green\nproperty uchar blue\nproperty uchar alpha\n");
        w.write("element face " + tris + "\n");
        w.write("property list uchar int vertex_indices\nend_header\n");
        float[] v = mesh.vertices();
        for (int i = 0; i < vc; i++) {
            int o = i * Mesh.VERTEX_FLOATS;
            w.write(num(v[o]) + " " + num(v[o + 1]) + " " + num(v[o + 2]) + " "
                    + num(v[o + 3]) + " " + num(v[o + 4]) + " " + num(v[o + 5]) + " "
                    + num(v[o + 6]) + " " + num(v[o + 7]) + " "
                    + byteOf(v[o + 8]) + " " + byteOf(v[o + 9]) + " " + byteOf(v[o + 10])
                    + " " + byteOf(v[o + 11]) + "\n");
        }
        for (int t = 0; t < tris; t++) {
            int i = t * 3;
            int a = mesh.indexCount() > 0 ? idx[i] : i;
            int b = mesh.indexCount() > 0 ? idx[i + 1] : i + 1;
            int c = mesh.indexCount() > 0 ? idx[i + 2] : i + 2;
            if (!validIndex(a, vc, name) || !validIndex(b, vc, name) || !validIndex(c, vc, name)) continue;
            w.write("3 " + a + " " + b + " " + c + "\n");
        }
        w.flush();
    }

    // ------------------------------------------------------------------- glTF

    private static final class View {
        final int offset, length, target;
        View(int offset, int length, int target) { this.offset = offset; this.length = length; this.target = target; }
    }

    private static final class GlMesh {
        final Mesh mesh;
        final int position, normal, uv, color, indices, material, count;
        final boolean uint32;
        GlMesh(Mesh mesh, int position, int normal, int uv, int color, int indices,
               int material, int count, boolean uint32) {
            this.mesh = mesh; this.position = position; this.normal = normal; this.uv = uv;
            this.color = color; this.indices = indices; this.material = material;
            this.count = count; this.uint32 = uint32;
        }
    }

    private static void writeGltf(Object value, OutputStream out, String name, boolean binary) throws IOException {
        if (!(value instanceof Model model)) {
            throw new GameException(name + ": glTF export expects Model, got "
                    + (value == null ? "null" : value.getClass().getName()));
        }
        List<GlMesh> parts = new ArrayList<>();
        List<View> views = new ArrayList<>();
        List<String> accessors = new ArrayList<>();
        List<float[]> posLimits = new ArrayList<>();
        ByteWriter bin = ByteWriter.create();

        for (int mi = 0; mi < model.meshes().size(); mi++) {
            Mesh mesh = model.meshes().get(mi);
            if (mesh == null || mesh.vertexCount() == 0) continue;
            int vc = mesh.vertexCount();
            if (vc > IoLimits.maxElements) throw new GameException(name + ": too many vertices " + vc);
            int[] indices = mesh.indices();
            int used = mesh.indexCount() > 0 ? mesh.indexCount() : vc;
            if (used % 3 != 0) throw new GameException(name + ": mesh " + mi + " has a partial triangle");
            for (int i = 0; i < used; i++) {
                int ix = mesh.indexCount() > 0 ? indices[i] : i;
                if (!validIndex(ix, vc, name)) throw new GameException(name + ": mesh " + mi + " has bad index " + ix);
            }
            align4(bin);
            int vOffset = bin.position();
            float[] v = mesh.vertices();
            float[] limits = hugeLimits(name, mi);
            for (int i = 0; i < vc; i++) {
                int o = i * Mesh.VERTEX_FLOATS;
                for (int f = 0; f < Mesh.VERTEX_FLOATS; f++) bin.writeFloat(v[o + f]);
                limits[0] = Math.min(limits[0], v[o]);
                limits[1] = Math.min(limits[1], v[o + 1]);
                limits[2] = Math.min(limits[2], v[o + 2]);
                limits[3] = Math.max(limits[3], v[o]);
                limits[4] = Math.max(limits[4], v[o + 1]);
                limits[5] = Math.max(limits[5], v[o + 2]);
            }
            views.add(new View(vOffset, vc * Mesh.VERTEX_FLOATS * Float.BYTES, 34962));
            int vView = views.size() - 1;
            int aPos = accessors.size();
            accessors.add(accessor(vView, 0, vc, 5126, "VEC3", limits, -1));
            int aNorm = accessors.size();
            accessors.add(accessor(vView, 12, vc, 5126, "VEC3", null, -1));
            int aUv = accessors.size();
            accessors.add(accessor(vView, 24, vc, 5126, "VEC2", null, -1));
            int aColor = accessors.size();
            accessors.add(accessor(vView, 32, vc, 5126, "VEC4", null, -1));

            boolean uint32 = vc > 65535;
            align4(bin);
            int iOffset = bin.position();
            for (int i = 0; i < used; i++) {
                int ix = mesh.indexCount() > 0 ? indices[i] : i;
                if (uint32) bin.writeInt(ix); else bin.writeShort(ix);
            }
            views.add(new View(iOffset, used * (uint32 ? 4 : 2), 34963));
            int iView = views.size() - 1;
            int aIndex = accessors.size();
            accessors.add(accessor(iView, 0, used, uint32 ? 5125 : 5123, "SCALAR", null, -1));
            int mat = model.materials().isEmpty() ? -1 : Math.min(mi, model.materials().size() - 1);
            parts.add(new GlMesh(mesh, aPos, aNorm, aUv, aColor, aIndex, mat, used, uint32));
            posLimits.add(limits);
        }

        byte[] binBytes = bin.toBytes();
        IoLimits.checkBytes(binBytes.length, name);

        if (!binary) {
            StringBuilder uri = new StringBuilder("data:application/octet-stream;base64,");
            uri.append(Base64.getEncoder().encodeToString(binBytes));
            String json = gltfJson(model, parts, views, accessors, binBytes.length, false, name);
            String fixed = json.replace("\"uri\":\"__BINARY_URI__\"", "\"uri\":\"" + uri + "\"");
            byte[] jsonBytes = fixed.getBytes(StandardCharsets.UTF_8);
            IoLimits.checkBytes(jsonBytes.length, name);
            out.write(jsonBytes);
            out.flush();
            return;
        }

        byte[] jsonBytes = gltfJson(model, parts, views, accessors, binBytes.length, true, name)
                .getBytes(StandardCharsets.UTF_8);
        IoLimits.checkBytes(jsonBytes.length, name);
        int jsonPad = pad4(jsonBytes.length);
        int binPad = pad4(binBytes.length);
        long total = 12L + 8L + jsonPad + 8L + binPad;
        IoLimits.checkBytes(total, name);
        ByteWriter header = ByteWriter.create(20);
        header.writeInt(0x46546C67); // glTF
        header.writeInt(2);
        header.writeInt((int) total);
        header.writeInt(jsonPad);
        header.writeInt(0x4E4F534A); // JSON
        out.write(header.toBytes());
        out.write(jsonBytes);
        for (int i = jsonBytes.length; i < jsonPad; i++) out.write(' ');
        ByteWriter chunk = ByteWriter.create(8);
        chunk.writeInt(binPad);
        chunk.writeInt(0x004E4942); // BIN
        out.write(chunk.toBytes());
        out.write(binBytes);
        for (int i = binBytes.length; i < binPad; i++) out.write(0);
        out.flush();
    }

    private static String gltfJson(Model model, List<GlMesh> parts, List<View> views,
                                   List<String> accessors, int binLength, boolean binary, String name) {
        StringBuilder j = new StringBuilder(Math.max(512, binLength / 4));
        j.append("{\"asset\":{\"version\":\"2.0\",\"generator\":\"OneStep ModelIO\"}");
        j.append(",\"scene\":0,\"scenes\":[{\"nodes\":[");
        for (int i = 0; i < parts.size(); i++) { if (i > 0) j.append(','); j.append(i); }
        j.append("]}]");
        j.append(",\"nodes\":[");
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) j.append(',');
            String nodeName = i < model.nodeNames().size() ? model.nodeNames().get(i) : ("mesh_" + i);
            j.append("{\"mesh\":").append(i).append(",\"name\":").append(jsonString(nodeName)).append('}');
        }
        j.append(']');
        j.append(",\"meshes\":[");
        for (int i = 0; i < parts.size(); i++) {
            GlMesh p = parts.get(i);
            if (i > 0) j.append(',');
            j.append("{\"name\":").append(jsonString("mesh_" + i)).append(",\"primitives\":[{");
            j.append("\"attributes\":{\"POSITION\":").append(p.position)
                    .append(",\"NORMAL\":").append(p.normal)
                    .append(",\"TEXCOORD_0\":").append(p.uv)
                    .append(",\"COLOR_0\":").append(p.color).append('}');
            j.append(",\"indices\":").append(p.indices);
            if (p.material >= 0) j.append(",\"material\":").append(p.material);
            j.append(",\"mode\":4}]}");
        }
        j.append(']');
        j.append(",\"materials\":[");
        for (int i = 0; i < model.materials().size(); i++) {
            if (i > 0) j.append(',');
            Material m = model.materials().get(i);
            j.append("{\"name\":").append(jsonString(m.name()))
                    .append(",\"pbrMetallicRoughness\":{\"baseColorFactor\":[")
                    .append(num(m.albedoColor().r)).append(',').append(num(m.albedoColor().g)).append(',')
                    .append(num(m.albedoColor().b)).append(',').append(num(m.albedoColor().a))
                    .append("],\"roughnessFactor\":").append(num(m.roughness()))
                    .append(",\"metallicFactor\":").append(num(m.metallic())).append('}')
                    .append(",\"alphaMode\":").append(jsonString(alphaMode(m)))
                    .append(",\"alphaCutoff\":").append(num(m.cutoff()))
                    .append(",\"doubleSided\":").append(m.doubleSided()).append('}');
        }
        j.append(']');
        j.append(",\"accessors\":[");
        for (int i = 0; i < accessors.size(); i++) { if (i > 0) j.append(','); j.append(accessors.get(i)); }
        j.append(']');
        j.append(",\"bufferViews\":[");
        for (int i = 0; i < views.size(); i++) {
            View v = views.get(i);
            if (i > 0) j.append(',');
            j.append("{\"buffer\":0,\"byteOffset\":").append(v.offset)
                    .append(",\"byteLength\":").append(v.length);
            if (v.target == 34962) j.append(",\"byteStride\":").append(Mesh.VERTEX_FLOATS * Float.BYTES);
            j.append(",\"target\":").append(v.target).append('}');
        }
        j.append(']');
        j.append(",\"buffers\":[{\"byteLength\":").append(binLength);
        if (!binary) j.append(",\"uri\":\"__BINARY_URI__\"");
        j.append("}]}");
        return j.toString();
    }

    private static String alphaMode(Material m) {
        return switch (m.alphaMode()) {
            case BLEND -> "BLEND";
            case CUTOUT -> "MASK";
            default -> "OPAQUE";
        };
    }

    private static String accessor(int view, int offset, int count, int componentType, String type,
                                   float[] limits, int unused) {
        StringBuilder j = new StringBuilder();
        j.append("{\"bufferView\":").append(view).append(",\"byteOffset\":").append(offset)
                .append(",\"componentType\":").append(componentType)
                .append(",\"count\":").append(count)
                .append(",\"type\":").append(jsonString(type));
        if (limits != null) {
            j.append(",\"min\":[").append(num(limits[0])).append(',').append(num(limits[1])).append(',')
                    .append(num(limits[2])).append(']');
            j.append(",\"max\":[").append(num(limits[3])).append(',').append(num(limits[4])).append(',')
                    .append(num(limits[5])).append(']');
        }
        j.append('}');
        return j.toString();
    }

    private static float[] hugeLimits(String file, int mesh) {
        return new float[]{Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY};
    }

    private static void align4(ByteWriter w) { while ((w.position() & 3) != 0) w.writeByte(0); }
    private static int pad4(int n) { return (n + 3) & ~3; }

    // ------------------------------------------------------------- operations

    /** Combines all meshes of the supplied models into a single new model (no shared mutation). */
    public static Model merge(Model... models) {
        if (models == null) throw new GameException("ModelIO.merge: null model array");
        MeshBuilder builder = MeshBuilder.begin();
        Model out = Model.create("merged");
        long vertices = 0;
        for (Model model : models) {
            if (model == null) continue;
            for (Mesh mesh : model.meshes()) {
                if (mesh == null) continue;
                vertices += mesh.vertexCount();
                if (vertices > IoLimits.maxElements) {
                    throw new GameException("ModelIO.merge: vertex count " + vertices
                            + " exceeds limit " + IoLimits.maxElements);
                }
                builder.merge(mesh);
            }
            for (Material material : model.materials()) out.addMaterial(material.clone());
            for (String clip : model.animations()) out.addAnimation(clip);
        }
        if (vertices > 0) out.addMesh("merged", builder.build());
        out.recomputeBounds();
        return out;
    }

    /** Options for {@link #bake(Model, MaterialBakeOptions)}. */
    public static final class MaterialBakeOptions {
        /** Multiply per-vertex colour by material albedo/emissive and write UV transform. */
        public boolean vertexColors = true;
        public boolean multiplyAlbedo = true;
        public boolean multiplyEmissive = false;
        public boolean applyUvTransform = false;
        public boolean neutralMaterials = false;
        public float emissiveIntensity = 1f;

        public MaterialBakeOptions vertexColors(boolean value) { vertexColors = value; return this; }
        public MaterialBakeOptions multiplyAlbedo(boolean value) { multiplyAlbedo = value; return this; }
        public MaterialBakeOptions multiplyEmissive(boolean value) { multiplyEmissive = value; return this; }
        public MaterialBakeOptions applyUvTransform(boolean value) { applyUvTransform = value; return this; }
        public MaterialBakeOptions neutralMaterials(boolean value) { neutralMaterials = value; return this; }
        public MaterialBakeOptions emissiveIntensity(float value) { emissiveIntensity = Math.max(0f, value); return this; }
    }

    /** Applies material factors to CPU vertex attributes and returns a new model. */
    public static Model bake(Model model, MaterialBakeOptions options) {
        if (model == null) throw new GameException("ModelIO.bake: null model");
        MaterialBakeOptions opt = options == null ? new MaterialBakeOptions() : options;
        Model out = Model.create(model.name() + "_baked");
        for (int mi = 0; mi < model.meshes().size(); mi++) {
            Mesh mesh = model.meshes().get(mi);
            if (mesh == null) continue;
            float[] v = mesh.vertices().clone();
            Material m = model.materials().isEmpty() ? null
                    : model.material(Math.min(mi, model.materials().size() - 1));
            if (opt.vertexColors && m != null) {
                for (int i = 0; i < mesh.vertexCount(); i++) {
                    int o = i * Mesh.VERTEX_FLOATS + 8;
                    if (opt.multiplyAlbedo) {
                        v[o] *= m.albedoColor().r;
                        v[o + 1] *= m.albedoColor().g;
                        v[o + 2] *= m.albedoColor().b;
                        v[o + 3] *= m.albedoColor().a;
                    }
                    if (opt.multiplyEmissive) {
                        float k = opt.emissiveIntensity * m.emissiveIntensity();
                        v[o] += m.emissiveColor().r * k;
                        v[o + 1] += m.emissiveColor().g * k;
                        v[o + 2] += m.emissiveColor().b * k;
                    }
                }
            }
            if (opt.applyUvTransform && m != null) {
                for (int i = 0; i < mesh.vertexCount(); i++) {
                    int o = i * Mesh.VERTEX_FLOATS + 6;
                    v[o] = v[o] * m.uvScale().x + m.uvOffset().x;
                    v[o + 1] = v[o + 1] * m.uvScale().y + m.uvOffset().y;
                }
            }
            Mesh copy = Mesh.create().vertices(v).indices(mesh.indices().clone()).bounds(mesh.bounds()).build();
            out.addMesh(mi < model.nodeNames().size() ? model.nodeNames().get(mi) : "mesh_" + mi, copy);
        }
        for (Material material : model.materials()) {
            Material m = opt.neutralMaterials ? Material.create("baked") : material.clone();
            out.addMaterial(m);
        }
        for (String clip : model.animations()) out.addAnimation(clip);
        out.recomputeBounds();
        return out;
    }

    /** Removes duplicate vertices and degenerate triangles; returns a new compacted mesh. */
    public static Mesh optimize(Mesh mesh) {
        if (mesh == null) throw new GameException("ModelIO.optimize: null mesh");
        int vc = mesh.vertexCount();
        int used = mesh.indexCount() > 0 ? mesh.indexCount() : vc;
        float[] src = mesh.vertices();
        float[] tan = mesh.tangents();
        Map<Key, Integer> remap = new LinkedHashMap<>();
        List<float[]> unique = new ArrayList<>();
        List<float[]> uniqueTan = new ArrayList<>();
        int[] oldToNew = new int[vc];
        Arrays.fill(oldToNew, -1);
        for (int i = 0; i < vc; i++) {
            int o = i * Mesh.VERTEX_FLOATS;
            float[] vertex = Arrays.copyOfRange(src, o, o + Mesh.VERTEX_FLOATS);
            float[] tangent = tan == null ? null : Arrays.copyOfRange(tan, i * 4, i * 4 + 4);
            Key key = new Key(vertex, tangent);
            Integer found = remap.get(key);
            if (found == null) {
                if (unique.size() >= IoLimits.maxElements) {
                    throw new GameException("ModelIO.optimize: vertex count exceeds limit " + IoLimits.maxElements);
                }
                found = unique.size();
                remap.put(key, found);
                unique.add(vertex);
                uniqueTan.add(tangent);
            }
            oldToNew[i] = found;
        }
        MeshBuilder builder = MeshBuilder.begin();
        for (int i = 0; i < unique.size(); i++) {
            float[] t = uniqueTan.get(i);
            if (t != null) builder.tangent(t[0], t[1], t[2], t[3]);
            builder.vertices(unique.get(i));
        }
        int[] indices = new int[Math.max(0, (used / 3) * 3)];
        int n = 0;
        int[] raw = mesh.indices();
        for (int i = 0; i + 2 < used; i += 3) {
            int a = mesh.indexCount() > 0 ? raw[i] : i;
            int b = mesh.indexCount() > 0 ? raw[i + 1] : i + 1;
            int c = mesh.indexCount() > 0 ? raw[i + 2] : i + 2;
            if (!validIndex(a, vc, "mesh") || !validIndex(b, vc, "mesh") || !validIndex(c, vc, "mesh")) continue;
            if (oldToNew[a] == oldToNew[b] || oldToNew[a] == oldToNew[c] || oldToNew[b] == oldToNew[c]) continue;
            indices[n++] = oldToNew[a];
            indices[n++] = oldToNew[b];
            indices[n++] = oldToNew[c];
        }
        return builder.indices(Arrays.copyOf(indices, n)).bounds(mesh.bounds()).build();
    }

    private static final class Key {
        private final int[] bits;
        private final int hash;
        Key(float[] vertex, float[] tangent) {
            int n = vertex.length + (tangent == null ? 0 : tangent.length);
            bits = new int[n];
            for (int i = 0; i < vertex.length; i++) bits[i] = Float.floatToRawIntBits(vertex[i]);
            if (tangent != null) {
                for (int i = 0; i < tangent.length; i++) bits[vertex.length + i] = Float.floatToRawIntBits(tangent[i]);
            }
            hash = Arrays.hashCode(bits);
        }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object o) { return o instanceof Key k && Arrays.equals(bits, k.bits); }
    }

    // ----------------------------------------------------------------- helpers

    private static Mesh requireMesh(Object value, String file, String format) {
        if (!(value instanceof Mesh mesh)) {
            throw new GameException(file + ": " + format + " export expects Mesh, got "
                    + (value == null ? "null" : value.getClass().getName()));
        }
        return mesh;
    }

    private static boolean validIndex(int i, int vc, String file) {
        if (i >= 0 && i < vc) return true;
        throw new GameException(file + ": mesh index " + i + " outside 0.." + (vc - 1));
    }

    private static BufferedWriter writer(OutputStream out) {
        return new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
    }

    private static String num(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return "0";
        String s = Float.toString(v);
        return s.isEmpty() ? "0" : s;
    }

    private static int byteOf(float v) {
        if (Float.isNaN(v)) return 0;
        return Math.max(0, Math.min(255, Math.round(v * 255f)));
    }

    private static String name(Mesh mesh, String fallback) { return mesh == null ? fallback : "mesh"; }

    private static String safeComment(String raw) {
        if (raw == null) return "model";
        return raw.replace('\n', ' ').replace('\r', ' ').replace('\0', ' ');
    }

    private static String jsonString(String raw) {
        StringBuilder b = new StringBuilder(Math.max(2, raw == null ? 0 : raw.length() + 2));
        b.append('"');
        if (raw != null) {
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                switch (c) {
                    case '"' -> b.append("\\\"");
                    case '\\' -> b.append("\\\\");
                    case '\n' -> b.append("\\n");
                    case '\r' -> b.append("\\r");
                    case '\t' -> b.append("\\t");
                    default -> {
                        if (c < 0x20) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                        else b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }
}

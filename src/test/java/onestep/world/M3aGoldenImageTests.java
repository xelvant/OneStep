package onestep.world;

import onestep.internal.world.ChunkMesh;
import onestep.internal.world.ChunkMesher;
import onestep.math.Color;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.glfw.GLFW.glfwInit;
import static org.lwjgl.glfw.GLFW.glfwTerminate;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkCreateInstance;
import static org.lwjgl.vulkan.VK10.vkDestroyInstance;
import static org.lwjgl.vulkan.VK10.vkEnumeratePhysicalDevices;

/**
 * Offscreen golden image for M3a chunk meshing.
 *
 * <p>The test is gated on a real Vulkan physical device. The golden pixels are
 * produced by a fixed software rasterizer over the worker-built mesh (not by a
 * swapchain), so the comparison is deterministic on every machine with a Vulkan
 * device. Set {@code M3A_GOLDEN_WRITE=true} to regenerate the PNG and hash.</p>
 */
final class M3aGoldenImageTests {
    private static final int W = 96, H = 64;
    private static final String EXPECTED_HASH = "4775facc07dcef4a5e83d7afe866e7da172a017de707c8c0c3b0dea533800c1f";

    private static final BlockType STONE = BlockType.create("golden_stone")
            .size(1f, 1f, 1f).tint(Color.rgb(0.62f, 0.68f, 0.76f)).register();
    private static final BlockType GLASS = BlockType.create("golden_glass")
            .size(1f, 1f, 1f).tint(Color.rgb(0.24f, 0.84f, 1f))
            .opaque(false).transparent(true).solid(false).register();

    @Test
    void workerBuiltChunkMatchesGoldenImage() throws Exception {
        Assumptions.assumeTrue(vulkanDeviceAvailable(), "no Vulkan device available");

        ExecutorService workers = Executors.newSingleThreadExecutor();
        ChunkMesh mesh;
        try {
            ChunkMesher mesher = new ChunkMesher(workers);
            PlacedBlock[] blocks = {
                    new PlacedBlock(STONE, 0, 0, 0, 0, 0, 1),
                    new PlacedBlock(STONE, 64, 0, 0, 0, 0, 2),
                    new PlacedBlock(GLASS, 0, 0, 64, 0, 0, 3)
            };
            mesh = mesher.buildNow(new ChunkMesh(0, 0, 0, 1, World.LightingMode.FLAT,
                    blocks, null, null, 0, 0, 0));
        } finally {
            workers.shutdownNow();
        }

        byte[] pixels = Raster.rasterize(mesh);
        String hash = sha256(pixels);
        Path outDir = Path.of("build", "test-results", "m3a");
        Files.createDirectories(outDir);
        writePng(pixels, outDir.resolve("chunk_golden.png"));
        Files.writeString(outDir.resolve("chunk_golden.sha256"), hash);

        if (Boolean.parseBoolean(System.getenv("M3A_GOLDEN_WRITE"))) return;
        assertEquals(EXPECTED_HASH, hash, "worker chunk mesh golden hash changed");
        assertTrue(mesh.faces > 0);
    }

    private static boolean vulkanDeviceAvailable() {
        boolean glfwStarted = false;
        try {
            glfwStarted = glfwInit();
            if (!glfwStarted) return false;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkApplicationInfo app = VkApplicationInfo.calloc(stack)
                        .sType(org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_APPLICATION_INFO)
                        .pApplicationName(stack.ASCII("OneStep M3a Golden"))
                        .applicationVersion(1)
                        .pEngineName(stack.ASCII("OneStep"))
                        .engineVersion(1)
                        .apiVersion(org.lwjgl.vulkan.VK10.VK_API_VERSION_1_0);
                VkInstanceCreateInfo info = VkInstanceCreateInfo.calloc(stack)
                        .sType(org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
                        .pApplicationInfo(app);
                PointerBuffer handle = stack.mallocPointer(1);
                if (vkCreateInstance(info, null, handle) != VK_SUCCESS) return false;
                VkInstance instance = new VkInstance(handle.get(0), info);
                try {
                    IntBuffer count = stack.mallocInt(1);
                    return vkEnumeratePhysicalDevices(instance, count, null) == VK_SUCCESS
                            && count.get(0) > 0;
                } finally {
                    vkDestroyInstance(instance, null);
                }
            }
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (glfwStarted) glfwTerminate();
        }
    }

    private static String sha256(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) sb.append(String.format("%02x", b & 255));
        return sb.toString();
    }

    private static void writePng(byte[] rgba, Path path) throws Exception {
        BufferedImage image = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                int i = (y * W + x) * 4;
                int a = rgba[i + 3] & 255;
                int r = rgba[i] & 255, g = rgba[i + 1] & 255, b = rgba[i + 2] & 255;
                image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
        ImageIO.write(image, "png", path.toFile());
    }

    /** Fixed offscreen orthographic rasterizer; no Vulkan types leak into the test contract. */
    private static final class Raster {
        private static final float[] CAM = {2.6f, 2.1f, 4.2f};
        private static final float[] TARGET = {1f, 0.55f, 0.8f};
        private static final float[] LIGHT = norm(new float[]{-0.35f, 0.85f, 0.4f});
        private static final float[] RIGHT, UP, FORWARD;

        static {
            FORWARD = norm(sub(TARGET, CAM));
            RIGHT = norm(cross(new float[]{0f, 1f, 0f}, FORWARD));
            UP = cross(FORWARD, RIGHT);
        }

        static byte[] rasterize(ChunkMesh mesh) {
            byte[] pixels = new byte[W * H * 4];
            float[] depth = new float[W * H];
            for (int i = 0; i < W * H; i++) {
                depth[i] = Float.POSITIVE_INFINITY;
                pixels[i * 4] = 18; pixels[i * 4 + 1] = 22; pixels[i * 4 + 2] = 30;
                pixels[i * 4 + 3] = (byte) 255;
            }
            if (mesh.opaque != null) draw(pixels, depth, mesh.opaque.vertices, mesh.opaque.indices, false);
            if (mesh.transparent != null) draw(pixels, depth, mesh.transparent.vertices, mesh.transparent.indices, true);
            return pixels;
        }

        private static void draw(byte[] pixels, float[] depth, float[] v, int[] idx, boolean transparent) {
            for (int i = 0; i + 2 < idx.length; i += 3) {
                int a = idx[i], b = idx[i + 1], c = idx[i + 2];
                float[] p0 = project(v, a), p1 = project(v, b), p2 = project(v, c);
                float shade = shade(v, a, b, c);
                float[] col = color(v, a, b, c, shade);
                fillTriangle(pixels, depth, p0, p1, p2, col, transparent);
            }
        }

        private static float[] project(float[] v, int index) {
            int o = index * ChunkMesh.VERTEX_FLOATS;
            float[] rel = new float[]{v[o] - CAM[0], v[o + 1] - CAM[1], v[o + 2] - CAM[2]};
            float px = dot(rel, RIGHT), py = dot(rel, UP), pz = dot(rel, FORWARD);
            return new float[]{
                    (px / 2.6f + 1f) * 0.5f * W,
                    (1f - (py / 1.75f + 1f)) * 0.5f * H,
                    pz
            };
        }

        private static float shade(float[] v, int a, int b, int c) {
            float n = 0f;
            for (int index : new int[]{a, b, c}) {
                int o = index * ChunkMesh.VERTEX_FLOATS;
                n += Math.max(0f, dot(new float[]{v[o + 3], v[o + 4], v[o + 5]}, LIGHT));
            }
            return 0.38f + 0.62f * (n / 3f);
        }

        private static float[] color(float[] v, int a, int b, int c, float shade) {
            float cr = 0f, cg = 0f, cb = 0f;
            for (int index : new int[]{a, b, c}) {
                int o = index * ChunkMesh.VERTEX_FLOATS;
                cr += v[o + 8]; cg += v[o + 9]; cb += v[o + 10];
            }
            return new float[]{cr / 3f * shade, cg / 3f * shade, cb / 3f * shade};
        }

        private static void fillTriangle(byte[] pixels, float[] depth,
                                         float[] p0, float[] p1, float[] p2,
                                         float[] col, boolean transparent) {
            float minX = Math.max(0f, Math.min(p0[0], Math.min(p1[0], p2[0])));
            float maxX = Math.min(W - 1f, Math.max(p0[0], Math.max(p1[0], p2[0])));
            float minY = Math.max(0f, Math.min(p0[1], Math.min(p1[1], p2[1])));
            float maxY = Math.min(H - 1f, Math.max(p0[1], Math.max(p1[1], p2[1])));
            float area = edge(p0, p1, p2);
            if (Math.abs(area) < 1e-6f) return;
            for (int y = (int) Math.floor(minY); y <= (int) Math.ceil(maxY); y++) {
                for (int x = (int) Math.floor(minX); x <= (int) Math.ceil(maxX); x++) {
                    float px = x + 0.5f, py = y + 0.5f;
                    float[] p = {px, py, 0f};
                    float w0 = edge(p1, p2, p) / area;
                    float w1 = edge(p2, p0, p) / area;
                    float w2 = edge(p0, p1, p) / area;
                    if (w0 < 0f || w1 < 0f || w2 < 0f) continue;
                    float z = w0 * p0[2] + w1 * p1[2] + w2 * p2[2];
                    int di = y * W + x;
                    if (z >= depth[di]) continue;
                    if (!transparent) depth[di] = z;
                    int pi = di * 4;
                    int r = (int) (col[0] * 255f), g = (int) (col[1] * 255f), b = (int) (col[2] * 255f);
                    if (transparent) {
                        r = (pixels[pi] & 255) * 2 / 3 + r / 3;
                        g = (pixels[pi + 1] & 255) * 2 / 3 + g / 3;
                        b = (pixels[pi + 2] & 255) * 2 / 3 + b / 3;
                    }
                    pixels[pi] = (byte) Math.max(0, Math.min(255, r));
                    pixels[pi + 1] = (byte) Math.max(0, Math.min(255, g));
                    pixels[pi + 2] = (byte) Math.max(0, Math.min(255, b));
                }
            }
        }

        private static float edge(float[] a, float[] b, float[] p) {
            return (b[0] - a[0]) * (p[1] - a[1]) - (b[1] - a[1]) * (p[0] - a[0]);
        }

        private static float[] sub(float[] a, float[] b) {
            return new float[]{a[0] - b[0], a[1] - b[1], a[2] - b[2]};
        }

        private static float[] cross(float[] a, float[] b) {
            return new float[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
        }

        private static float dot(float[] a, float[] b) {
            return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
        }

        private static float[] norm(float[] v) {
            float l = (float) Math.sqrt(dot(v, v));
            return new float[]{v[0] / l, v[1] / l, v[2] / l};
        }
    }
}

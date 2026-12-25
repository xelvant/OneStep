package onestep.gfx;

import onestep.core.GameException;
import onestep.internal.gfx3d.Draw3DQueue;
import onestep.internal.gfx3d.M5MaterialPipelineCache;
import onestep.shader.Shader;
import onestep.shader.ShaderKind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import vulkan.GraphicsPipeline;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Headless, device-free checks for the M5 custom Draw3D material shader hooks. */
class M5MaterialShaderTests {

    @BeforeEach
    void clearQueue() {
        Draw3DQueue.active().clear();
        Draw3D.resetState();
    }

    @Test
    void materialStoresTypedShaderAndRejectsForeignObjects() {
        Shader shader = testShader("m5-material-hook");
        Material material = Material.create("custom-surface");
        assertSame(material, material.shader(shader));
        assertSame(shader, material.shader());
        assertSame(shader, material.get("shader"));

        GameException error = assertThrows(GameException.class, () -> material.shader(new Object()));
        assertTrue(error.getMessage().contains("onestep.shader.Shader"));
        assertSame(shader, material.shader(), "a rejected value must not replace the shader");
        assertSame(shader, material.clone().shader(), "clone retains the compiled shader");

        assertNull(Material.create().shader());
        assertPublicApiHasNoVulkanTypes(Material.class);
        assertPublicApiHasNoVulkanTypes(Draw3D.class);
    }

    @Test
    void meshForwardsShaderPerCommandAndKeepsLegacyNullPath() {
        Mesh quad = Mesh.primitive(Primitive.QUAD);
        assertTrue(quad.vertexCount() > 0 && quad.indexCount() >= 3);
        Shader shader = testShader("m5-queue-surface");

        Draw3D.setLayer(3);
        Draw3D.mesh(quad, Material.create("custom-surface").shader(shader));
        Draw3D.setLayer(1);
        Draw3D.mesh(quad, null);

        Draw3DQueue.FrameData frame = Draw3DQueue.active();
        assertEquals(2, frame.solidCommands);
        // Lower layer sorts first; the shader payload must move with its command.
        assertEquals(1, frame.solidLayer[0]);
        assertEquals(3, frame.solidLayer[1]);
        assertNull(frame.solidShader[0], "legacy null material keeps the shared pipeline");
        assertSame(shader, frame.solidShader[1]);
        assertEquals("custom-surface", frame.solidMaterialName[1]);
        assertNotNull(frame.solidMaterialName[0]);
    }

    @Test
    void pipelineCacheKeysByShaderIdentityAndVariantAndShutsDownWithoutDevice() throws Exception {
        AtomicInteger builds = new AtomicInteger();
        CountDownLatch latch = new CountDownLatch(3);
        M5MaterialPipelineCache cache = new M5MaterialPipelineCache(null, (shader, variant) -> {
            builds.incrementAndGet();
            latch.countDown();
            GraphicsPipeline pipeline = new GraphicsPipeline();
            // Zero handles plus a null device guarantee cleanup never enters native code.
            pipeline.pipeline = variant + 1L;
            return pipeline;
        }, true);

        Shader first = testShader("m5-cache-a");
        Shader second = testShader("m5-cache-b");
        assertTrue(cache.request(first, 1, "mat-a"));
        assertTrue(cache.request(first, 1, "mat-a"), "duplicate request must not rebuild");
        assertTrue(cache.request(first, 2, "mat-a"));
        assertTrue(cache.request(second, 1, "mat-b"));
        assertTrue(latch.await(5, TimeUnit.SECONDS), "worker did not publish pipelines");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (cache.pollReady() < 3 && System.nanoTime() < deadline) Thread.onSpinWait();
        assertEquals(3, cache.pollReady());
        assertEquals(3, builds.get());

        assertNotSame(cache.get(first, 1), cache.get(first, 2), "variant is part of the key");
        assertNotSame(cache.get(first, 1), cache.get(second, 1), "shader identity is part of the key");
        assertNull(cache.get(second, 2), "unrequested variant must stay empty");
        assertFalse(cache.failed(first, 1));

        cache.shutdown();
        assertFalse(cache.request(first, 3, "mat-a"), "closed cache rejects new work");
        assertDoesNotThrow(cache::destroy);
        assertDoesNotThrow(cache::shutdown);
    }

    @Test
    void pipelineCacheWithoutDeviceIgnoresRequests() {
        M5MaterialPipelineCache cache = new M5MaterialPipelineCache(null,
                (shader, variant) -> { throw new AssertionError("no device means no pipeline builds"); });
        Shader shader = testShader("m5-cache-headless");
        assertFalse(cache.request(shader, 0, "mat"));
        assertNull(cache.get(shader, 0));
        assertEquals(0, cache.pollReady());
        assertDoesNotThrow(cache::shutdown);
        assertDoesNotThrow(cache::destroy);
    }

    /** Avoids a Vulkan device and the shader compiler while still producing a real Shader. */
    private static Shader testShader(String name) {
        try {
            Method factory = Shader.class.getDeclaredMethod("createForTest", String.class,
                    ShaderKind.class, String.class, byte[].class, java.util.Collection.class);
            factory.setAccessible(true);
            return (Shader) factory.invoke(null, name, ShaderKind.SURFACE,
                    "#version 450\nlayout(location=0) out vec4 outColor;\nvoid main(){outColor=vec4(1);}\n",
                    fakeSpirv(), List.of());
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Shader test seam unavailable", e);
        }
    }

    private static byte[] fakeSpirv() {
        ByteBuffer buffer = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(0x07230203);
        buffer.putInt(0x00010000);
        buffer.putInt(0);
        buffer.putInt(1);
        buffer.putInt(0);
        return buffer.array();
    }

    private static void assertPublicApiHasNoVulkanTypes(Class<?> type) {
        for (Method method : type.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isPublic(method.getModifiers())) continue;
            assertFalse(method.getReturnType().getName().startsWith("org.lwjgl."), method.getName());
            assertFalse(method.getReturnType().getName().startsWith("vulkan."), method.getName());
            assertFalse(method.getReturnType().getName().startsWith("onestep.internal."), method.getName());
            for (Class<?> parameter : method.getParameterTypes()) {
                assertFalse(parameter.getName().startsWith("org.lwjgl."), method.getName());
                assertFalse(parameter.getName().startsWith("vulkan."), method.getName());
                assertFalse(parameter.getName().startsWith("onestep.internal."), method.getName());
            }
        }
    }
}

package onestep.gfx2d;

import onestep.gfx.Particles;
import onestep.internal.gfx2d.CanvasQueue;
import onestep.shader.Shader;
import onestep.shader.ShaderKind;
import onestep.sprite.SpriteBatch;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Headless state-only checks for the M5 Canvas/sprite shader hooks. */
class M5CanvasShaderTests {

    @Test
    void canvasShaderValidatesSourcesAndExposesVulkanFreeState() {
        CanvasShader fromPath = CanvasShader.fromGlsl("missing/m5-canvas-probe.frag");
        assertEquals("m5-canvas-probe", fromPath.name());
        assertEquals("missing/m5-canvas-probe.frag", fromPath.source());
        assertSame(fromPath, CanvasShader.wrap(fromPath));
        assertNull(CanvasShader.wrap(new Object()), "unrelated objects are not M5 shaders");

        assertThrows(IllegalArgumentException.class, () -> CanvasShader.fromShader(null));
        assertThrows(IllegalArgumentException.class, () -> CanvasShader.fromGlsl("  "));
    }

    @Test
    void canvasShaderWrapsCompiledShader() {
        Shader shader = testShader("m5-canvas-test");
        CanvasShader handle = CanvasShader.fromShader(shader);

        assertEquals("m5-canvas-test", handle.name());
        assertSame(shader, handle.source());
        assertSame(shader, handle.shader());
        assertTrue(handle.ready());
        assertNotNull(handle.spirv());
    }

    @Test
    void canvasShaderStateSurvivesPushPopAndReset() {
        Canvas canvas = new Canvas(new CanvasQueue()).reset();
        Object opaque = new Object();
        canvas.setShader(opaque);
        assertSame(opaque, canvas.shader(), "opaque shader state is still retained");

        Shader shader = testShader("m5-canvas-set");
        canvas.setShader(shader);
        assertSame(shader, canvas.shader(), "onestep.shader.Shader must be accepted");

        canvas.pushState();
        canvas.setShader(new Object());
        assertNotSame(shader, canvas.shader());
        canvas.popState();
        assertSame(shader, canvas.shader(), "popState restores shader state");

        canvas.reset();
        assertNull(canvas.shader(), "reset clears shader state");
    }

    @Test
    void canvasQueueCarriesCustomShaderToBatcher() {
        CanvasQueue queue = new CanvasQueue();
        CanvasShader handle = CanvasShader.fromGlsl("missing/m5-queue-probe.frag");
        float[] xy = {0,0, 1,0, 0,1, 1,1};
        float[] uv = {0,0, 1,0, 0,1, 1,1};
        int[] colors = {0, 0, 0, 0};
        float[] params = new float[4];
        float[] geom = new float[4];

        queue.add(Canvas2DBatcherStub.SOLID, BlendMode.ALPHA, 0, null,
                0, 0, 1, 1, xy, uv, colors, params, geom,
                0, 0, 0, 0, 0, false, handle);

        assertEquals(1, queue.size());
        assertSame(handle, queue.customShaderAt(0));
    }

    @Test
    void spriteBatchStoresShader() {
        Shader shader = testShader("m5-sprite-test");
        try {
            SpriteBatch.setShader(shader);
            assertSame(shader, SpriteBatch.shader());
            assertNotNull(SpriteBatch.shaderView());
            assertSame(shader, SpriteBatch.shaderView().source());
        } finally {
            SpriteBatch.setShader(null);
        }
        assertNull(SpriteBatch.shader());
        assertNull(SpriteBatch.shaderView());
    }

    @Test
    void particlesStoreShaderOnly() {
        Particles particles = Particles.create("m5-particles-test");
        Shader shader = testShader("m5-particles-shader");
        assertSame(particles, particles.setShader(shader));
        assertSame(shader, particles.shader());
    }

    /** Avoids a Vulkan device and the shader compiler while still producing a real Shader. */
    private static Shader testShader(String name) {
        try {
            Method factory = Shader.class.getDeclaredMethod("createForTest", String.class,
                    ShaderKind.class, String.class, byte[].class, java.util.Collection.class);
            factory.setAccessible(true);
            return (Shader) factory.invoke(null, name, ShaderKind.FROM_GLSL,
                    "#version 450\nlayout(location=0) out vec4 o;\nvoid main(){o=vec4(1);}\n",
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

    /** Keeps the queue test independent of internal pipeline constants. */
    private static final class Canvas2DBatcherStub {
        static final int SOLID = 0;
    }
}

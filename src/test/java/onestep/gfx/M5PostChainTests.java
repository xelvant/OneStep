package onestep.gfx;

import onestep.shader.PostChain;
import onestep.shader.Shader;
import onestep.shader.ShaderKind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Headless state checks for the M5 post-chain facade. No Vulkan device is needed. */
class M5PostChainTests {

    @AfterEach
    void resetChain() {
        Effects.postChain().clear();
    }

    @Test
    void postChainIsStableAndStoresOrderAndToggles() {
        PostChain chain = Effects.postChain();
        assertNotNull(chain);
        assertSame(chain, Effects.postChain());
        assertTrue(chain.isEmpty());

        Shader a = testShader("a");
        Shader b = testShader("b");
        chain.add("a", a).add("b", b, PostChain.Stage.HDR_STAGE);
        assertEquals(List.of("a", "b"), chain.entries().stream().map(PostChain.Entry::name).toList());
        assertEquals(PostChain.Stage.HDR_STAGE, chain.entries().get(1).stage());

        chain.setOrder("b", "a");
        assertEquals(List.of("b", "a"), chain.entries().stream().map(PostChain.Entry::name).toList());
        chain.enabled("b", false);
        assertEquals(List.of("a"), chain.activeEntries().stream().map(PostChain.Entry::name).toList());
        chain.resolutionScale("a", 0.5f);
        assertEquals(0.5f, chain.entries().get(1).resolutionScale());
        chain.remove("a").remove("b");
        assertTrue(chain.isEmpty());
    }

    @Test
    void customPostShaderRegistersItsShader() {
        Shader shader = testShader("vignette");
        Effects.custom(Effects.PostShader.of(shader));

        assertEquals(1, Effects.postChain().size());
        PostChain.Entry entry = Effects.postChain().entries().get(0);
        assertEquals("vignette", entry.name());
        assertSame(shader, entry.shader());
        assertEquals(PostChain.Stage.LDR_STAGE, entry.stage());
        assertTrue(entry.enabled());
        assertEquals(1f, entry.resolutionScale());
    }

    @Test
    void customShaderOverloadAndLegacyMarkerAreSafe() {
        Shader shader = testShader("grade");
        Effects.custom(shader);
        assertEquals(1, Effects.postChain().size());

        // Legacy marker implementations have no Shader; they still register as opaque
        // stack state but must not add a stage the renderer cannot execute.
        Effects.custom(new Effects.PostShader() { });
        assertEquals(1, Effects.postChain().size());
    }

    /** Uses the existing test seam on Shader so no native compiler is required. */
    private static Shader testShader(String name) {
        try {
            Method factory = Shader.class.getDeclaredMethod("createForTest",
                    String.class, ShaderKind.class, String.class, byte[].class, Collection.class);
            factory.setAccessible(true);
            byte[] minimalSpirv = {3, 2, 0x23, 7, 0, 0, 0, 1};
            Shader shader = (Shader) factory.invoke(null, name, ShaderKind.POST,
                    "layout(location=0) in vec2 vUV; layout(location=0) out vec4 outColor;",
                    minimalSpirv, List.of());
            assertNotNull(shader);
            return shader;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Shader test seam unavailable", e);
        }
    }
}

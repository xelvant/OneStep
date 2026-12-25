package onestep.shader;

import onestep.core.GameException;
import onestep.internal.shader.ParamLayout;
import onestep.internal.shader.PipelineCacheStore;
import onestep.internal.shader.SpirvCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ShaderCacheTests {

    private static final String GLSL = "#version 450\nlayout(location=0) out vec4 o;\nvoid main(){o=vec4(1);}\n";

    @Test
    void cacheKeyChangesWhenIncludeChanges(@TempDir Path temp) throws Exception {
        Path root = temp.resolve("src");
        Files.createDirectories(root);
        Path include = root.resolve("custom.glsl");
        Files.writeString(include, "const float K = 1.0;\n");
        String source = "#version 450\n#include \"custom.glsl\"\nvoid main(){}\n";
        SpirvCache cache = new SpirvCache(temp.resolve("cache"), root);

        String first = cache.keyFor(source, ShaderKind.FROM_GLSL, "test", "1");
        Files.writeString(include, "const float K = 2.0;\n");
        String second = cache.keyFor(source, ShaderKind.FROM_GLSL, "test", "1");

        assertNotEquals(first, second, "include contents must participate in the key");
        assertEquals(second, cache.keyFor(source, ShaderKind.FROM_GLSL, "test", "1", root),
                "key generation must be deterministic");
    }

    @Test
    void corruptCacheEntryIsDiscarded(@TempDir Path temp) throws Exception {
        SpirvCache cache = new SpirvCache(temp.resolve("cache"), temp.resolve("src"));
        AtomicInteger compiles = new AtomicInteger();
        String compiler = "test";
        String version = "1";
        var supplier = (java.util.function.Supplier<ShaderCompiler.Result>) () -> {
            compiles.incrementAndGet();
            return ShaderCompiler.Result.success(fakeSpirv(), 1L);
        };

        byte[] first = cache.getOrCompile(GLSL, ShaderKind.FROM_GLSL, "cacheTest", compiler, version, supplier);
        assertTrue(ShaderCompiler.Result.hasSpirvMagic(first));
        assertEquals(1, compiles.get());

        String key = cache.keyFor(GLSL, ShaderKind.FROM_GLSL, compiler, version);
        Files.write(cache.directory().resolve(key + ".spv"), new byte[]{1, 2, 3});

        byte[] second = cache.getOrCompile(GLSL, ShaderKind.FROM_GLSL, "cacheTest", compiler, version, supplier);
        assertArrayEquals(first, second);
        assertEquals(2, compiles.get(), "corrupt cache file must trigger a recompile");
        assertTrue(cache.stats().contains("invalidated=1"), cache.stats());
    }

    @Test
    void paramLayoutUsesStd430OffsetsWithPadding() {
        Map<String, Object> types = new LinkedHashMap<>();
        types.put("roughness", "FLOAT");
        types.put("metallic", "FLOAT");
        types.put("tint", "VEC3");
        types.put("emissive", "COLOR");
        types.put("mode", "INT");
        types.put("enabled", "BOOL");
        types.put("normalTexture", "SAMPLER2D");

        ParamLayout layout = ParamLayout.computeTypes(types);
        assertEquals(0, layout.offset("roughness"));
        assertEquals(4, layout.offset("metallic"));
        assertEquals(16, layout.offset("tint"));
        assertEquals(32, layout.offset("emissive"));
        assertEquals(48, layout.offset("mode"));
        assertEquals(52, layout.offset("enabled"));
        assertEquals(-1, layout.offset("normalTexture"), "textures are descriptors");
        assertEquals(64, layout.size());

        String description = layout.describe();
        assertTrue(description.contains("padding 8 bytes"), description);
        assertTrue(description.contains("no SSBO space"), description);
        assertEquals(4, ParamLayout.sizeOf(float.class));
        assertEquals(16, ParamLayout.sizeOf("vec3"));
        assertEquals(16, ParamLayout.sizeOf("vec4"));
        assertEquals(0, ParamLayout.sizeOf("sampler2D"));
    }

    @Test
    void pipelineCacheHeaderValidatesDeviceAndCrc() {
        UUID device = UUID.fromString("12345678-1234-5678-9abc-def012345678");
        UUID foreign = UUID.fromString("abcdef01-2345-6789-abcd-ef0123456789");
        byte[] payload = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
        byte[] wrapped = PipelineCacheStore.wrap(payload, device);

        assertArrayEquals(payload, PipelineCacheStore.payload(wrapped, device));
        assertNull(PipelineCacheStore.payload(wrapped, foreign), "foreign device cache must be rejected");
        byte[] corrupt = wrapped.clone();
        corrupt[corrupt.length - 1] ^= 0x40;
        assertNull(PipelineCacheStore.payload(corrupt, device), "CRC mismatch must be rejected");
        assertNull(PipelineCacheStore.payload(new byte[]{1, 2, 3}, device), "short header must be rejected");

        PipelineCacheStore store = new PipelineCacheStore(java.nio.file.Path.of("build", "m5", "test-pipeline-cache.bin"));
        assertTrue(store.stats().contains("PipelineCacheStore"));
        assertEquals(0L, store.create(null, device), "headless create is a no-op");
        assertDoesNotThrow(() -> store.save(null, 0L, device));
    }

    @Test
    void setParamSuggestsClosestName() {
        Shader shader = Shader.createForTest("material", ShaderKind.FROM_GLSL, GLSL,
                fakeSpirv(), List.of("roughness", "metallic"));

        GameException unknown = assertThrows(GameException.class, () -> shader.setParam("roughnes", 0.5f));
        assertTrue(unknown.getMessage().contains("did you mean roughness"), unknown.getMessage());

        assertThrows(GameException.class, () -> shader.setParam("roughness", "not-a-number"));
        shader.setParam("roughness", 0.7f);
        assertEquals(0.7f, shader.paramValue("roughness"));
    }

    private static byte[] fakeSpirv() {
        ByteBuffer buffer = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(0x07230203);
        buffer.putInt(0x00010000);
        buffer.putInt(0); // generator
        buffer.putInt(1); // bound
        buffer.putInt(0); // schema
        return buffer.array();
    }
}

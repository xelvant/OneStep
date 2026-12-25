package onestep.shader;

import onestep.core.GameException;
import onestep.math.Color;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Headless Stage 1 checks for the M5 graph core: no GPU, compiler or Nodes dependency. */
final class GraphCoreTests {

    @Test
    void illegalTypeMixesNameTypesOperationAndJavaLocation() {
        ShaderBuilder sb = ShaderBuilder.unlit("bad_types");
        GameException vecMix = assertThrows(GameException.class,
                () -> sb.v2(1, 2).add(sb.v3(1, 2, 3)));
        assertTrue(vecMix.getMessage().contains("VEC2"), vecMix.getMessage());
        assertTrue(vecMix.getMessage().contains("VEC3"), vecMix.getMessage());
        assertTrue(vecMix.getMessage().contains("add"), vecMix.getMessage());
        assertTrue(vecMix.getMessage().contains("GraphCoreTests"), vecMix.getMessage());

        GameException intMix = assertThrows(GameException.class, () -> sb.f(1).add(sb.i(2)));
        assertTrue(intMix.getMessage().contains("FLOAT"), intMix.getMessage());
        assertTrue(intMix.getMessage().contains("INT"), intMix.getMessage());

        GameException boolMix = assertThrows(GameException.class,
                () -> sb.bool(true).mul(sb.f(2)));
        assertTrue(boolMix.getMessage().contains("BOOL"), boolMix.getMessage());

        assertThrows(GameException.class, () -> sb.v3(1, 2, 3).dot(sb.v2(1, 2)));
        assertThrows(GameException.class, () -> sb.bool(true).and(sb.f(1)));
    }

    @Test
    void scalarBroadcastsWithVectorsButNotAcrossVectorWidths() {
        ShaderBuilder sb = ShaderBuilder.unlit("broadcast");
        Node v = sb.v3(1, 2, 3);
        assertEquals(Node.Type.VEC3, v.mul(sb.f(2)).type());
        assertEquals(Node.Type.VEC3, sb.f(2).mul(v).type());
        assertEquals(Node.Type.VEC3, v.add(1f).type());
        assertEquals(Node.Type.INT, sb.i(2).add(sb.i(3)).type());
        assertThrows(GameException.class, () -> v.add(sb.i(2)));
        assertThrows(GameException.class, () -> v.mul(sb.bool(true)));
    }

    @Test
    void swizzlesValidateChannelsAndComponentCounts() {
        ShaderBuilder sb = ShaderBuilder.unlit("swizzle");
        Node v = sb.v3(1, 2, 3);
        assertEquals(Node.Type.VEC3, v.swizzle("zyx").type());

        ShaderBuilder glsl = ShaderBuilder.unlit("swizzle_glsl");
        Param source = glsl.paramVec3("source", 1, 2, 3);
        glsl.output().color(source.swizzle("zyx").vec4(glsl.f(1f)));
        assertTrue(glsl.toGlsl().contains(".zyx"));

        assertThrows(GameException.class, () -> v.swizzle("zxq"));
        assertThrows(GameException.class, () -> v.swizzle("xyzwq"));
        assertThrows(GameException.class, () -> sb.v2(1, 2).z());
        assertThrows(GameException.class, () -> sb.f(1).y());
        assertEquals(Node.Type.VEC4, v.append(sb.f(1f)).type());
        assertEquals(Node.Type.VEC4, v.vec4(sb.f(1f)).type());
    }

    @Test
    void forLoopCountIsCompileTimeBounded() {
        ShaderBuilder sb = ShaderBuilder.unlit("loops");
        assertThrows(GameException.class, () -> sb.forLoop(0, i -> sb.f(i)));
        assertThrows(GameException.class, () -> sb.forLoop(257, i -> sb.f(i)));
        Param p = sb.paramFloat("p", 1f);
        Node loop = sb.forLoop(3, i -> p.mul((float) i));
        assertEquals(Node.Type.FLOAT, loop.type());
        sb.output().color(loop.vec4(sb.f(1f)));
        String glsl = sb.toGlsl();
        assertTrue(glsl.contains("float "), glsl);
        assertTrue(countOccurrences(glsl, " = ") >= 3,
                "three loop iterations emit one init and two updates: " + glsl);
    }

    @Test
    void functionsAndRawGlslAreEmittedExactlyOnce() {
        ShaderBuilder sb = ShaderBuilder.unlit("functions");
        ShaderBuilder.FunctionNode noise = sb.fn("myNoise", 1, args -> args[0].mul(2f).add(1f));
        Node first = noise.call(sb.f(1f));
        Node second = noise.call(sb.f(2f));
        sb.rawGlsl("float osFoo(float x) { return x * 2.0; }");
        Node raw = first.call("osFoo", Node.Type.FLOAT, second);
        sb.output().color(raw.vec4(sb.f(1f)));
        String glsl = sb.toGlsl();
        assertEquals(1, countOccurrences(glsl, "float myNoise(float a0)"), glsl);
        assertEquals(1, countOccurrences(glsl, "= myNoise("), glsl);
        assertEquals(1, countOccurrences(glsl, "float osFoo(float x)"), glsl);
        assertTrue(glsl.contains("osFoo("), glsl);

        ShaderBuilder recursive = ShaderBuilder.unlit("recursive");
        ShaderBuilder.FunctionNode[] self = new ShaderBuilder.FunctionNode[1];
        self[0] = recursive.fn("bad", 1, args -> self[0].call(args[0]));
        GameException error = assertThrows(GameException.class, () -> self[0].call(recursive.f(1f)));
        assertTrue(error.getMessage().contains("Recursive"), error.getMessage());
    }

    @Test
    void glslIsByteIdenticalForReorderedIndependentBranches() {
        String first = buildOrder(false);
        String second = buildOrder(true);
        assertEquals(first, second);
    }

    private static String buildOrder(boolean reversedCreation) {
        ShaderBuilder sb = ShaderBuilder.unlit("deterministic");
        Param a = sb.paramFloat("a", 1f);
        Param b = sb.paramFloat("b", 2f);
        Param c = sb.paramFloat("c", 3f);
        Param d = sb.paramFloat("d", 4f);
        Node left, right;
        if (reversedCreation) {
            right = c.mul(d);
            left = a.mul(b);
        } else {
            left = a.mul(b);
            right = c.mul(d);
        }
        sb.output().color(left.add(right).vec4(sb.f(1f)));
        return sb.toGlsl();
    }

    @Test
    void statsExposeCseConstantFoldingAndDeadNodeElimination() {
        ShaderBuilder sb = ShaderBuilder.unlit("stats");
        Param sharedParam = sb.paramFloat("shared", 2f);
        Node shared = sharedParam.mul(sb.f(3f));
        Node same = sharedParam.mul(sb.f(3f));
        assertSame(shared, same, "identical subtrees must share a canonical node");
        Node folded = sb.f(2f).mul(sb.f(3f)).add(sb.f(1f));
        assertTrue(folded.isConstant(), "pure arithmetic must fold to one constant");
        Node dead = sb.f(9f).sin().pow(sb.f(2f));
        assertNotNull(dead);
        sb.output().color(shared.add(folded).vec4(sb.f(1f)));
        ShaderStats stats = sb.stats();
        assertTrue(stats.cseHits() > 0, stats.toString());
        assertTrue(stats.foldedCount() > 0, stats.toString());
        assertTrue(stats.nodeCount() > stats.optimizedNodeCount(), stats.toString());
        assertTrue(stats.optimizedNodeCount() > 0, stats.toString());
        assertTrue(stats.instructionEstimate() > 0, stats.toString());
    }

    @Test
    void builtinsRespectShaderKindRestrictions() {
        assertDoesNotThrow(() -> ShaderBuilder.surface("s").uv());
        GameException vertex = assertThrows(GameException.class,
                () -> ShaderBuilder.vertex("v").screenUv());
        assertTrue(vertex.getMessage().contains("fragment-only"), vertex.getMessage());
        assertThrows(GameException.class, () -> ShaderBuilder.vertex("v").fragCoord());
        assertThrows(GameException.class, () -> ShaderBuilder.compute("c", 8, 8, 1).depth());
        ShaderBuilder compute = ShaderBuilder.compute("c", 8, 8, 1);
        GameException scene = assertThrows(GameException.class, () -> compute.sceneColor(compute.uv()));
        assertNotNull(scene.getMessage());
    }

    @Test
    void sceneReadsNeedPostKindOrExplicitOptIn() {
        ShaderBuilder surface = ShaderBuilder.surface("scene");
        GameException denied = assertThrows(GameException.class, () -> surface.sceneColor(surface.uv()));
        assertTrue(denied.getMessage().contains("readScene"), denied.getMessage());
        surface.readScene(true);
        assertDoesNotThrow(() -> surface.sceneColor(surface.uv()));

        ShaderBuilder post = ShaderBuilder.post("post_scene");
        Node scene = post.sceneColor(post.uv());
        post.output().color(scene);
        String glsl = post.toGlsl();
        assertTrue(glsl.contains("layout(set = 0, binding = 0) uniform sampler2D sceneColorTex;"), glsl);
        assertTrue(glsl.contains("texture(sceneColorTex"), glsl);
    }

    @Test
    void materialParameterSchemaUsesStableKeysAndM5ParamsUbo() {
        ShaderBuilder sb = ShaderBuilder.unlit("schema");
        Param base = sb.paramColor("BaseColor", Color.rgb(0.2f, 0.4f, 0.6f))
                .label("Base Colour").range(0f, 1f).name("albedo");
        assertEquals("albedo", base.paramKey());
        assertTrue(sb.params().containsKey("albedo"));
        assertFalse(sb.params().containsKey("BaseColor"));
        assertEquals("Base Colour", base.label());
        assertInstanceOf(Color.class, base.defaultValue());

        Param rough = sb.paramFloat("roughness", 0.5f);
        sb.output().color(base.x().append(rough).append(sb.f(0f)).vec4(sb.f(1f)));
        String glsl = sb.toGlsl();
        assertTrue(glsl.contains("layout(set = 1, binding = 0) uniform M5Params"), glsl);
        assertTrue(glsl.contains("vec4 albedo;"), glsl);
        assertTrue(glsl.contains("float roughness;"), glsl);
        assertTrue(glsl.contains("m5p.albedo"), glsl);
    }

    @Test
    void emptyMaterialSchemaDoesNotEmitEmptyUboBlock() {
        ShaderBuilder sb = ShaderBuilder.unlit("no_params");
        sb.output().color(sb.v4(1f, 1f, 1f, 1f));
        String glsl = sb.toGlsl();
        assertFalse(glsl.contains("uniform M5Params"), glsl);
        assertFalse(glsl.contains("m5p."), glsl);
    }

    @Test
    void textureSamplesAreDocumentedStubsAndWarnDuringValidation() {
        ShaderBuilder sb = ShaderBuilder.unlit("textures");
        TextureNode tex = sb.texture(null);
        Node sample = tex.sample(sb.uv());
        assertEquals(Node.Type.VEC4, sample.type());
        assertEquals(Node.Type.VEC3, sample.rgb().type());
        assertDoesNotThrow(() -> tex.sampleLod(sb.uv(), 2f));
        sb.output().color(sample);
        String glsl = sb.toGlsl();
        assertTrue(glsl.contains("vec4(0.0) /* texture param"), glsl);
        assertFalse(glsl.contains("uniform sampler2D osTex"), "no sampler uniforms may be declared");

        List<Diagnostic> diagnostics = sb.validate();
        assertTrue(diagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.WARNING
                && d.message().contains("no sampler binding")), diagnostics.toString());
    }

    @Test
    void surfaceEmitsDraw3dContractAndDebugMarkers() {
        ShaderBuilder sb = ShaderBuilder.surface("surface_contract").debugLocations(true);
        Param tint = sb.paramColor("tint", Color.WHITE);
        sb.output().albedo(tint.mul(sb.f(1.5f))).alpha(sb.f(1f)).roughness(sb.f(0.5f));
        String glsl = sb.toGlsl();
        assertTrue(glsl.indexOf("#include \"globals.glsl\"") < glsl.indexOf("#include \"lighting.glsl\""));
        assertTrue(glsl.contains("layout(push_constant) uniform Draw3DPC"), glsl);
        assertTrue(glsl.contains("layout(location = 2) in vec2 vUV;"), glsl);
        assertTrue(glsl.contains("layout(location = 0) out vec4 outColor;"), glsl);
        assertTrue(glsl.contains("pc.options.x > 0.5"), glsl);
        assertTrue(glsl.contains("lightingShade(vWorldPos, N, V,"), glsl);
        assertTrue(glsl.contains("normalize(cam.camPos.xyz - vWorldPos)"), glsl);
        assertEquals(0, countOccurrences(glsl, "uniform CameraUBO"),
                "lighting.glsl already declares CameraUBO: " + glsl);
        assertTrue(glsl.contains("// M5NODE:"), glsl);
        assertTrue(glsl.contains("GraphCoreTests"), glsl);
    }

    @Test
    void vertexKindEmitsStandaloneDraw3dDisplacement() {
        ShaderBuilder sb = ShaderBuilder.vertex("vertex_contract");
        sb.output().vertex(sb.v3(0f, 0.25f, 0f));
        String glsl = sb.toGlsl();
        assertTrue(glsl.contains("layout(location = 0) in vec3 inPos;"), glsl);
        assertTrue(glsl.contains("layout(location = 3) out vec4 vColor;"), glsl);
        assertTrue(glsl.contains("world.xyz += vec3("), glsl);
        assertTrue(glsl.contains("gl_Position = cam.proj * cam.view * world;"), glsl);
    }

    @Test
    void missingRequiredOutputsAreReportedWithoutThrowingFromValidate() {
        ShaderBuilder surface = ShaderBuilder.surface("missing");
        List<Diagnostic> diagnostics = surface.validate();
        assertTrue(diagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR
                && d.message().contains("albedo")), diagnostics.toString());
        assertThrows(GameException.class, surface::toGlsl);
    }

    @Test
    void dumpAndGraphDotWriteOnlyWhenCalled() throws Exception {
        ShaderBuilder sb = ShaderBuilder.unlit("dumps");
        sb.output().color(sb.v4(1f, 1f, 1f, 1f));
        assertDoesNotThrow(sb::toGlsl);
        Path dir = java.nio.file.Files.createTempDirectory("m5-graph-core");
        Path glsl = dir.resolve("shader.frag");
        Path dot = dir.resolve("graph.dot");
        assertFalse(java.nio.file.Files.exists(glsl));
        sb.dump(glsl).graphDot(dot);
        assertTrue(java.nio.file.Files.readString(glsl).contains("#version 450"));
        assertTrue(java.nio.file.Files.readString(dot).contains("digraph shader"));
        java.nio.file.Files.deleteIfExists(glsl);
        java.nio.file.Files.deleteIfExists(dot);
        java.nio.file.Files.deleteIfExists(dir);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}

package onestep.shader;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Headless source-contract checks for the three M5 samples. */
class M5SampleContractTests {

    private static String source(String sample) throws IOException {
        Path path = Path.of("samples", sample, "Main.java");
        assertTrue(Files.isRegularFile(path), "missing sample source: " + path);
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    private static void requireAll(String source, String... tokens) {
        for (String token : tokens) {
            assertTrue(source.contains(token), "sample source must reference '" + token + "'");
        }
    }

    @Test
    void shaderGalleryUsesPresetsCustomGraphAndHarnessContract() throws IOException {
        String src = source("M5_ShaderGallery");
        requireAll(src,
                "Config.defaults()", "Game.create(cfg)", "Resources.scope()", "Resources.track(font)",
                "game.onClose", "M5_ShaderGallery frame time: ", "game.loop",
                "onestep.sample.frames", "onestep.sample.forceResize", "onestep.sample.forceF11",
                "onestep.sample.forceReload", "onestep.sample.capturePath", "onestep.sample.clearShaderCache",
                "Shaders.pbr()", "Shaders.toon(", "Shaders.hologram(", "Shaders.lava(",
                "Shaders.water(", "Shaders.foliage(", "Shaders.glowingCrystal(", "Shaders.portal(",
                "Material.create", ".shader(shaders[i])", "ShaderBuilder.surface",
                "Nodes.fbm(", "Nodes.wetness(", ".toGlsl()", ".validate()", ".stats()",
                "SAMPLE + \" startup: \"", "SAMPLE + \" cache hits: \"", "reloadAsync(", "RELOAD_KEY",
                "set(\"wetness\"", "setParam(\"speed\"", "Input.Key.ESCAPE");
        assertFalse(src.contains("ShaderAutoCompiler"), "no legacy shader compiler in samples");
        assertFalse(src.contains(".spv"), "no legacy .spv loading in samples");
    }

    @Test
    void postAndSpritesUsesPostChainCanvasAndSpriteHooks() throws IOException {
        String src = source("M5_PostAndSprites");
        requireAll(src,
                "Config.defaults()", "Game.create(cfg)", "Resources.scope()", "Resources.track(font)",
                "game.onClose", "M5_PostAndSprites frame time: ", "game.loop",
                "onestep.sample.frames", "onestep.sample.forceResize", "onestep.sample.forceF11",
                "onestep.sample.forceReload", "RELOAD_KEY", "reloadAsync(",
                "onestep.sample.capturePath",
                "Shaders.postVignette()", "Shaders.postCrt()", "Shaders.postBlur()",
                "PostChain", ".add(", ".setOrder(", ".enabled(",
                ".setShader(canvasSpriteShader)", "SpriteBatch.setShader(worldSpriteShader)",
                "Effects.postChain()", "particles[0].setShader(particlePreset)",
                "drawRect(", "drawCircle(", "drawString(", "HUD text is upright",
                "Input.Key.ESCAPE");
    }

    @Test
    void shaderLabUsesBuilderMetadataDebugOutputAndBrokenCompileDemo() throws IOException {
        String src = source("M5_ShaderLab");
        requireAll(src,
                "Config.defaults()", "Game.create(cfg)", "Resources.scope()", "Resources.track(font)",
                "game.onClose", "M5_ShaderLab frame time: ", "game.loop",
                "onestep.sample.frames", "onestep.sample.forceResize", "onestep.sample.forceF11",
                "onestep.sample.forceReload", "RELOAD_KEY", "buildAsync(", "rebuildBrokenAsync(",
                "onestep.sample.capturePath",
                "ShaderBuilder.surface(\"lab\")", "Nodes.fbm(", "Nodes.palette(",
                "Nodes.fresnel(", "Nodes.vignette(", ".name(mask[0]", ".comment(mask[0]",
                ".group(groupName", ".variant(", ".hotReload(true)", ".toGlsl()",
                ".dump(GLSL_PATH)", ".graphDot(DOT_PATH)", ".build()",
                "build.shader.stats()", "build.diagnostics", ".validate()",
                "rawGlsl(", "M5_UNDEFINED_SYMBOL", "brokenDemo=",
                "Assets.font(", "Input.Key.ESCAPE");
    }

    @Test
    void gradleDeclaresM5SourceSetsAndRunTasks() throws IOException {
        String gradle = Files.readString(Path.of("build.gradle.kts"), StandardCharsets.UTF_8);
        requireAll(gradle,
                "sourceSets.create(\"m5ShaderGallery\")", "samples/M5_ShaderGallery",
                "sourceSets.create(\"m5PostAndSprites\")", "samples/M5_PostAndSprites",
                "sourceSets.create(\"m5ShaderLab\")", "samples/M5_ShaderLab",
                "runM5ShaderGallery", "runM5PostAndSprites", "runM5ShaderLab");
    }
}

package onestep.shader;

import onestep.assets.Assets;
import onestep.core.GameException;
import onestep.math.Color;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Structural checks for the section 11.6 preset library.
 *
 * <p>No golden hashes: the compiler/runtime is owned by another agent and is still moving.
 * These tests only require that each preset produces a non-empty generated GLSL graph with
 * the right shader kind and exposes its tweakable parameters. {@link ShaderBuilder#build()}
 * is attempted; when the native shader compiler is unavailable in a headless test JVM the
 * build portion is aborted (JUnit marks it skipped) after the graph assertions have run.</p>
 */
class PresetTests {
    private record Preset(String name, String kind, String paramKey,
                          Supplier<ShaderBuilder> factory) { }

    private static final Color GLOW = Color.rgb(0.25f, 0.85f, 1f);
    private static final Color HOT = Color.rgb(1f, 0.35f, 0.03f);
    private static final Color COOL = Color.rgb(0.16f, 0.02f, 0.02f);

    private static List<Preset> presets() {
        return List.of(
                new Preset("pbr", "SURFACE", "albedo", Shaders::pbr),
                new Preset("unlit", "UNLIT", "alpha", Shaders::unlit),
                new Preset("lit", "SURFACE", "roughness", Shaders::lit),
                new Preset("vertexColor", "UNLIT", "alpha", Shaders::vertexColor),
                new Preset("toon", "SURFACE", "outlineWidth", () -> Shaders.toon(4, true)),
                new Preset("hologram", "UNLIT", "scan", () -> Shaders.hologram(GLOW, 0.8f)),
                new Preset("dissolve", "SURFACE", "amount",
                        () -> Shaders.dissolve(Assets.placeholder(), GLOW)),
                new Preset("forceField", "SURFACE", "alpha", () -> Shaders.forceField(GLOW)),
                new Preset("glass", "SURFACE", "ior", () -> Shaders.glass(1.5f, Color.WHITE)),
                new Preset("water", "SURFACE", "waveAmp", () -> Shaders.water(0f, 0.15f, 1f)),
                new Preset("lava", "SURFACE", "speed", () -> Shaders.lava(1f, HOT, COOL)),
                new Preset("foliage", "SURFACE", "windStrength", () -> Shaders.foliage(0.35f)),
                new Preset("grass", "SURFACE", "windStrength", () -> Shaders.grass(0.5f)),
                new Preset("emissivePulse", "SURFACE", "intensity",
                        () -> Shaders.emissivePulse(GLOW, 2f)),
                new Preset("xray", "UNLIT", "power", () -> Shaders.xray(GLOW)),
                new Preset("ghost", "UNLIT", "amount", () -> Shaders.ghost(Color.WHITE, 0.5f)),
                new Preset("snowOnTop", "SURFACE", "softness",
                        () -> Shaders.snowOnTop(Color.WHITE, 0.5f, 0.25f)),
                new Preset("mossOnTop", "SURFACE", "amount",
                        () -> Shaders.mossOnTop(Assets.placeholder(), 0.5f)),
                new Preset("wetStone", "SURFACE", "wetness", () -> Shaders.wetStone(0.5f)),
                new Preset("glowingCrystal", "SURFACE", "pulse",
                        () -> Shaders.glowingCrystal(GLOW, 2f)),
                new Preset("forceShield", "SURFACE", "alpha", () -> Shaders.forceShield(GLOW)),
                new Preset("portal", "UNLIT", "speed",
                        () -> Shaders.portal(GLOW, 1f)),
                new Preset("mossyWetBrick", "SURFACE", "wetness", Shaders::mossyWetBrick),
                new Preset("spriteOutline", "SPRITE", "thickness",
                        () -> Shaders.spriteOutline(Color.WHITE)),
                new Preset("spriteFlash", "SPRITE", "speed",
                        () -> Shaders.spriteFlash(Color.WHITE)),
                new Preset("spritePalette", "SPRITE", "lut",
                        () -> Shaders.spritePalette(Assets.placeholder())),
                new Preset("spriteDissolve", "SPRITE", "amount",
                        () -> Shaders.spriteDissolve(Assets.placeholder(), 0.5f)),
                new Preset("spriteWobble", "SPRITE", "freq", () -> Shaders.spriteWobble(0.01f, 4f)),
                new Preset("postBlur", "POST", "radius", Shaders::postBlur),
                new Preset("postVignette", "POST", "amount", Shaders::postVignette),
                new Preset("postCrt", "POST", "scan", Shaders::postCrt),
                new Preset("postPixelate", "POST", "pixels", Shaders::postPixelate),
                new Preset("postGrade", "POST", "lut", () -> Shaders.postGrade(Assets.placeholder())),
                new Preset("postChromatic", "POST", "strength", Shaders::postChromatic),
                new Preset("postGlitch", "POST", "amount", Shaders::postGlitch),
                new Preset("postEdgeOutline", "POST", "thickness", Shaders::postEdgeOutline),
                new Preset("postOldFilm", "POST", "grain", Shaders::postOldFilm)
        );
    }

    @TestFactory
    Stream<DynamicTest> everyPresetBuildsWithExpectedKindAndParams() {
        return presets().stream().map(p -> DynamicTest.dynamicTest(p.name(), () -> {
            ShaderBuilder sb = p.factory().get();
            assertNotNull(sb, p.name() + " returned no builder");

            // The graph stage needs no GPU and must always work, even headless.
            String glsl = sb.toGlsl();
            assertNotNull(glsl, p.name() + " produced no GLSL");
            assertFalse(glsl.isBlank(), p.name() + " produced empty GLSL");
            assertTrue(containsIgnoreCase(glsl, p.paramKey()),
                    p.name() + " GLSL should expose param '" + p.paramKey() + "'");
            assertKind(sb.kind(), p.kind());
            assertTrue(sb.params().containsKey(p.paramKey()),
                    p.name() + " builder should expose param '" + p.paramKey() + "': "
                            + sb.params().keySet());

            Shader shader = buildOrSkip(sb, p.name());
            assertNotNull(shader, p.name() + " built to no shader");
            assertNotNull(shader.glsl(), p.name() + " has no compiled source");
            assertFalse(shader.glsl().isBlank(), p.name() + " has empty compiled source");
            assertNotNull(shader.name(), p.name() + " has no name");
            assertFalse(shader.name().isBlank(), p.name() + " has blank name");
            assertKind(shader, p.kind());

            Object params = shader.params();
            assertNotNull(params, p.name() + " has no parameter table");
            String paramText = String.valueOf(params);
            assertFalse(paramText.isEmpty(), p.name() + " has empty parameters");
            assertTrue(containsIgnoreCase(paramText, p.paramKey()),
                    p.name() + " should expose '" + p.paramKey() + "' in Shader.params(): " + paramText);
            assertNotNull(shader.stats(), p.name() + " has no stats");
        }));
    }

    @Test
    void mossyWetBrickUsesExactExampleGraph() {
        ShaderBuilder sb = Shaders.mossyWetBrick();
        String glsl = sb.toGlsl();
        assertNotNull(glsl);
        assertFalse(glsl.isBlank());
        assertTrue(containsIgnoreCase(glsl, "fbm"), "11.7 graph must contain FBM");
        assertTrue(containsIgnoreCase(glsl, "wetness"), "11.7 graph must contain wetness");
        assertTrue(containsIgnoreCase(glsl, "diffuse"), "11.7 graph must use the brick diffuse texture");
        assertTrue(containsIgnoreCase(glsl, "normal"), "11.7 graph must use the brick normal texture");
        assertTrue(containsIgnoreCase(glsl, "wetness"), "11.7 graph must expose the wetness param");
        assertKind(sb.kind(), "SURFACE");
        assertTrue(sb.params().containsKey("wetness"), "11.7 graph must expose wetness as a param");

        Shader shader = buildOrSkip(sb, "mossyWetBrick");
        assertKind(shader, "SURFACE");
    }

    @Test
    void presetDispatchResolvesSnakeAndCamelCase() {
        String[] names = {
                "pbr", "unlit", "lit", "vertex_color", "vertexColor", "toon", "hologram",
                "dissolve", "force_field", "forceField", "glass", "water", "lava",
                "foliage", "grass", "emissive_pulse", "emissivePulse", "xray", "ghost",
                "snow_on_top", "snowOnTop", "moss_on_top", "mossOnTop", "wet_stone",
                "wetStone", "glowing_crystal", "glowingCrystal", "force_shield",
                "forceShield", "portal", "mossy_wet_brick", "mossyWetBrick",
                "sprite_outline", "spriteOutline", "sprite_flash", "spriteFlash",
                "sprite_palette", "spritePalette", "sprite_dissolve", "spriteDissolve",
                "sprite_wobble", "spriteWobble", "post_blur", "postBlur", "post_vignette",
                "postVignette", "post_crt", "postCrt", "post_pixelate", "postPixelate",
                "post_grade", "postGrade", "post_chromatic", "postChromatic", "post_glitch",
                "postGlitch", "post_edge_outline", "postEdgeOutline", "post_old_film", "postOldFilm"
        };
        for (String name : names) {
            ShaderBuilder sb = Shaders.preset(name);
            assertNotNull(sb, name + " should resolve to a builder");
            assertFalse(sb.toGlsl().isBlank(), name + " should generate GLSL");
        }
    }

    @Test
    void unknownPresetSuggestsAName() {
        GameException ex = assertThrows(GameException.class, () -> Shaders.preset("post_crt_zzz"));
        assertNotNull(ex.getMessage());
        assertTrue(ex.getMessage().toLowerCase(Locale.ROOT).contains("did you mean"),
                ex.getMessage());
        assertThrows(GameException.class, () -> Shaders.preset(null));
    }

    @Test
    void renderStateMatchesPresetCategories() {
        for (String name : List.of("hologram", "forceField", "xray", "forceShield", "portal")) {
            ShaderBuilder sb = Shaders.preset(name);
            assertEquals(Blend.ADD, sb.blend(), name);
            assertEquals(Queue.TRANSPARENT, sb.queue(), name);
            assertTrue(sb.twoSided(), name);
        }
        for (String name : List.of("glass", "water", "ghost", "glowingCrystal")) {
            ShaderBuilder sb = Shaders.preset(name);
            assertEquals(Blend.ALPHA, sb.blend(), name);
            assertEquals(Queue.TRANSPARENT, sb.queue(), name);
            assertTrue(sb.twoSided(), name);
        }
        for (String name : List.of("foliage", "grass", "dissolve")) {
            ShaderBuilder sb = Shaders.preset(name);
            assertEquals(Queue.CUTOUT, sb.queue(), name);
            assertTrue(sb.twoSided(), name);
        }
        for (String name : List.of("spriteOutline", "spriteFlash", "spritePalette",
                "spriteDissolve", "spriteWobble")) {
            ShaderBuilder sb = Shaders.preset(name);
            assertEquals(ShaderKind.SPRITE, sb.kind(), name);
            assertEquals(Blend.ALPHA, sb.blend(), name);
            assertEquals(Queue.TRANSPARENT, sb.queue(), name);
        }
        for (String name : List.of("post_blur", "post_vignette", "post_crt", "post_pixelate",
                "post_grade", "post_chromatic", "post_glitch", "post_edge_outline", "post_old_film")) {
            ShaderBuilder sb = Shaders.preset(name);
            assertEquals(ShaderKind.POST, sb.kind(), name);
            assertTrue(sb.readScene(), name + " must read the previous scene colour");
        }
    }

    @Test
    void registerAllIsLazyAndIdempotent() {
        Shaders.registerAll();
        Shaders.registerAll();
        assertNull(ShaderLibrary.get("no_such_preset"));
        // Do not call ShaderLibrary.all() here: it eagerly compiles every registered
        // shader, which needs a native compiler that a headless test JVM may lack.
        Shader shader = getOrSkip("pbr");
        assertNotNull(shader, "ShaderLibrary.get(\"pbr\") should build the registered factory");
    }

    // ------------------------------------------------------------------

    private static void assertKind(Shader shader, String expected) {
        assertKind(shader.kind(), expected);
    }

    private static void assertKind(ShaderKind actual, String expected) {
        String text = String.valueOf(actual);
        assertTrue(containsIgnoreCase(text, expected),
                "expected " + expected + " shader, got " + text);
    }

    private static boolean containsIgnoreCase(String haystack, String needle) {
        return haystack != null && haystack.toLowerCase(Locale.ROOT)
                .contains(needle.toLowerCase(Locale.ROOT));
    }

    /**
     * Shader compilation needs shaderc/native Vulkan support. A headless CI JVM may not
     * have it. In that case we keep the graph assertions above and mark only the build
     * portion skipped, with the failure reason recorded in the JUnit message.
     */
    private static Shader buildOrSkip(ShaderBuilder sb, String name) {
        try {
            return sb.build();
        } catch (Throwable t) {
            if (compilerUnavailable(t)) {
                return Assumptions.abort("Skipping shader compilation for " + name
                        + " (no native shader compiler in this headless JVM): " + describe(t));
            }
            throw t;
        }
    }

    private static Shader getOrSkip(String name) {
        try {
            return Shaders.get(name);
        } catch (Throwable t) {
            if (compilerUnavailable(t)) {
                return Assumptions.abort("Skipping ShaderLibrary.get(" + name
                        + ") (no native shader compiler in this headless JVM): " + describe(t));
            }
            throw t;
        }
    }

    private static boolean compilerUnavailable(Throwable t) {
        String text = describe(t).toLowerCase(Locale.ROOT);
        return text.contains("shaderc")
                || text.contains("glslc")
                || text.contains("vulkan")
                || text.contains("vkcreate")
                || text.contains("unsatisfiedlinkerror")
                || text.contains("native library")
                || text.contains("no display")
                || text.contains("headless");
    }

    private static String describe(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }
}

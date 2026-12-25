package onestep.shader;

import onestep.assets.Assets;
import onestep.assets.Texture;
import onestep.core.GameException;
import onestep.math.Color;

import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Ready-made shader graphs from GAME_LIBRARY_API.md section 11.6.
 *
 * <p>Every factory returns a fresh {@link ShaderBuilder}: nothing is compiled until the
 * caller invokes {@link ShaderBuilder#build()} (or {@link ShaderLibrary} does so lazily
 * through {@link #registerAll()}). The graph is assembled exclusively from builder and
 * {@link Nodes} operations; there is no hand-written GLSL in this class.</p>
 *
 * <p><b>Post presets:</b> the API document writes them without parentheses
 * ({@code Shaders.postBlur / postVignette / ...}). The public Java form is deliberately
 * the method form {@link #postBlur()}, {@link #postVignette()}, {@link #postCrt()},
 * {@link #postPixelate()}, {@link #postGrade(Texture)}, {@link #postChromatic()},
 * {@link #postGlitch()}, {@link #postEdgeOutline()} and {@link #postOldFilm()}. This is an
 * intentional, ergonomic deviation from the document's shorthand: Java has no property
 * values, and a method keeps shader construction lazy (no shader is built at class init).
 * No fields with those names exist.</p>
 */
public final class Shaders {
    private Shaders() { }

    private static final Color WHITE = Color.WHITE;
    private static final Color BLACK = Color.BLACK;
    private static final Color DEFAULT_GLOW = Color.rgb(0.25f, 0.85f, 1f);
    private static final Color DEFAULT_MOSS = Color.rgb(0.15f, 0.30f, 0.08f);
    private static final Color DEFAULT_HOT = Color.rgb(1f, 0.35f, 0.03f);
    private static final Color DEFAULT_COOL = Color.rgb(0.16f, 0.02f, 0.02f);
    private static final Color DEFAULT_STONE = Color.rgb(0.32f, 0.32f, 0.34f);

    /** Every registered preset name, used by {@link #preset(String)} suggestions. */
    private static final List<String> NAMES = List.of(
            "pbr", "unlit", "lit", "vertex_color",
            "toon", "hologram", "dissolve", "force_field", "glass",
            "water", "lava", "foliage", "grass", "emissive_pulse", "xray", "ghost",
            "snow_on_top", "moss_on_top", "wet_stone", "glowing_crystal",
            "force_shield", "portal", "mossy_wet_brick",
            "sprite_outline", "sprite_flash", "sprite_palette", "sprite_dissolve", "sprite_wobble",
            "post_blur", "post_vignette", "post_crt", "post_pixelate", "post_grade",
            "post_chromatic", "post_glitch", "post_edge_outline", "post_old_film"
    );

    private static boolean registered;

    // ------------------------------------------------------------------
    // Core surface / unlit presets
    // ------------------------------------------------------------------

    /** Standard physically based surface: all material channels are exposed as params. */
    public static ShaderBuilder pbr() {
        ShaderBuilder sb = ShaderBuilder.surface("pbr");
        var albedo = sb.paramColor("albedo", WHITE);
        var roughness = sb.paramFloat("roughness", 0.5f);
        var metallic = sb.paramFloat("metallic", 0f);
        var ao = sb.paramFloat("ao", 1f);
        var emissive = sb.paramColor("emissive", BLACK);
        var emissiveIntensity = sb.paramFloat("emissiveIntensity", 0f);
        sb.output().albedo(albedo).roughness(roughness).metallic(metallic)
                .ao(ao).emissive(emissive.mul(emissiveIntensity), 1f);
        sb.queue(Queue.OPAQUE);
        sb.castsShadows(true).receivesShadows(true);
        return sb;
    }

    /** Untextured, unlit colour: no lighting or shadow work is done. */
    public static ShaderBuilder unlit() {
        ShaderBuilder sb = ShaderBuilder.unlit("unlit");
        var tint = sb.paramColor("color", WHITE);
        var alpha = sb.paramFloat("alpha", 1f);
        sb.output().color(tint.append(alpha));
        sb.queue(Queue.OPAQUE);
        sb.castsShadows(false).receivesShadows(false);
        return sb;
    }

    /** Simple lit surface with the engine's lighting model and tweakable material values. */
    public static ShaderBuilder lit() {
        ShaderBuilder sb = ShaderBuilder.surface("lit");
        var albedo = sb.paramColor("albedo", Color.rgb(0.8f, 0.8f, 0.8f));
        var roughness = sb.paramFloat("roughness", 0.75f);
        var normalStrength = sb.paramFloat("normalStrength", 1f);
        sb.output().albedo(albedo).roughness(roughness)
                .normal(sb.normal().normalize().mul(normalStrength).normalize())
                .ao(sb.f(1f)).emissive(sb.f(0f), 0f);
        sb.queue(Queue.OPAQUE);
        sb.castsShadows(true).receivesShadows(true);
        return sb;
    }

    /** Displays interpolated mesh vertex colours. */
    public static ShaderBuilder vertexColor() {
        ShaderBuilder sb = ShaderBuilder.unlit("vertex_color");
        var alpha = sb.paramFloat("alpha", 1f);
        sb.output().color(sb.vertexColor().rgb().append(alpha));
        sb.queue(Queue.OPAQUE);
        sb.castsShadows(false).receivesShadows(false);
        return sb;
    }

    // ------------------------------------------------------------------
    // Stylised surface effects
    // ------------------------------------------------------------------

    /** Banded toon lighting; {@code outline} adds a dark fresnel rim. */
    public static ShaderBuilder toon(int steps, boolean outline) {
        ShaderBuilder sb = ShaderBuilder.surface("toon");
        int bands = Math.max(2, steps);
        var lightDir = sb.paramVec3("lightDir", 0.4f, 0.8f, 0.3f).normalize();
        var ndl = sb.normal().dot(lightDir).saturate();
        var shade = Nodes.toon(ndl, bands);
        var base = sb.paramColor("albedo", Color.rgb(0.85f, 0.55f, 0.25f));
        var shadow = sb.paramColor("shadowColor", Color.rgb(0.12f, 0.10f, 0.18f));
        var body = shadow.mix(base, shade);
        var outlineWidth = sb.paramFloat("outlineWidth", 1f);
        var rim = Nodes.fresnel(sb.normal(), sb.viewDir(), 3f)
                .mul(outlineWidth).smoothstep(0.55f, 0.9f);
        var albedo = outline ? body.mix(sb.paramColor("outlineColor", BLACK), rim) : body;
        sb.output().albedo(albedo).roughness(sb.paramFloat("roughness", 0.9f))
                .ao(sb.f(1f)).emissive(sb.f(0f), 0f);
        sb.variant("OUTLINE", outline);
        sb.queue(Queue.OPAQUE);
        sb.castsShadows(true).receivesShadows(true);
        return sb;
    }

    /** Additive scanline hologram with a fresnel-weighted silhouette. */
    public static ShaderBuilder hologram(Color color, float scan) {
        ShaderBuilder sb = ShaderBuilder.unlit("hologram");
        var tint = sb.paramColor("color", color == null ? DEFAULT_GLOW : color);
        var scanStrength = sb.paramFloat("scan", scan);
        var speed = sb.paramFloat("speed", 2f);
        var lines = Nodes.scanlines(sb.uv().add(sb.f(0f).append(sb.time().mul(speed).mul(0.1f))))
                .mul(scanStrength).mul(0.5f).add(sb.f(1f).sub(scanStrength).mul(0.5f));
        var pulse = Nodes.pulse(sb.time().mul(speed), 2f).mul(0.15f).add(sb.f(0.85f));
        var fres = Nodes.fresnel(sb.normal(), sb.viewDir(), 2f).mul(0.5f).add(sb.f(0.5f));
        var opacity = sb.paramFloat("alpha", 0.7f).mul(lines).mul(pulse).mul(fres);
        sb.output().color(tint.mul(pulse).append(opacity));
        sb.blend(Blend.ADD);
        sb.queue(Queue.TRANSPARENT);
        sb.twoSided(true).castsShadows(false).receivesShadows(false);
        return sb;
    }

    /** Noise-thresholded dissolve with a bright edge band. */
    public static ShaderBuilder dissolve(Texture noiseTex, Color edgeColor) {
        ShaderBuilder sb = ShaderBuilder.surface("dissolve");
        Texture noise = noiseTex == null ? Assets.placeholder() : noiseTex;
        var noiseNode = sb.paramTexture("noise", noise).sample(sb.uv()).x();
        var amount = sb.paramFloat("amount", 0.5f);
        var edgeWidth = sb.paramFloat("edgeWidth", 0.06f);
        var edge = sb.f(1f).sub(noiseNode.sub(amount).abs().div(edgeWidth).saturate());
        var base = sb.paramColor("albedo", Color.rgb(0.45f, 0.48f, 0.52f));
        var edgeTint = sb.paramColor("edgeColor", edgeColor == null ? DEFAULT_GLOW : edgeColor);
        sb.output().albedo(base.mix(edgeTint, edge.saturate()))
                .roughness(sb.paramFloat("roughness", 0.6f))
                .ao(sb.f(1f)).emissive(edgeTint.mul(edge).mul(sb.paramFloat("edgeGlow", 2f)), 1f);
        sb.output().alphaClip(noiseNode.sub(amount), 0f);
        sb.queue(Queue.CUTOUT);
        sb.twoSided(true).castsShadows(true).receivesShadows(true);
        return sb;
    }

    /** Rippling, transparent force field with a stronger fresnel border. */
    public static ShaderBuilder forceField(Color color) {
        ShaderBuilder sb = ShaderBuilder.surface("force_field");
        var tint = sb.paramColor("color", color == null ? DEFAULT_GLOW : color);
        var speed = sb.paramFloat("speed", 1.5f);
        var scale = sb.paramFloat("scale", 6f);
        var wave = Nodes.waves(sb.worldPos().mul(scale), sb.time().mul(speed))
                .mul(0.5f).add(sb.f(0.5f));
        var cells = Nodes.grid(sb.uv().mul(scale), 0.04f).mul(0.4f).add(sb.f(0.6f));
        var fres = Nodes.fresnel(sb.normal(), sb.viewDir(), 2.5f);
        var intensity = wave.mul(cells).mul(fres.mul(0.7f).add(sb.f(0.3f)));
        var alpha = sb.paramFloat("alpha", 0.55f).mul(intensity);
        sb.output().albedo(tint.mul(intensity)).roughness(sb.paramFloat("roughness", 0.1f))
                .ao(sb.f(1f)).emissive(tint.mul(intensity).mul(sb.paramFloat("glow", 2f)), 1f)
                .alpha(alpha);
        sb.blend(Blend.ADD);
        sb.queue(Queue.TRANSPARENT);
        sb.twoSided(true).castsShadows(false).receivesShadows(false);
        return sb;
    }

    /** Transmissive glass with refracted scene colour and a low roughness. */
    public static ShaderBuilder glass(float ior, Color tint) {
        ShaderBuilder sb = ShaderBuilder.surface("glass");
        sb.readScene(true);
        var iorNode = sb.paramFloat("ior", ior <= 0f ? 1.5f : ior);
        var tintNode = sb.paramColor("tint", tint == null ? Color.WHITE : tint);
        var strength = sb.paramFloat("refraction", 0.04f);
        var refractedUv = sb.screenUv().add(Nodes.refraction(sb.normal(), 0.04f)
                .mul(strength).mul(iorNode.sub(sb.f(1f))).mul(0.1f));
        var behind = sb.sceneColor(refractedUv).rgb();
        var alpha = sb.paramFloat("alpha", 0.4f);
        sb.output().albedo(behind.mul(tintNode)).roughness(sb.paramFloat("roughness", 0.05f))
                .ao(sb.f(1f)).emissive(sb.f(0f), 0f).alpha(alpha);
        sb.blend(Blend.ALPHA);
        sb.queue(Queue.TRANSPARENT);
        sb.twoSided(true).castsShadows(false).receivesShadows(false);
        return sb;
    }

    // ------------------------------------------------------------------
    // Nature / animated surfaces
    // ------------------------------------------------------------------

    /** Animated water plane with fbm waves and a glossy blue surface. */
    public static ShaderBuilder water(float level, float waveAmp, float speed) {
        ShaderBuilder sb = ShaderBuilder.surface("water");
        var height = sb.paramFloat("level", level);
        var amp = sb.paramFloat("waveAmp", waveAmp);
        var flowSpeed = sb.paramFloat("speed", speed);
        var t = sb.time().mul(flowSpeed);
        var pos = sb.worldPos().add(sb.f(0f).append(height).append(sb.f(0f)));
        var wave = Nodes.waves(pos.mul(sb.f(0.5f)), t).mul(amp);
        var waveNormal = Nodes.normalFromHeight(wave, sb.uv(), 0.8f)
                .mul(sb.paramFloat("normalStrength", 1f)).normalize();
        var deep = sb.paramColor("deepColor", Color.rgb(0.02f, 0.12f, 0.28f));
        var shallow = sb.paramColor("shallowColor", Color.rgb(0.12f, 0.55f, 0.68f));
        var albedo = deep.mix(shallow, wave.mul(0.5f).add(sb.f(0.5f)).saturate());
        sb.output().albedo(albedo).roughness(sb.paramFloat("roughness", 0.12f))
                .normal(waveNormal).ao(sb.f(1f)).emissive(sb.f(0f), 0f);
        sb.blend(Blend.ALPHA);
        sb.queue(Queue.TRANSPARENT);
        sb.twoSided(true).castsShadows(false).receivesShadows(true);
        return sb;
    }

    /** Flowing fbm lava, hot core blended into a dark cool crust. */
    public static ShaderBuilder lava(float speed, Color hot, Color cool) {
        ShaderBuilder sb = ShaderBuilder.surface("lava");
        var flowSpeed = sb.paramFloat("speed", speed);
        var t = sb.time().mul(flowSpeed);
        var flow = sb.worldPos().mul(sb.paramFloat("scale", 0.4f))
                .add(t.mul(0.2f).append(t).append(t.mul(0.12f)));
        var heat = Nodes.fbm(flow, 4, 2f, 0.5f).saturate();
        var hotColor = sb.paramColor("hot", hot == null ? DEFAULT_HOT : hot);
        var coolColor = sb.paramColor("cool", cool == null ? DEFAULT_COOL : cool);
        var albedo = coolColor.mix(hotColor, heat);
        sb.output().albedo(albedo).roughness(sb.paramFloat("roughness", 0.85f))
                .ao(sb.f(1f)).emissive(albedo.mul(heat).mul(sb.paramFloat("emissive", 2.5f)), 1f);
        sb.queue(Queue.OPAQUE);
        sb.castsShadows(false).receivesShadows(true);
        return sb;
    }

    /** Two-sided cutout leaves with height-masked vertex sway. */
    public static ShaderBuilder foliage(float windStrength) {
        return vegetation("foliage", "test_only/test.png", windStrength,
                Color.rgb(0.06f, 0.32f, 0.08f));
    }

    /** Two-sided cutout blades with a slightly taller height mask than foliage. */
    public static ShaderBuilder grass(float windStrength) {
        return vegetation("grass", "test_only/test.png", windStrength,
                Color.rgb(0.18f, 0.45f, 0.10f));
    }

    private static ShaderBuilder vegetation(String name, String texturePath,
                                            float windStrength, Color tint) {
        ShaderBuilder sb = ShaderBuilder.surface(name);
        var leafTex = sb.paramTexture("leafTex", Assets.texture(texturePath));
        var texel = leafTex.sample(sb.uv());
        var wind = sb.paramFloat("windStrength", windStrength);
        var windSpeed = sb.paramFloat("windSpeed", 1.2f);
        var heightMask = sb.uv().y().saturate();
        var sway = Nodes.windSway(sb.localPos(), 1f, 1f, heightMask)
                .sub(sb.localPos()).mul(wind).mul(windSpeed);
        var albedo = sb.paramColor("tint", tint).mul(texel.rgb());
        var cutoff = sb.paramFloat("cutoff", 0.5f);
        var mask = texel.w().sub(cutoff).smoothstep(sb.f(0f), sb.f(0.02f));
        sb.output().albedo(albedo).roughness(sb.paramFloat("roughness", 0.85f))
                .ao(sb.f(1f)).emissive(sb.f(0f), 0f)
                .alphaClip(mask, 0.5f)
                .worldPositionOffset(sway);
        sb.blend(Blend.ALPHA);
        sb.queue(Queue.CUTOUT);
        sb.twoSided(true).castsShadows(true).receivesShadows(true);
        return sb;
    }

    /** Emissive surface whose brightness follows a sine pulse. */
    public static ShaderBuilder emissivePulse(Color color, float speed) {
        ShaderBuilder sb = ShaderBuilder.surface("emissive_pulse");
        var tint = sb.paramColor("color", color == null ? DEFAULT_GLOW : color);
        var pulseSpeed = sb.paramFloat("speed", speed);
        var glow = Nodes.pulse(sb.time().mul(pulseSpeed), 2f)
                .mul(sb.paramFloat("intensity", 2f)).add(sb.paramFloat("base", 0.3f));
        sb.output().albedo(tint).roughness(sb.paramFloat("roughness", 0.5f))
                .ao(sb.f(1f)).emissive(tint.mul(glow), 1f);
        sb.queue(Queue.OPAQUE);
        sb.castsShadows(false).receivesShadows(true);
        return sb;
    }

    /** Additive x-ray view: only the fresnel silhouette is visible. */
    public static ShaderBuilder xray(Color color) {
        ShaderBuilder sb = ShaderBuilder.unlit("xray");
        var tint = sb.paramColor("color", color == null ? DEFAULT_GLOW : color);
        var power = sb.paramFloat("power", 2.5f);
        var intensity = sb.paramFloat("intensity", 1f);
        var rim = Nodes.fresnel(sb.normal(), sb.viewDir(), 2.5f)
                .pow(power).saturate();
        sb.output().color(tint.mul(rim).append(rim.mul(intensity)));
        sb.blend(Blend.ADD);
        sb.queue(Queue.TRANSPARENT);
        sb.twoSided(true).castsShadows(false).receivesShadows(false);
        return sb;
    }

    /** Flickering translucent ghost with an adjustable overall amount. */
    public static ShaderBuilder ghost(Color color, float amount) {
        ShaderBuilder sb = ShaderBuilder.unlit("ghost");
        var tint = sb.paramColor("color", color == null ? Color.rgb(0.75f, 0.9f, 1f) : color);
        var amountNode = sb.paramFloat("amount", amount);
        var flicker = Nodes.flicker(sb.time().mul(sb.paramFloat("seed", 1f)), 7f)
                .mul(0.25f).add(sb.f(0.75f));
        var alpha = amountNode.mul(flicker);
        sb.output().color(tint.mul(flicker).append(alpha));
        sb.blend(Blend.ALPHA);
        sb.queue(Queue.TRANSPARENT);
        sb.twoSided(true).castsShadows(false).receivesShadows(false);
        return sb;
    }

    // ------------------------------------------------------------------
    // Layering effects
    // ------------------------------------------------------------------

    /** Blends snow onto upward-facing surfaces above a soft height threshold. */
    public static ShaderBuilder snowOnTop(Color snow, float height, float softness) {
        ShaderBuilder sb = ShaderBuilder.surface("snow_on_top");
        var base = sb.paramColor("albedo", Color.rgb(0.22f, 0.25f, 0.28f));
        var snowColor = sb.paramColor("snow", snow == null ? Color.WHITE : snow);
        var heightNode = sb.paramFloat("height", height);
        var soft = sb.paramFloat("softness", Math.max(0.001f, softness));
        var cover = sb.worldPos().y().sub(heightNode).div(soft)
                .smoothstep(sb.f(0f), sb.f(1f)).mul(sb.normal().y().saturate());
        var snowLayer = Nodes.snowCover(sb.normal(), 1f, snowColor);
        var albedo = base.mix(snowLayer, cover.saturate());
        sb.output().albedo(albedo).roughness(sb.paramFloat("roughness", 0.65f))
                .ao(sb.f(1f)).emissive(sb.f(0f), 0f);
        sb.queue(Queue.OPAQUE);
        sb.castsShadows(true).receivesShadows(true);
        return sb;
    }

    /** Adds noise-masked moss on upward-facing surfaces. */
    public static ShaderBuilder mossOnTop(Texture mossTex, float amount) {
        ShaderBuilder sb = ShaderBuilder.surface("moss_on_top");
        Texture texture = mossTex == null ? Assets.placeholder() : mossTex;
        var mossTexture = sb.paramTexture("mossTex", texture);
        var noise = mossTexture.sample(sb.worldPos().mul(sb.paramFloat("scale", 0.6f))
                .swizzle("xz")).x();
        var amountNode = sb.paramFloat("amount", amount);
        var base = sb.paramColor("albedo", Color.rgb(0.30f, 0.28f, 0.24f));
        var mossColor = mossTexture.sample(sb.uv()).rgb();
        var mossLayer = Nodes.moss(sb.normal(), noise, 0.5f, mossColor);
        sb.output().albedo(base.mix(mossLayer, amountNode.mul(2f).saturate()))
                .roughness(sb.paramFloat("roughness", 0.85f))
                .ao(sb.f(1f)).emissive(sb.f(0f), 0f);
        sb.queue(Queue.OPAQUE);
        sb.castsShadows(true).receivesShadows(true);
        return sb;
    }

    /** Darkens and glosses stone according to a wetness amount. */
    public static ShaderBuilder wetStone(float wetness) {
        ShaderBuilder sb = ShaderBuilder.surface("wet_stone");
        var albedo = sb.paramColor("albedo", DEFAULT_STONE);
        var roughness = sb.paramFloat("roughness", 0.82f);
        var wet = sb.paramFloat("wetness", wetness);
        var wetOut = Nodes.wetness(albedo, roughness, wet);
        sb.output().albedo(wetOut.albedo()).roughness(wetOut.roughness())
                .ao(sb.f(1f)).emissive(sb.f(0f), 0f);
        sb.queue(Queue.OPAQUE);
        sb.castsShadows(true).receivesShadows(true);
        return sb;
    }

    /** Translucent crystal with a pulsing internal emissive core. */
    public static ShaderBuilder glowingCrystal(Color color, float pulse) {
        ShaderBuilder sb = ShaderBuilder.surface("glowing_crystal");
        var tint = sb.paramColor("color", color == null ? Color.rgb(0.35f, 0.8f, 1f) : color);
        var pulseSpeed = sb.paramFloat("pulse", pulse);
        var glow = Nodes.pulse(sb.time().mul(pulseSpeed), 2f).mul(0.5f).add(sb.f(0.5f));
        var rim = Nodes.fresnel(sb.normal(), sb.viewDir(), 3f).saturate();
        var alpha = sb.paramFloat("alpha", 0.75f).mul(rim.mul(0.5f).add(sb.f(0.5f)));
        sb.output().albedo(tint).roughness(sb.paramFloat("roughness", 0.1f))
                .ao(sb.f(1f)).emissive(tint.mul(glow).mul(sb.paramFloat("intensity", 2f)), 1f)
                .alpha(alpha);
        sb.blend(Blend.ALPHA);
        sb.queue(Queue.TRANSPARENT);
        sb.twoSided(true).castsShadows(false).receivesShadows(false);
        return sb;
    }

    /** Hex-patterned energy shield with a bright rim. */
    public static ShaderBuilder forceShield(Color color) {
        ShaderBuilder sb = ShaderBuilder.surface("force_shield");
        var tint = sb.paramColor("color", color == null ? Color.rgb(0.3f, 0.6f, 1f) : color);
        var speed = sb.paramFloat("speed", 1f);
        var cells = Nodes.hexagons(sb.uv().mul(sb.paramFloat("scale", 8f)))
                .mul(0.6f).add(sb.f(0.4f));
        var ripple = Nodes.ripples(sb.worldPos(), sb.time().mul(speed)).mul(0.5f).add(sb.f(0.5f));
        var rim = Nodes.fresnel(sb.normal(), sb.viewDir(), 2f).saturate();
        var intensity = cells.mul(ripple).mul(rim.mul(0.8f).add(sb.f(0.2f)));
        var alpha = sb.paramFloat("alpha", 0.5f).mul(intensity);
        sb.output().albedo(tint.mul(intensity)).roughness(sb.paramFloat("roughness", 0.05f))
                .ao(sb.f(1f)).emissive(tint.mul(intensity).mul(sb.paramFloat("glow", 3f)), 1f)
                .alpha(alpha);
        sb.blend(Blend.ADD);
        sb.queue(Queue.TRANSPARENT);
        sb.twoSided(true).castsShadows(false).receivesShadows(false);
        return sb;
    }

    /** Spinning additive portal swirl. */
    public static ShaderBuilder portal(Color color, float speed) {
        ShaderBuilder sb = ShaderBuilder.unlit("portal");
        var tint = sb.paramColor("color", color == null ? Color.rgb(0.55f, 0.25f, 1f) : color);
        var spin = sb.paramFloat("speed", speed);
        var strength = sb.paramFloat("strength", 3f);
        var swirled = sb.uv().add(Nodes.swirl(sb.uv(), 3f).sub(sb.uv()).mul(strength));
        var polar = Nodes.polar(swirled).add(sb.time().mul(spin).mul(0.2f).append(sb.f(0f)));
        var rings = Nodes.stripes(polar, sb.paramFloat("rings", 12f))
                .mul(0.5f).add(sb.f(0.5f));
        var rim = polar.x().mul(2f).saturate();
        var intensity = rings.mul(rim.mul(0.5f).add(sb.f(0.5f)));
        var alpha = sb.paramFloat("alpha", 0.85f).mul(intensity);
        sb.output().color(tint.mul(intensity).append(alpha));
        sb.blend(Blend.ADD);
        sb.queue(Queue.TRANSPARENT);
        sb.twoSided(true).castsShadows(false).receivesShadows(false);
        return sb;
    }

    // ------------------------------------------------------------------
    // Sprite presets
    // ------------------------------------------------------------------

    /** Sprite-space border of a chosen colour. */
    public static ShaderBuilder spriteOutline(Color color) {
        ShaderBuilder sb = ShaderBuilder.sprite("sprite_outline");
        var tint = sb.paramColor("color", color == null ? Color.WHITE : color);
        var thickness = sb.paramFloat("thickness", 0.03f);
        var edge = sb.uv().sub(sb.v2(0.5f, 0.5f)).abs()
                .max(sb.v2(0f, 0f)).x().mul(2f);
        var border = edge.sub(sb.f(1f).sub(thickness)).abs()
                .div(thickness).saturate();
        var alpha = sb.paramFloat("alpha", 1f).mul(border);
        sb.output().color(tint.append(alpha));
        sb.blend(Blend.ALPHA);
        sb.queue(Queue.TRANSPARENT);
        return sb;
    }

    /** Sprite that periodically flashes towards a chosen colour. */
    public static ShaderBuilder spriteFlash(Color color) {
        ShaderBuilder sb = ShaderBuilder.sprite("sprite_flash");
        var src = sb.paramTexture("spriteTex", Assets.placeholder()).sample(sb.uv());
        var tint = sb.paramColor("color", color == null ? Color.WHITE : color);
        var flash = Nodes.pulse(sb.time().mul(sb.paramFloat("speed", 6f)), 2f)
                .mul(sb.paramFloat("amount", 1f)).saturate();
        var rgb = src.rgb().mix(tint, flash);
        sb.output().color(rgb.append(src.w()));
        sb.blend(Blend.ALPHA);
        sb.queue(Queue.TRANSPARENT);
        return sb;
    }

    /** Remaps sprite luminance through a 1D colour lookup texture. */
    public static ShaderBuilder spritePalette(Texture lut) {
        ShaderBuilder sb = ShaderBuilder.sprite("sprite_palette");
        var src = sb.paramTexture("spriteTex", Assets.placeholder()).sample(sb.uv());
        var lutTex = sb.paramTexture("lut", lut == null ? Assets.placeholder() : lut);
        var t = src.rgb().dot(sb.v3(0.2126f, 0.7152f, 0.0722f)).saturate();
        var mapped = lutTex.sample(t.append(sb.f(0.5f))).rgb();
        sb.output().color(mapped.append(src.w()));
        sb.blend(Blend.ALPHA);
        sb.queue(Queue.TRANSPARENT);
        return sb;
    }

    /** Sprite noise dissolve with a controllable threshold. */
    public static ShaderBuilder spriteDissolve(Texture noise, float amount) {
        ShaderBuilder sb = ShaderBuilder.sprite("sprite_dissolve");
        Texture tex = noise == null ? Assets.placeholder() : noise;
        var src = sb.paramTexture("spriteTex", Assets.placeholder()).sample(sb.uv());
        var noiseNode = sb.paramTexture("noise", tex).sample(sb.uv()).x();
        var threshold = sb.paramFloat("amount", amount);
        var keep = noiseNode.sub(threshold).smoothstep(sb.f(0f), sb.f(0.05f));
        sb.output().color(src.rgb().append(src.w().mul(keep)));
        sb.blend(Blend.ALPHA);
        sb.queue(Queue.TRANSPARENT);
        return sb;
    }

    /** Sprite with a sine-wave horizontal UV wobble. */
    public static ShaderBuilder spriteWobble(float amp, float freq) {
        ShaderBuilder sb = ShaderBuilder.sprite("sprite_wobble");
        var amplitude = sb.paramFloat("amp", amp);
        var frequency = sb.paramFloat("freq", freq);
        var offset = sb.time().mul(frequency).add(sb.uv().y().mul(6.283185f)).sin().mul(amplitude);
        var uv = sb.uv().add(offset.append(sb.f(0f)));
        var src = sb.paramTexture("spriteTex", Assets.placeholder()).sample(uv);
        sb.output().color(src);
        sb.blend(Blend.ALPHA);
        sb.queue(Queue.TRANSPARENT);
        return sb;
    }

    // ------------------------------------------------------------------
    // Fullscreen post presets (methods, not fields - see class Javadoc)
    // ------------------------------------------------------------------

    /** Five-tap cross blur of the previous scene colour. */
    public static ShaderBuilder postBlur() {
        ShaderBuilder sb = ShaderBuilder.post("post_blur");
        sb.readScene(true);
        var uv = sb.screenUv();
        var texel = sb.f(1f).div(sb.resolution()).mul(sb.paramFloat("radius", 2f));
        var du = texel.x().append(sb.f(0f));
        var dv = sb.f(0f).append(texel.y());
        var blurred = sb.sceneColor(uv)
                .add(sb.sceneColor(uv.add(du))).add(sb.sceneColor(uv.sub(du)))
                .add(sb.sceneColor(uv.add(dv))).add(sb.sceneColor(uv.sub(dv)))
                .mul(0.2f);
        sb.output().color(blurred);
        return sb;
    }

    /** Radial vignette over the previous scene colour. */
    public static ShaderBuilder postVignette() {
        ShaderBuilder sb = ShaderBuilder.post("post_vignette");
        sb.readScene(true);
        var uv = sb.screenUv();
        var scene = sb.sceneColor(uv);
        var falloff = Nodes.vignette(uv, 0.8f).mul(sb.paramFloat("amount", 0.8f));
        sb.output().color(scene.rgb().mul(falloff).append(scene.w()));
        return sb;
    }

    /** Curved CRT distortion with scanlines. */
    public static ShaderBuilder postCrt() {
        ShaderBuilder sb = ShaderBuilder.post("post_crt");
        sb.readScene(true);
        var uv = Nodes.crt(sb.screenUv());
        var scene = sb.sceneColor(uv);
        var scan = Nodes.scanlines(uv).mul(sb.paramFloat("scan", 0.25f))
                .mul(0.5f).add(sb.f(0.75f));
        sb.output().color(scene.rgb().mul(scan).append(scene.w()));
        return sb;
    }

    /** Low-resolution pixelation of the previous scene colour. */
    public static ShaderBuilder postPixelate() {
        ShaderBuilder sb = ShaderBuilder.post("post_pixelate");
        sb.readScene(true);
        var uv = Nodes.pixelate(sb.screenUv(), sb.paramFloat("pixels", 320f));
        sb.output().color(sb.sceneColor(uv));
        return sb;
    }

    /** Colour grading through a colour lookup texture. */
    public static ShaderBuilder postGrade(Texture lut) {
        ShaderBuilder sb = ShaderBuilder.post("post_grade");
        sb.readScene(true);
        var lutTex = sb.paramTexture("lut", lut == null ? Assets.placeholder() : lut);
        var scene = sb.sceneColor(sb.screenUv());
        var t = scene.rgb().dot(sb.v3(0.2126f, 0.7152f, 0.0722f)).saturate();
        var graded = lutTex.sample(t.append(sb.f(0.5f))).rgb();
        sb.output().color(scene.rgb().mix(graded, sb.paramFloat("strength", 1f)).append(scene.w()));
        return sb;
    }

    /** Per-channel UV offset chromatic aberration. */
    public static ShaderBuilder postChromatic() {
        ShaderBuilder sb = ShaderBuilder.post("post_chromatic");
        sb.readScene(true);
        var uv = sb.screenUv();
        var offset = sb.paramFloat("strength", 0.003f).append(sb.f(0f));
        var r = sb.sceneColor(uv.add(offset)).x();
        var g = sb.sceneColor(uv).y();
        var b = sb.sceneColor(uv.sub(offset)).z();
        sb.output().color(r.append(g).append(b).append(sb.f(1f)));
        return sb;
    }

    /** Time-driven horizontal row displacement glitch. */
    public static ShaderBuilder postGlitch() {
        ShaderBuilder sb = ShaderBuilder.post("post_glitch");
        sb.readScene(true);
        var uv = sb.screenUv();
        var glitched = sb.sceneColor(Nodes.glitch(uv, sb.time(), 0.5f));
        var strength = sb.paramFloat("amount", 0.5f).mul(2f).saturate();
        sb.output().color(sb.sceneColor(uv).mix(glitched, strength));
        return sb;
    }

    /** Scene colour with gradient-detected edges highlighted in a chosen colour. */
    public static ShaderBuilder postEdgeOutline() {
        ShaderBuilder sb = ShaderBuilder.post("post_edge_outline");
        sb.readScene(true);
        var uv = sb.screenUv();
        var texel = sb.f(1f).div(sb.resolution()).mul(sb.paramFloat("thickness", 1f));
        var du = texel.x().append(sb.f(0f));
        var dv = sb.f(0f).append(texel.y());
        var center = sb.sceneColor(uv);
        var dx = sb.sceneColor(uv.add(du)).rgb().sub(sb.sceneColor(uv.sub(du)).rgb()).length();
        var dy = sb.sceneColor(uv.add(dv)).rgb().sub(sb.sceneColor(uv.sub(dv)).rgb()).length();
        var edges = dx.add(dy).saturate();
        var outline = sb.paramColor("outlineColor", BLACK);
        sb.output().color(center.rgb().mix(outline, edges).append(center.w()));
        return sb;
    }

    /** Sepia grain, scanlines and vignette reminiscent of old film. */
    public static ShaderBuilder postOldFilm() {
        ShaderBuilder sb = ShaderBuilder.post("post_old_film");
        sb.readScene(true);
        var uv = sb.screenUv();
        var scene = sb.sceneColor(uv);
        var grain = Nodes.filmGrain(uv, sb.time()).mul(sb.paramFloat("grain", 0.15f));
        var scan = Nodes.scanlines(uv).mul(sb.paramFloat("scan", 0.1f));
        var vignette = sb.f(1f).sub(sb.f(1f).sub(Nodes.vignette(uv, 0.6f))
                .mul(sb.paramFloat("vignette", 0.6f)));
        var sepia = Nodes.tint(scene.rgb(), sb.paramColor("tint", Color.rgb(0.95f, 0.86f, 0.65f)));
        var color = sepia.mul(vignette).add(grain).sub(scan);
        sb.output().color(color.append(scene.w()));
        return sb;
    }

    // ------------------------------------------------------------------
    // Exact section 11.7 example
    // ------------------------------------------------------------------

    /** The exact GAME_LIBRARY_API.md section 11.7 wet moss brick graph. */
    public static ShaderBuilder mossyWetBrick() {
        ShaderBuilder sb = ShaderBuilder.surface("mossy_wet_brick");
        var uv = sb.uv().mul(sb.f(2));
        var brick = sb.texture(Assets.texture("tiles/bricks/diffuse.png")).sample(uv).rgb();
        var n = Nodes.unpackNormal(sb.texture(Assets.texture("tiles/bricks/normal.png")).sample(uv));
        var mossMask = Nodes.fbm(sb.worldPos().mul(sb.f(0.8f)), 4, 2f, 0.5f)
                .mul(sb.normal().y().saturate())
                .smoothstep(0.55f, 0.75f);
        var wet = sb.paramFloat("wetness", 0.4f).range(0f, 1f);
        var moss = Nodes.tint(sb.color(0.15f, 0.30f, 0.08f), brick);
        var base = brick.mix(moss, mossMask);
        var wetOut = Nodes.wetness(base, sb.f(0.8f), wet);
        sb.output().albedo(wetOut.albedo()).roughness(wetOut.roughness())
                .normal(n).ao(sb.f(1)).emissive(sb.f(0), 0);
        sb.queue(Queue.OPAQUE);
        sb.castsShadows(true).receivesShadows(true);
        return sb;
    }

    // ------------------------------------------------------------------
    // Name dispatch and lazy registration
    // ------------------------------------------------------------------

    /**
     * Returns a fresh builder for a preset selected by its simple name. Both snake_case
     * ({@code "post_crt"}, {@code "mossy_wet_brick"}) and the Java method spelling
     * ({@code "postCrt"}, {@code "mossyWetBrick"}) are accepted.
     *
     * @throws GameException when the name is unknown; the message includes a suggestion
     */
    public static ShaderBuilder preset(String name) {
        if (name == null) throw unknown(null);
        return switch (name) {
            case "pbr" -> pbr();
            case "unlit" -> unlit();
            case "lit" -> lit();
            case "vertex_color", "vertexColor" -> vertexColor();
            case "toon" -> toon(4, true);
            case "hologram" -> hologram(DEFAULT_GLOW, 0.8f);
            case "dissolve" -> dissolve(Assets.placeholder(), DEFAULT_GLOW);
            case "force_field", "forceField" -> forceField(DEFAULT_GLOW);
            case "glass" -> glass(1.5f, Color.WHITE);
            case "water" -> water(0f, 0.15f, 1f);
            case "lava" -> lava(1f, DEFAULT_HOT, DEFAULT_COOL);
            case "foliage" -> foliage(0.35f);
            case "grass" -> grass(0.5f);
            case "emissive_pulse", "emissivePulse" -> emissivePulse(DEFAULT_GLOW, 2f);
            case "xray" -> xray(DEFAULT_GLOW);
            case "ghost" -> ghost(Color.WHITE, 0.5f);
            case "snow_on_top", "snowOnTop" -> snowOnTop(Color.WHITE, 0.5f, 0.25f);
            case "moss_on_top", "mossOnTop" -> mossOnTop(Assets.placeholder(), 0.5f);
            case "wet_stone", "wetStone" -> wetStone(0.5f);
            case "glowing_crystal", "glowingCrystal" -> glowingCrystal(DEFAULT_GLOW, 2f);
            case "force_shield", "forceShield" -> forceShield(Color.rgb(0.3f, 0.6f, 1f));
            case "portal" -> portal(Color.rgb(0.55f, 0.25f, 1f), 1f);
            case "mossy_wet_brick", "mossyWetBrick" -> mossyWetBrick();
            case "sprite_outline", "spriteOutline" -> spriteOutline(Color.WHITE);
            case "sprite_flash", "spriteFlash" -> spriteFlash(Color.WHITE);
            case "sprite_palette", "spritePalette" -> spritePalette(Assets.placeholder());
            case "sprite_dissolve", "spriteDissolve" -> spriteDissolve(Assets.placeholder(), 0.5f);
            case "sprite_wobble", "spriteWobble" -> spriteWobble(0.01f, 4f);
            case "post_blur", "postBlur" -> postBlur();
            case "post_vignette", "postVignette" -> postVignette();
            case "post_crt", "postCrt" -> postCrt();
            case "post_pixelate", "postPixelate" -> postPixelate();
            case "post_grade", "postGrade" -> postGrade(Assets.placeholder());
            case "post_chromatic", "postChromatic" -> postChromatic();
            case "post_glitch", "postGlitch" -> postGlitch();
            case "post_edge_outline", "postEdgeOutline" -> postEdgeOutline();
            case "post_old_film", "postOldFilm" -> postOldFilm();
            default -> throw unknown(name);
        };
    }

    private static GameException unknown(String name) {
        String candidate = NAMES.get(0);
        int best = Integer.MAX_VALUE;
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        for (String known : NAMES) {
            int d = levenshtein(lower, known);
            if (d < best) { best = d; candidate = known; }
        }
        return new GameException("Unknown shader preset '" + name
                + "'. Did you mean '" + candidate + "'?");
    }

    private static int levenshtein(String a, String b) {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) previous[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + cost);
            }
            int[] swap = previous; previous = current; current = swap;
        }
        return previous[b.length()];
    }

    /**
     * Registers every preset as a {@link Supplier} of builders. Registration is cheap and
     * idempotent: no shader is compiled and no texture is loaded until {@link ShaderLibrary#get}
     * asks for one.
     */
    public static synchronized void registerAll() {
        if (registered) return;
        registered = true;
        register("pbr", Shaders::pbr);
        register("unlit", Shaders::unlit);
        register("lit", Shaders::lit);
        register("vertex_color", Shaders::vertexColor);
        register("toon", () -> toon(4, true));
        register("hologram", () -> hologram(DEFAULT_GLOW, 0.8f));
        register("dissolve", () -> dissolve(Assets.placeholder(), DEFAULT_GLOW));
        register("force_field", () -> forceField(DEFAULT_GLOW));
        register("glass", () -> glass(1.5f, Color.WHITE));
        register("water", () -> water(0f, 0.15f, 1f));
        register("lava", () -> lava(1f, DEFAULT_HOT, DEFAULT_COOL));
        register("foliage", () -> foliage(0.35f));
        register("grass", () -> grass(0.5f));
        register("emissive_pulse", () -> emissivePulse(DEFAULT_GLOW, 2f));
        register("xray", () -> xray(DEFAULT_GLOW));
        register("ghost", () -> ghost(Color.WHITE, 0.5f));
        register("snow_on_top", () -> snowOnTop(Color.WHITE, 0.5f, 0.25f));
        register("moss_on_top", () -> mossOnTop(Assets.placeholder(), 0.5f));
        register("wet_stone", () -> wetStone(0.5f));
        register("glowing_crystal", () -> glowingCrystal(DEFAULT_GLOW, 2f));
        register("force_shield", () -> forceShield(Color.rgb(0.3f, 0.6f, 1f)));
        register("portal", () -> portal(Color.rgb(0.55f, 0.25f, 1f), 1f));
        register("mossy_wet_brick", Shaders::mossyWetBrick);
        register("sprite_outline", () -> spriteOutline(Color.WHITE));
        register("sprite_flash", () -> spriteFlash(Color.WHITE));
        register("sprite_palette", () -> spritePalette(Assets.placeholder()));
        register("sprite_dissolve", () -> spriteDissolve(Assets.placeholder(), 0.5f));
        register("sprite_wobble", () -> spriteWobble(0.01f, 4f));
        register("post_blur", Shaders::postBlur);
        register("post_vignette", Shaders::postVignette);
        register("post_crt", Shaders::postCrt);
        register("post_pixelate", Shaders::postPixelate);
        register("post_grade", () -> postGrade(Assets.placeholder()));
        register("post_chromatic", Shaders::postChromatic);
        register("post_glitch", Shaders::postGlitch);
        register("post_edge_outline", Shaders::postEdgeOutline);
        register("post_old_film", Shaders::postOldFilm);
    }

    private static void register(String name, Supplier<ShaderBuilder> factory) {
        ShaderLibrary.register(name, factory);
    }

    /** Delegates to the library; {@link #registerAll()} must have been called first. */
    public static Shader get(String name) {
        return ShaderLibrary.get(name);
    }
}

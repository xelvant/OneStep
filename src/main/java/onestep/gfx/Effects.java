package onestep.gfx;

import onestep.assets.Texture;
import onestep.math.Color;
import onestep.shader.PostChain;
import onestep.shader.Shader;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Post-processing facade. Supported switches are applied to the live renderer each call. */
public final class Effects {
    public enum Tonemap { AGX, ACES, REINHARD, NONE }
    public enum SortMode { NONE, BACK_TO_FRONT, FRONT_TO_BACK }

    /**
     * Handle for an M5 custom post shader. The default {@link #shader()} returns
     * {@code null} so legacy marker implementations keep compiling; real M5
     * effects wrap a {@link Shader} with {@link #of(Shader)}.
     */
    public interface PostShader {
        default Shader shader() { return null; }
        default String name() {
            Shader s = shader();
            return s == null ? "custom" : s.name();
        }
        static PostShader of(Shader shader) {
            if (shader == null) throw new IllegalArgumentException("PostShader shader cannot be null");
            return new PostShader() {
                @Override public Shader shader() { return shader; }
                @Override public String name() { return shader.name(); }
            };
        }
    }

    private static final Color fadeColor = new Color(0f, 0f, 0f, 1f);
    private static final Color flashColor = new Color(1f, 1f, 1f, 1f);
    private static final Color outlineColor = new Color(1f, 0.7f, 0.1f, 1f);
    private static final List<Object> stack = new ArrayList<>();
    /** M5 custom post chain, ordered by registration. Renderer owns execution. */
    private static final PostChain POST_CHAIN = new PostChain();
    private static float fade, flash, renderScale = 1f, dynamicTargetFps = 60f;
    private static float exposure = 1f, gamma = 1f, saturation = 1f, contrast = 1f;
    private static float vignette, chromatic, grain, sharpen, pixelate, scanlines;
    private static boolean dof, ssr, fxaa, crt, outline, dynamicResolution;
    private static boolean bloomEnabled = true, bloomExplicit;
    private static float dofFocus, dofRange, outlineThickness = 1f;
    private static Tonemap tonemap = Tonemap.ACES;
    private static Texture lut;

    private Effects() { }

    private static core.RenderSettings settings() {
        core.Renderer r = core.Renderer.current();
        return r == null ? null : r.settings();
    }
    private static void applyBloom() {
        core.Renderer r = core.Renderer.current();
        if (r == null) return;
        if (r.bloomPass() != null) r.bloomPass().enabled = bloomEnabled;
        if (r.settings() != null) r.settings().bloom = bloomEnabled;
    }

    public static Effects bloom(boolean on) {
        bloomEnabled = on;
        bloomExplicit = true;
        applyBloom();
        return INSTANCE;
    }

    /** Library use: applies state that was set before the renderer existed. */
    public static void applyDeferredState() {
        if (bloomExplicit) applyBloom();
    }
    public static Effects bloomIntensity(float value) {
        core.Renderer r = core.Renderer.current();
        if (r != null && r.bloomPass() != null) r.bloomPass().intensity = Math.max(0f, value);
        return INSTANCE;
    }
    public static Effects bloomThreshold(float value) {
        core.Renderer r = core.Renderer.current();
        if (r != null && r.bloomPass() != null) r.bloomPass().threshold = Math.max(0f, value);
        return INSTANCE;
    }
    public static Effects volumetric(boolean on) {
        core.RenderSettings s = settings();
        if (s != null) s.volumetric = on;
        return INSTANCE;
    }
    public static Effects ssao(boolean on) {
        core.RenderSettings s = settings();
        if (s != null) s.ssao = on;
        return INSTANCE;
    }
    public static Effects ssr(boolean on) { ssr = on; return INSTANCE; }
    public static Effects dof(boolean on, float focus, float range) {
        dof = on; dofFocus = focus; dofRange = range; return INSTANCE;
    }
    public static Effects motionBlur(boolean on, float strength) {
        core.RenderSettings s = settings();
        if (s != null) { s.motionBlur = on; s.motionBlurStrength = Math.max(0f, strength); }
        return INSTANCE;
    }
    public static Effects tonemap(Tonemap value) { tonemap = value == null ? Tonemap.NONE : value; return INSTANCE; }
    public static Effects exposure(float value) {
        exposure = Math.max(0f, value);
        core.RenderSettings s = settings();
        if (s != null) s.iblIntensity = exposure;
        return INSTANCE;
    }
    public static Effects gamma(float value) { gamma = Math.max(0.1f, value); return INSTANCE; }
    public static Effects saturation(float value) { saturation = Math.max(0f, value); return INSTANCE; }
    public static Effects contrast(float value) { contrast = Math.max(0f, value); return INSTANCE; }
    public static Effects lut(Texture value) { lut = value; return INSTANCE; }
    public static Effects vignette(float value) { vignette = Math.max(0f, value); return INSTANCE; }
    public static Effects chromaticAberration(float value) { chromatic = Math.max(0f, value); return INSTANCE; }
    public static Effects filmGrain(float value) { grain = Math.max(0f, value); return INSTANCE; }
    public static Effects sharpen(float value) { sharpen = Math.max(0f, value); return INSTANCE; }
    public static Effects fxaa(boolean on) { fxaa = on; return INSTANCE; }
    public static Effects taa(boolean on) {
        core.RenderSettings s = settings();
        if (s != null) s.taa = on;
        return INSTANCE;
    }
    public static Effects pixelate(float size) { pixelate = Math.max(0f, size); return INSTANCE; }
    public static Effects scanlines(float value) { scanlines = Math.max(0f, value); return INSTANCE; }
    public static Effects crt(boolean on) { crt = on; return INSTANCE; }
    public static Effects outline(Color color, float thickness) {
        if (color != null) outlineColor.set(color);
        outlineThickness = Math.max(0f, thickness);
        outline = true;
        return INSTANCE;
    }
    public static Effects colorGrade(Color tint, float saturationValue, float contrastValue) {
        if (tint != null) lut = null;
        return saturation(saturationValue).contrast(contrastValue);
    }
    public static Effects fade(Color color, float amount) {
        if (color != null) fadeColor.set(color);
        fade = Math.max(0f, Math.min(1f, amount));
        return INSTANCE;
    }
    public static Effects flash(Color color, float duration) {
        if (color != null) flashColor.set(color);
        flash = Math.max(0f, duration);
        return INSTANCE;
    }
    /** Registers a custom post shader. Shader-backed handles join the M5 post chain. */
    public static Effects custom(PostShader shader) {
        if (shader == null) return INSTANCE;
        if (!stack.contains(shader)) stack.add(shader);
        Shader compiled = shader.shader();
        if (compiled != null) {
            String name = shader.name();
            POST_CHAIN.add(name == null || name.isBlank() ? compiled.name() : name,
                    compiled, PostChain.Stage.LDR_STAGE);
        }
        return INSTANCE;
    }

    /** Convenience overload: wrap a compiled shader as a custom post effect. */
    public static Effects custom(Shader shader) {
        return custom(PostShader.of(shader));
    }

    /** Ordered M5 post-processing chain consumed by the renderer. */
    public static PostChain postChain() { return POST_CHAIN; }

    public static PostStack stack() { return POST_STACK; }

    public static Effects setRenderScale(float value) {
        renderScale = Math.max(0.25f, Math.min(2f, value));
        return INSTANCE;
    }
    public static Effects dynamicResolution(boolean on, float targetFps) {
        dynamicResolution = on;
        dynamicTargetFps = Math.max(10f, targetFps);
        return INSTANCE;
    }

    public static void update(float dt, float frameMs) {
        if (flash > 0f) flash = Math.max(0f, flash - dt);
        if (dynamicResolution) {
            float targetMs = 1000f / dynamicTargetFps;
            if (frameMs > targetMs * 1.15f) renderScale = Math.max(0.5f, renderScale - dt * 0.2f);
            else if (frameMs < targetMs * 0.85f) renderScale = Math.min(1f, renderScale + dt * 0.1f);
        }
    }

    public static boolean bloom() {
        core.RenderSettings s = settings();
        return s == null ? bloomEnabled : s.bloom;
    }
    public static float exposureValue() { return exposure; }
    public static float renderScale() { return renderScale; }
    public static float fade() { return fade; }
    public static float flash() { return flash; }
    public static Color fadeColor() { return fadeColor; }
    public static Color flashColor() { return flashColor; }
    public static Color outlineColor() { return outlineColor; }
    public static float outlineThickness() { return outlineThickness; }
    public static boolean outlineEnabled() { return outline; }
    public static Tonemap tonemap() { return tonemap; }
    public static Texture lut() { return lut; }
    public static boolean ssr() { return ssr; }
    public static boolean dof() { return dof; }
    public static boolean fxaa() { return fxaa; }
    public static boolean crt() { return crt; }
    public static float pixelate() { return pixelate; }

    /** Ordered custom post chain. Items are opaque handles; M4 stores order only. */
    public static final class PostStack {
        private PostStack() { }
        public PostStack add(Object effect) { if (effect != null && !stack.contains(effect)) stack.add(effect); return this; }
        public PostStack remove(Object effect) { stack.remove(effect); return this; }
        public int size() { return stack.size(); }
        public Object get(int i) { return stack.get(i); }
    }

    private static final PostStack POST_STACK = new PostStack();
    private static final Effects INSTANCE = new Effects();
}

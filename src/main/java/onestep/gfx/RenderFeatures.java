package onestep.gfx;

import core.RenderSettings;

import java.util.Objects;

/**
 * Code-facing switches for every renderer feature that used to be editor-only.
 * Changes take effect on the next rendered frame.
 */
public final class RenderFeatures {
    private final core.Renderer renderer;

    public RenderFeatures(core.Renderer renderer) {
        this.renderer = Objects.requireNonNull(renderer, "renderer");
    }

    private RenderSettings settings() { return renderer.settings(); }

    public RenderFeatures pbr(boolean enabled) {
        settings().pbr = enabled;
        renderer.applyFeatureConstraints();
        return this;
    }

    public RenderFeatures ibl(boolean enabled) {
        settings().ibl = enabled;
        renderer.applyFeatureConstraints();
        return this;
    }

    public RenderFeatures environment(boolean enabled) {
        settings().environmentCubemap = enabled;
        return this;
    }

    public RenderFeatures volumetric(boolean enabled) {
        settings().volumetric = enabled;
        return this;
    }

    /**
     * Convenience switch for the volumetric integration mode of every light family.
     * For independent control use {@link #directionalRaymarch(boolean)},
     * {@link #pointRaymarch(boolean)} and {@link #spotRaymarch(boolean)}.
     */
    public RenderFeatures enableRaymarch(boolean enabled) {
        return directionalRaymarch(enabled).pointRaymarch(enabled).spotRaymarch(enabled);
    }

    /** Volumetric sun/directional light: false = analytic, true = stepped ray march. */
    public RenderFeatures directionalRaymarch(boolean enabled) {
        settings().directionalRaymarch = enabled;
        return this;
    }

    /** Volumetric point lights: false = analytic, true = stepped ray march. */
    public RenderFeatures pointRaymarch(boolean enabled) {
        settings().pointRaymarch = enabled;
        return this;
    }

    /** Volumetric spotlights: false = analytic, true = stepped ray march. */
    public RenderFeatures spotRaymarch(boolean enabled) {
        settings().spotRaymarch = enabled;
        return this;
    }

    public RenderFeatures water(boolean enabled) {
        settings().water = enabled;
        renderer.applyFeatureConstraints();
        return this;
    }

    public RenderFeatures planarReflection(boolean enabled) {
        settings().waterSettings.planarReflection = enabled;
        return this;
    }

    public RenderFeatures shadows(boolean enabled) {
        settings().shadows = enabled;
        renderer.applyFeatureConstraints();
        return this;
    }

    public RenderFeatures sunShadows(boolean enabled) {
        settings().sunShadows = enabled;
        return this;
    }

    public RenderFeatures pointShadows(boolean enabled) {
        settings().pointShadows = enabled;
        return this;
    }

    public RenderFeatures spotShadows(boolean enabled) {
        settings().spotShadows = enabled;
        return this;
    }

    public RenderFeatures ssao(boolean enabled) {
        settings().ssao = enabled;
        return this;
    }

    public RenderFeatures taa(boolean enabled) {
        settings().taa = enabled;
        return this;
    }

    public RenderFeatures motionBlur(boolean enabled) {
        settings().motionBlur = enabled;
        return this;
    }

    public RenderFeatures bloom(boolean enabled) {
        settings().bloom = enabled;
        renderer.applyFeatureConstraints();
        return this;
    }

    public RenderFeatures directionalLight(boolean enabled) {
        settings().directionalLight = enabled;
        return this;
    }

    public RenderFeatures pointLights(boolean enabled) {
        settings().pointLights = enabled;
        renderer.applyFeatureConstraints();
        return this;
    }

    public RenderFeatures spotLights(boolean enabled) {
        settings().spotLights = enabled;
        renderer.applyFeatureConstraints();
        return this;
    }

    public RenderFeatures lights(boolean directional, boolean point, boolean spot) {
        return directionalLight(directional).pointLights(point).spotLights(spot);
    }

    public RenderFeatures ui(boolean enabled) {
        settings().ui = enabled;
        renderer.applyFeatureConstraints();
        return this;
    }

    public RenderFeatures editor(boolean enabled) {
        settings().editorInteractions = enabled;
        return this;
    }

    public RenderFeatures cursor(boolean visible) {
        renderer.input().showCursor(visible);
        return this;
    }

    public RenderFeatures cameraMode(Camera.Mode mode) {
        if (mode == Camera.Mode.GAME) Camera.enterGameMode();
        else Camera.current().mode(mode);
        return this;
    }

    public RenderFeatures cameraPlane(Camera.Plane plane) {
        Camera.current().plane(plane);
        return this;
    }

    /** Turns visual extras off while keeping scene lighting available to code-authored geometry. */
    public RenderFeatures minimal() {
        settings().pbr = false;
        settings().ibl = false;
        settings().environmentCubemap = false;
        settings().volumetric = false;
        settings().directionalRaymarch = false;
        settings().pointRaymarch = false;
        settings().spotRaymarch = false;
        settings().water = false;
        settings().waterSettings.planarReflection = false;
        settings().shadows = false;
        settings().sunShadows = false;
        settings().pointShadows = false;
        settings().spotShadows = false;
        settings().ssao = false;
        settings().taa = false;
        settings().motionBlur = false;
        settings().bloom = false;
        // Lights are core scene state, not extras: code-created geometry needs them.
        // There is still no implicit sun; Light.sun(...) supplies directional intensity.
        settings().directionalLight = true;
        settings().pointLights = true;
        settings().spotLights = true;
        settings().ui = false;
        settings().editorInteractions = false;
        renderer.applyFeatureConstraints();
        return this;
    }

    /** Restores the historical editor look. */
    public RenderFeatures editorDefaults() {
        settings().pbr = true;
        settings().volumetric = true;
        settings().directionalRaymarch = false;
        settings().pointRaymarch = false;
        settings().spotRaymarch = false;
        settings().water = true;
        settings().waterSettings.planarReflection = true;
        settings().shadows = true;
        settings().sunShadows = true;
        settings().pointShadows = true;
        settings().spotShadows = true;
        settings().directionalLight = true;
        settings().pointLights = true;
        settings().spotLights = true;
        settings().ui = true;
        settings().editorInteractions = true;
        renderer.applyFeatureConstraints();
        return this;
    }
}

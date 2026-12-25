package core;

/**
 * Mutable settings for the three advanced rendering features. The editor panel
 * (F4 in Renderer) edits these values directly; the GPU buffers are refreshed
 * once per frame from them.
 */
public final class RenderSettings {
    /** Full PBR shading. When false the shader uses simple diffuse lighting only. */
    public boolean pbr = true;
    /** Master switches for the three light families. */
    public boolean directionalLight = true;
    public boolean pointLights = true;
    public boolean spotLights = true;

    public boolean bloom = true;
    /** Editor UI and gizmos. Off for blank/scratch scenes unless explicitly enabled. */
    public boolean ui = true;
    public boolean editorInteractions = true;

    public boolean shadows = true;
    /** Sun shadow map. */
    public boolean sunShadows = true;
    /** Point-light cube-array shadows and spotlight 2D-array shadows. */
    public boolean pointShadows = true;
    public boolean spotShadows = true;
    public boolean volumetric = true;
    public boolean water = true;

    /** Split-sum image-based lighting. Off until a real skybox/environment exists. */
    public boolean ibl = false;
    public float iblIntensity = 1.0f;
    public float iblSpecular = 1.0f;

    /** HDR environment cubemap capture. Dormant until an actual sky source exists. */
    public boolean environmentCubemap = false;
    public float environmentIntensity = 1.0f;

    /** Screen-space ambient occlusion. Needs the depth + normal G-buffer inputs. */
    public boolean ssao = false;
    public float ssaoRadius = 0.5f;
    public float ssaoBias = 0.025f;
    public float ssaoStrength = 1.0f;

    /**
     * Per-family volumetric integration mode. False uses the analytic integral;
     * true uses stepped ray marching. These are independent switches.
     */
    public boolean directionalRaymarch = false;
    public boolean pointRaymarch = false;
    public boolean spotRaymarch = false;

    /** Temporal anti-aliasing. Needs velocity + previous-frame history. */
    public boolean taa = false;
    /** Weight applied to the reprojected history sample. */
    public float taaBlend = 0.9f;

    /** Camera motion blur. Uses the same velocity target as TAA. */
    public boolean motionBlur = false;
    public float motionBlurStrength = 0.35f;

    /** Fog density per world unit. */
    public float fogDensity = 0.009f;
    /** Maximum ray-march distance for volumetric scattering. */
    public float fogMaxDistance = 70f;
    /** Number of ray-march steps (clamped to 4..64 in the shader). */
    public float fogSteps = 48f;
    /** Henyey-Greenstein anisotropy for the sun shafts. */
    public float fogPhaseG = 0.35f;
    /** Final multiplier applied when volumetric light is composited. */
    public float fogStrength = 1.0f;

    public final Water waterSettings = new Water();

    public static final class Water {
        public float[] color = {0.08f, 0.42f, 0.58f};
        public float opacity = 0.92f;
        public float amplitude = 0.08f;
        public float frequency = 0.7f;
        public float speed = 0.9f;
        public float steepness = 1f;
        public boolean followCamera = true;
        public float centerX = 0f;
        public float centerZ = 0f;
        public float level = 0.15f;
        public float size = 160f;
        /** GGX roughness for direct-light glints. */
        public float roughness = 0.18f;
        /** Strength of the direct-light specular highlight. */
        public float specular = 1.0f;
        /** Mirror-camera reflection of the scene above the water plane. */
        public boolean planarReflection = true;
        /** 0 = shaded mirror, 1 = raw mirror texture, 2 = projected mirror UVs. */
        public int reflectionDebug = Math.max(0, Math.min(2,
                Integer.getInteger("onestep.water.debug", 0)));
    }
}

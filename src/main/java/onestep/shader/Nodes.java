package onestep.shader;

import onestep.core.GameException;

/**
 * Typed, composable shader nodes for M5.
 *
 * <p>Every method is a thin facade over a function in {@code shaders_src/include/nodes/}.
 * The method includes its family once and emits a single typed {@code rawCall}; the
 * shader emitter deduplicates includes and follows GLSL call dependencies.
 * Scalar Java arguments are wrapped into constant nodes on the anchor node's builder.
 * Numeric ranges documented below are also clamped inside GLSL, so out-of-range
 * inputs stay bounded even when they come from another graph node.</p>
 */
public final class Nodes {
    private Nodes() {
    }

    /** Multiple outputs of {@link #voronoi(Node)} / {@link #cellular(Node)}. Each value is a FLOAT node. */
    public static final class Voronoi {
        private final Node distance;
        private final Node cellId;
        private final Node edge;

        private Voronoi(Node distance, Node cellId, Node edge) {
            this.distance = distance;
            this.cellId = cellId;
            this.edge = edge;
        }

        /** Distance to the nearest feature point, clamped to 0..1. */
        public Node distance() {
            return distance;
        }

        /** Stable pseudo-random id of the winning cell, in 0..1. */
        public Node cellId() {
            return cellId;
        }

        /** Edge proximity: small near a cell boundary, larger at cell centres (0..1). */
        public Node edge() {
            return edge;
        }
    }

    /** Multiple outputs of {@link #wetness(Node, Node, Node)}. */
    public static final class Wetness {
        private final Node albedo;
        private final Node roughness;

        private Wetness(Node albedo, Node roughness) {
            this.albedo = albedo;
            this.roughness = roughness;
        }

        /** Darkened albedo (VEC3). */
        public Node albedo() {
            return albedo;
        }

        /** Reduced roughness (FLOAT), typically 0.04..1. */
        public Node roughness() {
            return roughness;
        }
    }

    private static Node requireNode(Node n, String method) {
        if (n == null) throw new GameException("Nodes." + method + ": node argument must not be null");
        return n;
    }

    private static int blendModeId(BlendMode mode) {
        if (mode == null) throw new GameException("Nodes.blend: mode must not be null");
        switch (mode) {
            case MULTIPLY: return 0;
            case SCREEN: return 1;
            case OVERLAY: return 2;
            case SOFT_LIGHT: return 3;
            case HARD_LIGHT: return 4;
            case ADD: return 5;
            case SUBTRACT: return 6;
            case DIFFERENCE: return 7;
            case DODGE: return 8;
            case BURN: return 9;
            case LIGHTEN: return 10;
            case DARKEN: return 11;
            default: throw new GameException("Nodes.blend: unsupported blend mode " + mode);
        }
    }

    private static int easingId(Easing easing) {
        if (easing == null) throw new GameException("Nodes.easing: easing must not be null");
        switch (easing) {
            case LINEAR: return 0;
            case EASE_IN_QUAD: return 1;
            case EASE_OUT_QUAD: return 2;
            case EASE_IN_OUT_QUAD: return 3;
            case EASE_IN_CUBIC: return 4;
            case EASE_OUT_CUBIC: return 5;
            case EASE_IN_OUT_CUBIC: return 6;
            case SMOOTHSTEP: return 7;
            case BOUNCE_OUT: return 8;
            case ELASTIC_OUT: return 9;
            default: throw new GameException("Nodes.easing: unsupported easing " + easing);
        }
    }

    // =====================================================================
    // Noise and patterns (noise.glsl)
    // =====================================================================

    /**
     * GLSL: {@code float nodesValueNoise(vec2 p)} / {@code float nodesValueNoise(vec3 p)}.
     * p is any continuous coordinate (no range limit); result is 0..1.
     */
    public static Node valueNoise(Node p) {
        return requireNode(p, "valueNoise").builder().include("noise.glsl")
                .rawCall("nodesValueNoise", Node.Type.FLOAT, p);
    }

    /**
     * GLSL: {@code float nodesPerlin(vec2 p)} / {@code float nodesPerlin(vec3 p)}.
     * p is any continuous coordinate (no range limit); result is approximately 0..1.
     */
    public static Node perlin(Node p) {
        return requireNode(p, "perlin").builder().include("noise.glsl")
                .rawCall("nodesPerlin", Node.Type.FLOAT, p);
    }

    /**
     * GLSL: {@code float nodesSimplex(vec2 v)} / {@code float nodesSimplex(vec3 v)}.
     * v is any continuous coordinate (no range limit); result is approximately 0..1.
     */
    public static Node simplex(Node p) {
        return requireNode(p, "simplex").builder().include("noise.glsl")
                .rawCall("nodesSimplex", Node.Type.FLOAT, p);
    }

    /**
     * GLSL: {@code float nodesWorley(vec2 p)} / {@code float nodesWorley(vec3 p)}.
     * p is any continuous coordinate (no range limit); distance result is clamped to 0..1.
     */
    public static Node worley(Node p) {
        return requireNode(p, "worley").builder().include("noise.glsl")
                .rawCall("nodesWorley", Node.Type.FLOAT, p);
    }

    /**
     * GLSL: {@code vec3 nodesVoronoiData(vec2|vec3 p)} exposed as three FLOAT nodes.
     * p is any continuous coordinate; distance, cellId and edge are all clamped to 0..1.
     */
    public static Voronoi voronoi(Node p) {
        requireNode(p, "voronoi");
        ShaderBuilder b = p.builder().include("noise.glsl");
        return new Voronoi(
                b.rawCall("nodesVoronoiDistance", Node.Type.FLOAT, p),
                b.rawCall("nodesVoronoiCellId", Node.Type.FLOAT, p),
                b.rawCall("nodesVoronoiEdge", Node.Type.FLOAT, p));
    }

    /**
     * GLSL: {@code vec3 nodesVoronoiData(vec2|vec3 p)} (cellular alias of voronoi).
     * p is any continuous coordinate; all three outputs are clamped to 0..1.
     */
    public static Voronoi cellular(Node p) {
        return voronoi(p);
    }

    /**
     * GLSL: {@code float nodesFbm(vec2|vec3 p, int octaves, float lacunarity, float gain)}.
     * p: unbounded coordinate; octaves 1..8; lacunarity > 0 (typ. 2); gain 0..1 (typ. 0.5).
     */
    public static Node fbm(Node p, int octaves, float lacunarity, float gain) {
        requireNode(p, "fbm");
        ShaderBuilder b = p.builder().include("noise.glsl");
        return b.rawCall("nodesFbm", Node.Type.FLOAT, p, b.i(octaves), b.f(lacunarity), b.f(gain));
    }

    /**
     * GLSL: {@code float nodesFbm(vec2|vec3 p, int octaves, float lacunarity, float gain)}.
     * Default call: octaves = 4, lacunarity = 2, gain = 0.5; p unbounded.
     */
    public static Node fbm(Node p) {
        return fbm(p, 4, 2.0f, 0.5f);
    }

    /**
     * GLSL: {@code float nodesFbm(vec2|vec3 p, int octaves, float lacunarity, float gain)}.
     * octaves 1..8; lacunarity fixed at 2, gain fixed at 0.5; p unbounded.
     */
    public static Node fbm(Node p, int octaves) {
        return fbm(p, octaves, 2.0f, 0.5f);
    }

    /**
     * GLSL: {@code float nodesRidged(vec2|vec3 p, int octaves)}.
     * p unbounded; octaves 1..8; result 0..1 with sharp ridge maxima.
     */
    public static Node ridged(Node p, int octaves) {
        requireNode(p, "ridged");
        ShaderBuilder b = p.builder().include("noise.glsl");
        return b.rawCall("nodesRidged", Node.Type.FLOAT, p, b.i(octaves));
    }

    /**
     * GLSL: {@code float nodesRidged(vec2|vec3 p, int octaves)}.
     * Default octaves = 4 (valid 1..8); p unbounded; result 0..1.
     */
    public static Node ridged(Node p) {
        return ridged(p, 4);
    }

    /**
     * GLSL: {@code float nodesBillow(vec2|vec3 p, int octaves)}.
     * p unbounded; octaves 1..8; result 0..1.
     */
    public static Node billow(Node p, int octaves) {
        requireNode(p, "billow");
        ShaderBuilder b = p.builder().include("noise.glsl");
        return b.rawCall("nodesBillow", Node.Type.FLOAT, p, b.i(octaves));
    }

    /**
     * GLSL: {@code float nodesBillow(vec2|vec3 p, int octaves)}.
     * Default octaves = 4 (valid 1..8); p unbounded; result 0..1.
     */
    public static Node billow(Node p) {
        return billow(p, 4);
    }

    /**
     * GLSL: {@code vec2 nodesCurl(vec2 p)} / {@code vec3 nodesCurl(vec3 p)}.
     * p unbounded; output type follows p.type(); derivative step is 0.01 (2D) or 0.02 (3D).
     */
    public static Node curl(Node p) {
        requireNode(p, "curl");
        Node.Type result = p.type() == Node.Type.VEC2 ? Node.Type.VEC2 : Node.Type.VEC3;
        return p.builder().include("noise.glsl").rawCall("nodesCurl", result, p);
    }

    /**
     * GLSL: {@code vec2 nodesDomainWarp(vec2 p, float strength)} / 3D overload.
     * p unbounded; strength typically 0..2 (clamped internally only by usage, not input).
     */
    public static Node domainWarp(Node p, float strength) {
        requireNode(p, "domainWarp");
        ShaderBuilder b = p.builder().include("noise.glsl");
        return b.rawCall("nodesDomainWarp", p.type() == Node.Type.VEC2 ? Node.Type.VEC2 : Node.Type.VEC3,
                p, b.f(strength));
    }

    /**
     * GLSL: {@code float nodesWhiteNoise(vec2|vec3 p)}.
     * p unbounded; hash of floor(p), result 0..1.
     */
    public static Node whiteNoise(Node p) {
        return requireNode(p, "whiteNoise").builder().include("noise.glsl")
                .rawCall("nodesWhiteNoise", Node.Type.FLOAT, p);
    }

    /**
     * GLSL: {@code float nodesBlueNoise(vec2 screenUv)}.
     * screenUv should be 0..1 screen coordinates; result 0..1, no temporal state.
     */
    public static Node blueNoise(Node screenUv) {
        return requireNode(screenUv, "blueNoise").builder().include("noise.glsl")
                .rawCall("nodesBlueNoise", Node.Type.FLOAT, screenUv);
    }

    /**
     * GLSL: {@code float nodesHashValue(float|vec2|vec3 p)}.
     * p unbounded (floats or vectors); deterministic 0..1 hash.
     */
    public static Node hash(Node p) {
        return requireNode(p, "hash").builder().include("noise.glsl")
                .rawCall("nodesHashValue", Node.Type.FLOAT, p);
    }

    /**
     * GLSL: {@code float nodesChecker(vec2 uv, float scale)}.
     * uv 0..1 or world-scaled; scale > 0 (clamped to at least 0.001); result 0 or 1.
     */
    public static Node checker(Node uv, float scale) {
        requireNode(uv, "checker");
        ShaderBuilder b = uv.builder().include("noise.glsl");
        return b.rawCall("nodesChecker", Node.Type.FLOAT, uv, b.f(scale));
    }

    /**
     * GLSL: {@code float nodesChecker(vec2 uv, float scale)}.
     * uv 0..1 or world-scaled; default scale = 1 (> 0); result 0 or 1.
     */
    public static Node checker(Node uv) {
        return checker(uv, 1.0f);
    }

    /**
     * GLSL: {@code float nodesStripes(vec2 uv, float count)}.
     * uv 0..1; count > 0 (clamped to at least 0.001); anti-aliased result 0..1 along uv.x.
     */
    public static Node stripes(Node uv, float count) {
        requireNode(uv, "stripes");
        ShaderBuilder b = uv.builder().include("noise.glsl");
        return b.rawCall("nodesStripes", Node.Type.FLOAT, uv, b.f(count));
    }

    /**
     * GLSL: {@code float nodesStripes(vec2 uv, float count)}.
     * uv 0..1; default count = 8 (> 0); result 0..1 along uv.x.
     */
    public static Node stripes(Node uv) {
        return stripes(uv, 8.0f);
    }

    /**
     * GLSL: {@code float nodesGrid(vec2 uv, float thickness)}.
     * uv 0..1 or world-scaled; thickness 0..0.5 (clamped to at least 0.0001); result 0..1.
     */
    public static Node grid(Node uv, float thickness) {
        requireNode(uv, "grid");
        ShaderBuilder b = uv.builder().include("noise.glsl");
        return b.rawCall("nodesGrid", Node.Type.FLOAT, uv, b.f(thickness));
    }

    /**
     * GLSL: {@code float nodesGrid(vec2 uv, float thickness)}.
     * uv 0..1 or world-scaled; default thickness = 0.02 (valid 0..0.5); result 0..1.
     */
    public static Node grid(Node uv) {
        return grid(uv, 0.02f);
    }

    /**
     * GLSL: {@code float nodesBricks(vec2 uv, float rows, float mortar)}.
     * uv 0..1; rows >= 1; mortar 0..0.5; result 1 inside bricks, 0 in joints.
     */
    public static Node bricks(Node uv, float rows, float mortar) {
        requireNode(uv, "bricks");
        ShaderBuilder b = uv.builder().include("noise.glsl");
        return b.rawCall("nodesBricks", Node.Type.FLOAT, uv, b.f(rows), b.f(mortar));
    }

    /**
     * GLSL: {@code float nodesBricks(vec2 uv, float rows, float mortar)}.
     * uv 0..1; rows >= 1; default mortar = 0.03 (valid 0..0.5).
     */
    public static Node bricks(Node uv, float rows) {
        return bricks(uv, rows, 0.03f);
    }

    /**
     * GLSL: {@code float nodesHexagons(vec2 uv)}.
     * uv 0..1 or world-scaled (no limit); result 0..1, 1 at hex centres.
     */
    public static Node hexagons(Node uv) {
        return requireNode(uv, "hexagons").builder().include("noise.glsl")
                .rawCall("nodesHexagons", Node.Type.FLOAT, uv);
    }

    /**
     * GLSL: {@code float nodesDots(vec2 uv)}.
     * uv 0..1 or world-scaled (no limit); result 0..1 circular dot mask.
     */
    public static Node dots(Node uv) {
        return requireNode(uv, "dots").builder().include("noise.glsl")
                .rawCall("nodesDots", Node.Type.FLOAT, uv);
    }

    /**
     * GLSL: {@code float nodesGradient(vec2 uv, vec2 dir)}.
     * uv 0..1; dir any non-zero 2D direction (normalised internally); result 0..1.
     */
    public static Node gradient(Node uv, Node dir) {
        return requireNode(uv, "gradient").builder().include("noise.glsl")
                .rawCall("nodesGradient", Node.Type.FLOAT, uv, dir);
    }

    /**
     * GLSL: {@code float nodesMarble(vec2|vec3 p)}.
     * p unbounded (usually world position); 4 fBm octaves internally; result 0..1.
     */
    public static Node marble(Node p) {
        return requireNode(p, "marble").builder().include("noise.glsl")
                .rawCall("nodesMarble", Node.Type.FLOAT, p);
    }

    /**
     * GLSL: {@code float nodesWood(vec2|vec3 p)}.
     * p unbounded (usually world position); 3 fBm octaves internally; result 0..1.
     */
    public static Node wood(Node p) {
        return requireNode(p, "wood").builder().include("noise.glsl")
                .rawCall("nodesWood", Node.Type.FLOAT, p);
    }

    /**
     * GLSL: {@code float nodesClouds(vec2|vec3 p)}.
     * p unbounded; 5 fBm octaves with 0.35 domain warp; result 0..1.
     */
    public static Node clouds(Node p) {
        return requireNode(p, "clouds").builder().include("noise.glsl")
                .rawCall("nodesClouds", Node.Type.FLOAT, p);
    }

    /**
     * GLSL: {@code float nodesLava(vec2|vec3 p)}.
     * p unbounded; 4 fBm octaves with 0.6 domain warp; result 0..1 hot areas.
     */
    public static Node lava(Node p) {
        return requireNode(p, "lava").builder().include("noise.glsl")
                .rawCall("nodesLava", Node.Type.FLOAT, p);
    }

    /**
     * GLSL: {@code float nodesCaustics(vec2|vec3 p, float t)}.
     * p unbounded (usually world XZ); t is seconds and unbounded; result 0..1.
     */
    public static Node caustics(Node p, Node time) {
        return requireNode(p, "caustics").builder().include("noise.glsl")
                .rawCall("nodesCaustics", Node.Type.FLOAT, p, time);
    }

    /**
     * GLSL: {@code float nodesCaustics(vec2|vec3 p, float t)}.
     * p unbounded; t seconds wrapped as a constant node; result 0..1.
     */
    public static Node caustics(Node p, float time) {
        ShaderBuilder b = requireNode(p, "caustics").builder().include("noise.glsl");
        return b.rawCall("nodesCaustics", Node.Type.FLOAT, p, b.f(time));
    }

    /**
     * GLSL: {@code float nodesWaves(vec2 p, float t)}.
     * p unbounded UV/world coordinates; t seconds unbounded; result 0..1 height.
     */
    public static Node waves(Node p, Node time) {
        return requireNode(p, "waves").builder().include("noise.glsl")
                .rawCall("nodesWaves", Node.Type.FLOAT, p, time);
    }

    /**
     * GLSL: {@code float nodesWaves(vec2 p, float t)}.
     * p unbounded; t seconds wrapped as a constant node; result 0..1.
     */
    public static Node waves(Node p, float time) {
        ShaderBuilder b = requireNode(p, "waves").builder().include("noise.glsl");
        return b.rawCall("nodesWaves", Node.Type.FLOAT, p, b.f(time));
    }

    /**
     * GLSL: {@code float nodesRipples(vec2 p, float t)}.
     * p unbounded (tiled per unit); t seconds unbounded; result 0..1.
     */
    public static Node ripples(Node p, Node time) {
        return requireNode(p, "ripples").builder().include("noise.glsl")
                .rawCall("nodesRipples", Node.Type.FLOAT, p, time);
    }

    /**
     * GLSL: {@code float nodesRipples(vec2 p, float t)}.
     * p unbounded; t seconds wrapped as a constant node; result 0..1.
     */
    public static Node ripples(Node p, float time) {
        ShaderBuilder b = requireNode(p, "ripples").builder().include("noise.glsl");
        return b.rawCall("nodesRipples", Node.Type.FLOAT, p, b.f(time));
    }

    /**
     * GLSL: {@code float nodesScanlines(vec2 uv)}.
     * uv 0..1 screen UV (y drives the 800-cycle pattern); result 0..1.
     */
    public static Node scanlines(Node uv) {
        return requireNode(uv, "scanlines").builder().include("noise.glsl")
                .rawCall("nodesScanlines", Node.Type.FLOAT, uv);
    }

    // =====================================================================
    // UV operations (uv.glsl)
    // =====================================================================

    /**
     * GLSL: {@code vec2 nodesTile(vec2 uv, float x, float y)}.
     * uv any coordinate; x/y must be > 0 (clamped to at least 0.0001); result is fract(uv * (x,y)).
     */
    public static Node tile(Node uv, float x, float y) {
        requireNode(uv, "tile");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesTile", Node.Type.VEC2, uv, b.f(x), b.f(y));
    }

    /**
     * GLSL: {@code vec2 nodesTile(vec2 uv, float x, float y)}.
     * uv any coordinate; default x = y = 2 (> 0).
     */
    public static Node tile(Node uv, float scale) {
        return tile(uv, scale, scale);
    }

    /**
     * GLSL: {@code vec2 nodesUvOffset(vec2 uv, vec2 v)}.
     * uv and v are unbounded 2D coordinates; result is uv + v.
     */
    public static Node offset(Node uv, Node v) {
        return requireNode(uv, "offset").builder().include("uv.glsl")
                .rawCall("nodesUvOffset", Node.Type.VEC2, uv, v);
    }

    /**
     * GLSL: {@code vec2 nodesUvOffset(vec2 uv, vec2 v)}.
     * uv unbounded; v built from two float offsets (no limit).
     */
    public static Node offset(Node uv, float x, float y) {
        ShaderBuilder b = requireNode(uv, "offset").builder().include("uv.glsl");
        return b.rawCall("nodesUvOffset", Node.Type.VEC2, uv, b.v2(x, y));
    }

    /**
     * GLSL: {@code vec2 nodesRotateUv(vec2 uv, float angleRadians)}.
     * uv any coordinate; angle in RADIANS (unbounded); rotates around the origin.
     */
    public static Node rotate(Node uv, float angleRadians) {
        requireNode(uv, "rotate");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesRotateUv", Node.Type.VEC2, uv, b.f(angleRadians));
    }

    /**
     * GLSL: {@code vec2 nodesRotateUv(vec2 uv, float angleRadians)}.
     * uv any coordinate; angle node in RADIANS (unbounded).
     */
    public static Node rotate(Node uv, Node angleRadians) {
        return requireNode(uv, "rotate").builder().include("uv.glsl")
                .rawCall("nodesRotateUv", Node.Type.VEC2, uv, angleRadians);
    }

    /**
     * GLSL: {@code vec2 nodesScaleUv(vec2 uv, float s)}.
     * uv any coordinate; s > 0 (clamped to at least 0.00001).
     */
    public static Node scale(Node uv, float s) {
        requireNode(uv, "scale");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesScaleUv", Node.Type.VEC2, uv, b.f(s));
    }

    /**
     * GLSL: {@code vec2 nodesScaleUv(vec2 uv, float s)}.
     * uv any coordinate; s is a FLOAT node, must be > 0 in practice.
     */
    public static Node scale(Node uv, Node s) {
        return requireNode(uv, "scale").builder().include("uv.glsl")
                .rawCall("nodesScaleUv", Node.Type.VEC2, uv, s);
    }

    /**
     * GLSL: {@code vec2 nodesPolar(vec2 uv)}.
     * uv 0..1; returns (radius 0..1.414, angle 0..1 mapped from -pi..pi).
     */
    public static Node polar(Node uv) {
        return requireNode(uv, "polar").builder().include("uv.glsl")
                .rawCall("nodesPolar", Node.Type.VEC2, uv);
    }

    /**
     * GLSL: {@code vec2 nodesSpherical(vec3 dir)}.
     * dir any non-zero direction (normalised internally); returns (longitude, latitude) in 0..1.
     */
    public static Node spherical(Node dir) {
        return requireNode(dir, "spherical").builder().include("uv.glsl")
                .rawCall("nodesSpherical", Node.Type.VEC2, dir);
    }

    /**
     * GLSL: {@code vec2 nodesFlipbook(vec2 uv, int cols, int rows, int frame)}.
     * uv 0..1; cols/rows >= 1; frame 0..cols*rows-1 (clamped); result 0..1.
     */
    public static Node flipbook(Node uv, int cols, int rows, int frame) {
        requireNode(uv, "flipbook");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesFlipbook", Node.Type.VEC2, uv, b.i(cols), b.i(rows), b.i(frame));
    }

    /**
     * GLSL: {@code vec2 nodesFlipbook(vec2 uv, int cols, int rows, int frame)}.
     * uv 0..1; cols/rows >= 1; frame is an INT node clamped to 0..cols*rows-1.
     */
    public static Node flipbook(Node uv, int cols, int rows, Node frame) {
        requireNode(uv, "flipbook");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesFlipbook", Node.Type.VEC2, uv, b.i(cols), b.i(rows), frame);
    }

    /**
     * GLSL: {@code vec2 nodesParallax(vec2 uv, sampler2D heightMap, vec3 viewDir, float scale)}.
     * uv 0..1; heightMap stores 0..1; viewDir tangent-space (z along normal); scale >= 0.
     */
    public static Node parallax(Node uv, Node heightMap, float scale) {
        requireNode(uv, "parallax");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesParallax", Node.Type.VEC2, uv, heightMap, b.viewDir(), b.f(scale));
    }

    /**
     * GLSL: {@code vec2 nodesParallaxOcclusion(vec2 uv, sampler2D heightMap, vec3 viewDir, float scale, int steps)}.
     * uv 0..1; heightMap 0..1; scale >= 0; steps 2..32 (loop capped at 32).
     */
    public static Node parallaxOcclusion(Node uv, Node heightMap, float scale, int steps) {
        requireNode(uv, "parallaxOcclusion");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesParallaxOcclusion", Node.Type.VEC2, uv, heightMap, b.viewDir(),
                b.f(scale), b.i(steps));
    }

    /**
     * GLSL: {@code vec2 nodesFlow(vec2 uv, sampler2D flowmap, float t)}.
     * uv 0..1; flowmap RG encodes direction in 0..1; t is seconds (unbounded).
     */
    public static Node flow(Node uv, Node flowmap, Node time) {
        return requireNode(uv, "flow").builder().include("uv.glsl")
                .rawCall("nodesFlow", Node.Type.VEC2, uv, flowmap, time);
    }

    /**
     * GLSL: {@code vec2 nodesFlow(vec2 uv, sampler2D flowmap, float t)}.
     * uv 0..1; flowmap RG 0..1; t is seconds wrapped as a constant node.
     */
    public static Node flow(Node uv, Node flowmap, float time) {
        ShaderBuilder b = requireNode(uv, "flow").builder().include("uv.glsl");
        return b.rawCall("nodesFlow", Node.Type.VEC2, uv, flowmap, b.f(time));
    }

    /**
     * GLSL: {@code vec2 nodesDistort(vec2 uv, vec2|float noise, float strength)}.
     * uv 0..1; noise may be VEC2 or FLOAT; strength typically -1..1 (no hard clamp).
     */
    public static Node distort(Node uv, Node noise, float strength) {
        requireNode(uv, "distort");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesDistort", Node.Type.VEC2, uv, noise, b.f(strength));
    }

    /**
     * GLSL: {@code vec2 nodesDistort(vec2 uv, vec2|float noise, float strength)}.
     * uv 0..1; noise may be VEC2 or FLOAT; strength is a FLOAT node.
     */
    public static Node distort(Node uv, Node noise, Node strength) {
        return requireNode(uv, "distort").builder().include("uv.glsl")
                .rawCall("nodesDistort", Node.Type.VEC2, uv, noise, strength);
    }

    /**
     * GLSL: {@code vec2 nodesTriplanarUv(vec3 pos, vec3 normal)}.
     * pos any world coordinate; normal any non-zero vector (dominant axis selects the plane).
     */
    public static Node triplanarUv(Node pos, Node normal) {
        return requireNode(pos, "triplanarUv").builder().include("uv.glsl")
                .rawCall("nodesTriplanarUv", Node.Type.VEC2, pos, normal);
    }

    /**
     * GLSL: {@code vec2 nodesWorldUv(vec3 pos, int plane)}.
     * pos any world coordinate; plane 0 = XZ, 1 = XY, 2 = YZ (clamped to 0..2).
     */
    public static Node worldUv(Node pos, int plane) {
        requireNode(pos, "worldUv");
        ShaderBuilder b = pos.builder().include("uv.glsl");
        return b.rawCall("nodesWorldUv", Node.Type.VEC2, pos, b.i(plane));
    }

    /**
     * GLSL: {@code vec2 nodesWorldUv(vec3 pos, int plane)}.
     * pos any world coordinate; plane is an INT node in 0..2.
     */
    public static Node worldUv(Node pos, Node plane) {
        return requireNode(pos, "worldUv").builder().include("uv.glsl")
                .rawCall("nodesWorldUv", Node.Type.VEC2, pos, plane);
    }

    /**
     * GLSL: {@code vec2 nodesPixelate(vec2 uv, vec2 resolution)}.
     * uv 0..1; resolution components >= 1 (clamped); result is snapped cell-centre UV.
     */
    public static Node pixelate(Node uv, Node resolution) {
        return requireNode(uv, "pixelate").builder().include("uv.glsl")
                .rawCall("nodesPixelate", Node.Type.VEC2, uv, resolution);
    }

    /**
     * GLSL: {@code vec2 nodesPixelate(vec2 uv, float resolution)}.
     * uv 0..1; resolution >= 1 (clamped); returns square cell-centre UV.
     */
    public static Node pixelate(Node uv, float resolution) {
        requireNode(uv, "pixelate");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesPixelate", Node.Type.VEC2, uv, b.f(resolution));
    }

    /**
     * GLSL: {@code vec2 nodesMirror(vec2 uv)}.
     * uv any coordinate (mirrored with period 2); result 0..1.
     */
    public static Node mirror(Node uv) {
        return requireNode(uv, "mirror").builder().include("uv.glsl")
                .rawCall("nodesMirror", Node.Type.VEC2, uv);
    }

    /**
     * GLSL: {@code vec2 nodesKaleidoscope(vec2 uv, int segments)}.
     * uv 0..1; segments >= 2 (clamped); result 0..1.
     */
    public static Node kaleidoscope(Node uv, int segments) {
        requireNode(uv, "kaleidoscope");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesKaleidoscope", Node.Type.VEC2, uv, b.i(segments));
    }

    /**
     * GLSL: {@code vec2 nodesSwirl(vec2 uv, float strength)}.
     * uv 0..1; strength is radians at the centre, typically -6.28..6.28 (no clamp).
     */
    public static Node swirl(Node uv, float strength) {
        requireNode(uv, "swirl");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesSwirl", Node.Type.VEC2, uv, b.f(strength));
    }

    // =====================================================================
    // Colour (color.glsl)
    // =====================================================================

    /**
     * GLSL: {@code vec3 nodesRgbToHsv(vec3 c)}.
     * c is clamped to 0..1; returns (hue 0..1, saturation 0..1, value 0..1).
     */
    public static Node rgbToHsv(Node c) {
        return requireNode(c, "rgbToHsv").builder().include("color.glsl")
                .rawCall("nodesRgbToHsv", Node.Type.VEC3, c);
    }

    /**
     * GLSL: {@code vec3 nodesHsvToRgb(vec3 hsv)}.
     * hsv components are (hue 0..1 wrapped, saturation 0..1, value 0..1); result is 0..1 RGB.
     */
    public static Node hsvToRgb(Node c) {
        return requireNode(c, "hsvToRgb").builder().include("color.glsl")
                .rawCall("nodesHsvToRgb", Node.Type.VEC3, c);
    }

    /**
     * GLSL: {@code vec3 nodesHueShift(vec3 c, float degrees)}.
     * c clamped 0..1; degrees may be any value (360 is a full turn); result 0..1.
     */
    public static Node hueShift(Node c, float degrees) {
        requireNode(c, "hueShift");
        ShaderBuilder b = c.builder().include("color.glsl");
        return b.rawCall("nodesHueShift", Node.Type.VEC3, c, b.f(degrees));
    }

    /**
     * GLSL: {@code vec3 nodesSaturation(vec3 c, float f)}.
     * c clamped 0..1; f 0 = greyscale, 1 = original, > 1 boosts (no upper clamp); result 0..1.
     */
    public static Node saturation(Node c, float f) {
        requireNode(c, "saturation");
        ShaderBuilder b = c.builder().include("color.glsl");
        return b.rawCall("nodesSaturation", Node.Type.VEC3, c, b.f(f));
    }

    /**
     * GLSL: {@code vec3 nodesContrast(vec3 c, float f)}.
     * c clamped 0..1; f >= 0 (0 = flat grey, 1 = unchanged); result 0..1.
     */
    public static Node contrast(Node c, float f) {
        requireNode(c, "contrast");
        ShaderBuilder b = c.builder().include("color.glsl");
        return b.rawCall("nodesContrast", Node.Type.VEC3, c, b.f(f));
    }

    /**
     * GLSL: {@code vec3 nodesBrightness(vec3 c, float f)}.
     * c clamped 0..1; f >= 0 (1 = unchanged); result clamped 0..1.
     */
    public static Node brightness(Node c, float f) {
        requireNode(c, "brightness");
        ShaderBuilder b = c.builder().include("color.glsl");
        return b.rawCall("nodesBrightness", Node.Type.VEC3, c, b.f(f));
    }

    /**
     * GLSL: {@code vec3 nodesLevels(vec3 c, vec2 inRange, vec2 outRange, float gamma)}.
     * c 0..1; inRange/outRange are (black, white) points in 0..1 with white > black;
     * gamma > 0 (typ. 1..2.2); result 0..1.
     */
    public static Node levels(Node c, Node inRange, Node outRange, float gamma) {
        requireNode(c, "levels");
        ShaderBuilder b = c.builder().include("color.glsl");
        return b.rawCall("nodesLevels", Node.Type.VEC3, c, inRange, outRange, b.f(gamma));
    }

    /**
     * GLSL: {@code vec3 nodesLevels(vec3 c, vec2 inRange, vec2 outRange, float gamma)}.
     * c 0..1; inLow/inHigh/outLow/outHigh each 0..1 with high > low; gamma > 0 (typ. 1..2.2).
     */
    public static Node levels(Node c, float inLow, float inHigh, float outLow, float outHigh, float gamma) {
        ShaderBuilder b = requireNode(c, "levels").builder().include("color.glsl");
        return b.rawCall("nodesLevels", Node.Type.VEC3, c,
                b.v2(inLow, inHigh), b.v2(outLow, outHigh), b.f(gamma));
    }

    /**
     * GLSL: {@code vec3 nodesInvert(vec3 c)}.
     * c clamped 0..1; result is 1 - c.
     */
    public static Node invert(Node c) {
        return requireNode(c, "invert").builder().include("color.glsl")
                .rawCall("nodesInvert", Node.Type.VEC3, c);
    }

    /**
     * GLSL: {@code vec3 nodesInvert(vec3 c, float amount)}.
     * c clamped 0..1; amount 0..1 (0 = no change, 1 = full inversion).
     */
    public static Node invert(Node c, float amount) {
        requireNode(c, "invert");
        ShaderBuilder b = c.builder().include("color.glsl");
        return b.rawCall("nodesInvert", Node.Type.VEC3, c, b.f(amount));
    }

    /**
     * GLSL: {@code vec3 nodesDesaturate(vec3 c, float amount)}.
     * c clamped 0..1; amount 0..1 (0 = original, 1 = luminance grey); result 0..1.
     */
    public static Node desaturate(Node c, float amount) {
        requireNode(c, "desaturate");
        ShaderBuilder b = c.builder().include("color.glsl");
        return b.rawCall("nodesDesaturate", Node.Type.VEC3, c, b.f(amount));
    }

    /**
     * GLSL: {@code vec3 nodesDesaturate(vec3 c, float amount)}.
     * c clamped 0..1; default amount = 1 (full desaturation); result 0..1.
     */
    public static Node desaturate(Node c) {
        return desaturate(c, 1.0f);
    }

    /**
     * GLSL: {@code vec3 nodesGrayscale(vec3 c)}.
     * c clamped 0..1; Rec.709 luma weights; result is grey in 0..1.
     */
    public static Node grayscale(Node c) {
        return requireNode(c, "grayscale").builder().include("color.glsl")
                .rawCall("nodesGrayscale", Node.Type.VEC3, c);
    }

    /**
     * GLSL: {@code vec3 nodesPosterize(vec3 c, int steps)}.
     * c clamped 0..1; steps 2..16 (clamped); result 0..1.
     */
    public static Node posterize(Node c, int steps) {
        requireNode(c, "posterize");
        ShaderBuilder b = c.builder().include("color.glsl");
        return b.rawCall("nodesPosterize", Node.Type.VEC3, c, b.i(steps));
    }

    /**
     * GLSL: {@code vec3 nodesThreshold(vec3 c, float t)}.
     * c 0..1; t >= 0 (typ. 0..1); per-channel result is 0 or 1.
     */
    public static Node threshold(Node c, float t) {
        requireNode(c, "threshold");
        ShaderBuilder b = c.builder().include("color.glsl");
        return b.rawCall("nodesThreshold", Node.Type.VEC3, c, b.f(t));
    }

    /**
     * GLSL: {@code vec3 nodesTint(vec3 c, vec3 tintColor)}.
     * c 0..1; tintColor >= 0 component-wise (no upper limit); result may exceed 1 for HDR tints.
     */
    public static Node tint(Node c, Node color) {
        return requireNode(c, "tint").builder().include("color.glsl")
                .rawCall("nodesTint", Node.Type.VEC3, c, color);
    }

    /**
     * GLSL: {@code vec3 nodesColorize(vec3 c, vec3 color)} / {@code vec3 nodesColorize(float c, vec3 color)}.
     * c is FLOAT 0..1 or VEC3 (luma is used); color >= 0; result 0..1.
     */
    public static Node colorize(Node c, Node color) {
        return requireNode(c, "colorize").builder().include("color.glsl")
                .rawCall("nodesColorize", Node.Type.VEC3, c, color);
    }

    /**
     * GLSL: {@code vec4 nodesGradientMap(float value, sampler2D gradient)}.
     * value clamped 0..1 and sampled along the gradient's x axis at v = 0.5; result is the full texel (VEC4).
     */
    public static Node gradientMap(Node value, Node gradient) {
        return requireNode(value, "gradientMap").builder().include("color.glsl")
                .rawCall("nodesGradientMap", Node.Type.VEC4, value, gradient);
    }

    /**
     * GLSL: {@code vec3 nodesGradientMapRgb(float value, sampler2D gradient)}.
     * value clamped 0..1; gradient sampled at v = 0.5; RGB-only convenience (VEC3).
     */
    public static Node gradientMapRgb(Node value, Node gradient) {
        return requireNode(value, "gradientMapRgb").builder().include("color.glsl")
                .rawCall("nodesGradientMapRgb", Node.Type.VEC3, value, gradient);
    }

    /**
     * GLSL: {@code vec3 nodesBlend(vec3 a, vec3 b, int mode)} / vec4 overload.
     * a/b are 0..1; mode is BlendMode (12 modes, MULTIPLY=0 .. DARKEN=11); result 0..1.
     */
    public static Node blend(Node a, Node b, BlendMode mode) {
        requireNode(a, "blend");
        ShaderBuilder sb = a.builder().include("color.glsl");
        Node.Type t = a.type() == Node.Type.VEC4 ? Node.Type.VEC4 : Node.Type.VEC3;
        return sb.rawCall("nodesBlend", t, a, b, sb.i(blendModeId(mode)));
    }

    /**
     * GLSL: {@code vec3 nodesBlend(vec3 a, vec3 b, int mode)} / vec4 overload.
     * a/b are 0..1; mode 0..11 (see BlendMode); result 0..1.
     */
    public static Node blend(Node a, Node b, int mode) {
        requireNode(a, "blend");
        ShaderBuilder sb = a.builder().include("color.glsl");
        Node.Type t = a.type() == Node.Type.VEC4 ? Node.Type.VEC4 : Node.Type.VEC3;
        return sb.rawCall("nodesBlend", t, a, b, sb.i(Math.max(0, Math.min(11, mode))));
    }

    /**
     * GLSL: {@code vec3 nodesPalette(float t, vec3 a, vec3 b, vec3 c, vec3 d)}.
     * t clamped 0..1 (four stops at 0, 1/3, 2/3, 1); a..d are 0..1 colours; result 0..1.
     */
    public static Node palette(Node t, Node a, Node b, Node c, Node d) {
        return requireNode(t, "palette").builder().include("color.glsl")
                .rawCall("nodesPalette", Node.Type.VEC3, t, a, b, c, d);
    }

    /**
     * GLSL: {@code vec3 nodesLut(vec3 color, sampler2D lutTex)}.
     * color clamped 0..1; lutTex is a 256x16 strip (red = x, blue = one of 16 rows); result 0..1.
     */
    public static Node lut(Node color, Node lutTex) {
        return requireNode(color, "lut").builder().include("color.glsl")
                .rawCall("nodesLut", Node.Type.VEC3, color, lutTex);
    }

    /**
     * GLSL: {@code vec3 nodesToLinear(vec3 c)}.
     * c is sRGB encoded 0..1; result is linear 0..1 (piecewise IEC 61966-2-1).
     */
    public static Node toLinear(Node c) {
        return requireNode(c, "toLinear").builder().include("color.glsl")
                .rawCall("nodesToLinear", Node.Type.VEC3, c);
    }

    /**
     * GLSL: {@code vec3 nodesToSrgb(vec3 c)}.
     * c is linear >= 0; result is sRGB encoded and clamped 0..1.
     */
    public static Node toSrgb(Node c) {
        return requireNode(c, "toSrgb").builder().include("color.glsl")
                .rawCall("nodesToSrgb", Node.Type.VEC3, c);
    }

    /**
     * GLSL: {@code vec3 nodesTemperature(float kelvin)}.
     * kelvin clamped to 1000..12000 K; result is an approximate linear RGB tint 0..1.
     */
    public static Node temperature(Node kelvin) {
        return requireNode(kelvin, "temperature").builder().include("color.glsl")
                .rawCall("nodesTemperature", Node.Type.VEC3, kelvin);
    }

    /**
     * GLSL: {@code vec3 nodesTonemapAgx(vec3 c)}.
     * c is linear HDR >= 0 (no upper limit); result is display-referred and clamped 0..1.
     */
    public static Node tonemapAgx(Node c) {
        return requireNode(c, "tonemapAgx").builder().include("color.glsl")
                .rawCall("nodesTonemapAgx", Node.Type.VEC3, c);
    }

    /**
     * GLSL: {@code vec3 nodesTonemapAces(vec3 c)}.
     * c is linear HDR >= 0 (no upper limit); result is display-referred and clamped 0..1.
     */
    public static Node tonemapAces(Node c) {
        return requireNode(c, "tonemapAces").builder().include("color.glsl")
                .rawCall("nodesTonemapAces", Node.Type.VEC3, c);
    }

    // =====================================================================
    // Lighting and surface helpers (surface.glsl)
    // =====================================================================

    /**
     * GLSL: {@code float nodesFresnel(vec3 N, vec3 V, float power)}.
     * N/V are normalised internally; power > 0 (typ. 2..8); result 0..1.
     */
    public static Node fresnel(Node normal, Node viewDir, float power) {
        requireNode(normal, "fresnel");
        ShaderBuilder b = normal.builder().include("surface.glsl");
        return b.rawCall("nodesFresnel", Node.Type.FLOAT, normal, viewDir, b.f(power));
    }

    /**
     * GLSL: {@code float nodesFresnel(vec3 N, vec3 V, float power)}.
     * N/V normalised internally; default power = 3 (> 0); result 0..1.
     */
    public static Node fresnel(Node normal, Node viewDir) {
        return fresnel(normal, viewDir, 3.0f);
    }

    /**
     * GLSL: {@code float nodesRim(vec3 N, vec3 V, float power)}.
     * N/V normalised internally; power > 0 (typ. 1..8); result 0..1.
     */
    public static Node rim(Node normal, Node viewDir, float power) {
        requireNode(normal, "rim");
        ShaderBuilder b = normal.builder().include("surface.glsl");
        return b.rawCall("nodesRim", Node.Type.FLOAT, normal, viewDir, b.f(power));
    }

    /**
     * GLSL: {@code float nodesRim(vec3 N, vec3 V, float power)}.
     * N/V normalised internally; default power = 2 (> 0); result 0..1.
     */
    public static Node rim(Node normal, Node viewDir) {
        return rim(normal, viewDir, 2.0f);
    }

    /**
     * GLSL: {@code float nodesLambert(vec3 N, vec3 L)}.
     * N/L normalised internally; result max(dot(N,L), 0) in 0..1.
     */
    public static Node lambert(Node normal, Node lightDir) {
        return requireNode(normal, "lambert").builder().include("surface.glsl")
                .rawCall("nodesLambert", Node.Type.FLOAT, normal, lightDir);
    }

    /**
     * GLSL: {@code float nodesHalfLambert(vec3 N, vec3 L)}.
     * N/L normalised internally; result (0.5 + 0.5*dot)^2 in 0..1.
     */
    public static Node halfLambert(Node normal, Node lightDir) {
        return requireNode(normal, "halfLambert").builder().include("surface.glsl")
                .rawCall("nodesHalfLambert", Node.Type.FLOAT, normal, lightDir);
    }

    /**
     * GLSL: {@code float nodesPhong(vec3 N, vec3 L, vec3 V, float shininess)}.
     * Directions normalised internally; shininess >= 1 (typ. 4..128); result 0..1.
     */
    public static Node phong(Node normal, Node lightDir, Node viewDir, float shininess) {
        requireNode(normal, "phong");
        ShaderBuilder b = normal.builder().include("surface.glsl");
        return b.rawCall("nodesPhong", Node.Type.FLOAT, normal, lightDir, viewDir, b.f(shininess));
    }

    /**
     * GLSL: {@code float nodesBlinn(vec3 N, vec3 L, vec3 V, float shininess)}.
     * Directions normalised internally; shininess >= 1 (typ. 4..128); result 0..1.
     */
    public static Node blinn(Node normal, Node lightDir, Node viewDir, float shininess) {
        requireNode(normal, "blinn");
        ShaderBuilder b = normal.builder().include("surface.glsl");
        return b.rawCall("nodesBlinn", Node.Type.FLOAT, normal, lightDir, viewDir, b.f(shininess));
    }

    /**
     * GLSL: {@code float nodesGgx(vec3 N, vec3 L, vec3 V, float roughness)}.
     * Directions normalised internally; roughness clamped 0.04..1; result 0..1 (F0 = 0.04).
     */
    public static Node ggx(Node normal, Node lightDir, Node viewDir, float roughness) {
        requireNode(normal, "ggx");
        ShaderBuilder b = normal.builder().include("surface.glsl");
        return b.rawCall("nodesGgx", Node.Type.FLOAT, normal, lightDir, viewDir, b.f(roughness));
    }

    /**
     * GLSL: {@code float nodesToon(float ndotl, int steps)}.
     * ndotl clamped 0..1; steps 2..8 (clamped); result is a quantised 0..1 value.
     */
    public static Node toon(Node ndotl, int steps) {
        requireNode(ndotl, "toon");
        ShaderBuilder b = ndotl.builder().include("surface.glsl");
        return b.rawCall("nodesToon", Node.Type.FLOAT, ndotl, b.i(steps));
    }

    /**
     * GLSL: {@code vec3 nodesToonRamp(float ndotl, sampler2D rampTex)}.
     * ndotl clamped 0..1 and sampled along the ramp's x axis at v = 0.5; result VEC3.
     */
    public static Node toonRamp(Node ndotl, Node rampTex) {
        return requireNode(ndotl, "toonRamp").builder().include("surface.glsl")
                .rawCall("nodesToonRamp", Node.Type.VEC3, ndotl, rampTex);
    }

    /**
     * GLSL: {@code vec3 nodesMatcap(vec3 N, sampler2D tex)}.
     * N any view-space normal (normalised internally); tex sampled with a unit-sphere projection; result VEC3.
     */
    public static Node matcap(Node normal, Node tex) {
        return requireNode(normal, "matcap").builder().include("surface.glsl")
                .rawCall("nodesMatcap", Node.Type.VEC3, normal, tex);
    }

    /**
     * GLSL: {@code vec3 nodesFakeSss(vec3 N, vec3 L, vec3 V, float thickness, vec3 color)}.
     * Directions normalised internally; thickness 0..1 (0 = thin); color >= 0; result HDR >= 0.
     */
    public static Node fakeSss(Node normal, Node lightDir, Node viewDir, Node thickness, Node color) {
        return requireNode(normal, "fakeSss").builder().include("surface.glsl")
                .rawCall("nodesFakeSss", Node.Type.VEC3, normal, lightDir, viewDir, thickness, color);
    }

    /**
     * GLSL: {@code vec3 nodesTranslucency(vec3 N, vec3 L, vec3 V, float thickness, vec3 color)}.
     * Directions normalised internally; thickness >= 0 (typ. 0..4); color >= 0; result HDR >= 0.
     */
    public static Node translucency(Node normal, Node lightDir, Node viewDir, Node thickness, Node color) {
        return requireNode(normal, "translucency").builder().include("surface.glsl")
                .rawCall("nodesTranslucency", Node.Type.VEC3, normal, lightDir, viewDir, thickness, color);
    }

    /**
     * GLSL: {@code float nodesAnisotropic(vec3 N, vec3 L, vec3 V, vec3 T, float roughness, float aniso)}.
     * Directions normalised internally; roughness 0.04..1; aniso 0..0.98; result 0..1.
     */
    public static Node anisotropic(Node normal, Node lightDir, Node viewDir, Node tangent,
                                   float roughness, float aniso) {
        requireNode(normal, "anisotropic");
        ShaderBuilder b = normal.builder().include("surface.glsl");
        return b.rawCall("nodesAnisotropic", Node.Type.FLOAT, normal, lightDir, viewDir, tangent,
                b.f(roughness), b.f(aniso));
    }

    /**
     * GLSL: {@code vec3 nodesNormalFromHeight(float height, vec2 uv, float strength)}.
     * Fragment stage only (dFdx/dFdy). height/uv may be any scale; strength >= 0 (typ. 1..16);
     * result is a normalised tangent-space normal (VEC3).
     */
    public static Node normalFromHeight(Node height, Node uv, float strength) {
        requireNode(height, "normalFromHeight");
        ShaderBuilder b = height.builder().include("surface.glsl");
        return b.rawCall("nodesNormalFromHeight", Node.Type.VEC3, height, uv, b.f(strength));
    }

    /**
     * GLSL: {@code vec3 nodesNormalBlend(vec3 a, vec3 b)}.
     * a/b are tangent-space normals in -1..1; result is a normalised blended normal (VEC3).
     */
    public static Node normalBlend(Node a, Node b) {
        return requireNode(a, "normalBlend").builder().include("surface.glsl")
                .rawCall("nodesNormalBlend", Node.Type.VEC3, a, b);
    }

    /**
     * GLSL: {@code vec3 nodesUnpackNormal(vec4 texel)}.
     * texel is a normal-map sample with RGB in 0..1; result is a normalised -1..1 VEC3.
     */
    public static Node unpackNormal(Node texel) {
        return requireNode(texel, "unpackNormal").builder().include("surface.glsl")
                .rawCall("nodesUnpackNormal", Node.Type.VEC3, texel);
    }

    /**
     * GLSL: {@code mat3 nodesTbn(vec3 N, vec3 T)}.
     * N/T are surface normal/tangent (any scale); result is an orthonormal TBN matrix (MAT3).
     */
    public static Node tbn(Node normal, Node tangent) {
        return requireNode(normal, "tbn").builder().include("surface.glsl")
                .rawCall("nodesTbn", Node.Type.MAT3, normal, tangent);
    }

    /**
     * GLSL: {@code mat3 nodesTbn(vec3 N, vec3 T)}.
     * The builder API exposes normal()/tangent() only as instance methods, so a no-argument
     * library function has no graph to attach to. Use {@link #tbn(Node, Node)} with explicit
     * vectors, or {@link #worldNormalFromTangent(Node)} which anchors on its input node.
     */
    public static Node tbn() {
        throw new GameException("Nodes.tbn() needs a builder anchor; use Nodes.tbn(normal, tangent) "
                + "or Nodes.worldNormalFromTangent(n)");
    }

    /**
     * GLSL: {@code vec3 nodesWorldNormalFromTangent(vec3 n, mat3 tbn)}.
     * n is a tangent-space normal -1..1; tbn is orthonormal; result VEC3 normalised.
     */
    public static Node worldNormalFromTangent(Node n, Node tbn) {
        return requireNode(n, "worldNormalFromTangent").builder().include("surface.glsl")
                .rawCall("nodesWorldNormalFromTangent", Node.Type.VEC3, n, tbn);
    }

    /**
     * GLSL: {@code mat3 nodesTbn(vec3 N, vec3 T)} followed by
     * {@code vec3 nodesWorldNormalFromTangent(vec3 n, mat3 tbn)}.
     * n is a tangent-space normal -1..1; N/T come from the owning builder's builtins;
     * result is a normalised VEC3.
     */
    public static Node worldNormalFromTangent(Node n) {
        requireNode(n, "worldNormalFromTangent");
        ShaderBuilder b = n.builder().include("surface.glsl");
        Node basis = b.rawCall("nodesTbn", Node.Type.MAT3, b.normal(), b.tangent());
        return b.rawCall("nodesWorldNormalFromTangent", Node.Type.VEC3, n, basis);
    }

    /**
     * GLSL: {@code vec3 nodesWetAlbedo(vec3 albedo, float amount)}.
     * albedo >= 0; amount 0..1 (0 = dry); result darkened albedo >= 0.
     */
    private static Node wetAlbedo(Node albedo, float amount) {
        requireNode(albedo, "wetness");
        ShaderBuilder b = albedo.builder().include("surface.glsl");
        return b.rawCall("nodesWetAlbedo", Node.Type.VEC3, albedo, b.f(amount));
    }

    /**
     * GLSL: {@code vec3 nodesWetAlbedo(vec3 albedo, float amount)}.
     * albedo >= 0; amount is a FLOAT node clamped to 0..1 in GLSL.
     */
    private static Node wetAlbedo(Node albedo, Node amount) {
        return requireNode(albedo, "wetness").builder().include("surface.glsl")
                .rawCall("nodesWetAlbedo", Node.Type.VEC3, albedo, amount);
    }

    /**
     * GLSL: {@code float nodesWetRoughness(float roughness, float amount)}.
     * roughness clamped 0.04..1; amount 0..1 (0 = dry); result 0.04..1.
     */
    private static Node wetRoughness(Node roughness, float amount) {
        requireNode(roughness, "wetness");
        ShaderBuilder b = roughness.builder().include("surface.glsl");
        return b.rawCall("nodesWetRoughness", Node.Type.FLOAT, roughness, b.f(amount));
    }

    /**
     * GLSL: {@code float nodesWetRoughness(float roughness, float amount)}.
     * roughness clamped 0.04..1; amount FLOAT node clamped 0..1; result 0.04..1.
     */
    private static Node wetRoughness(Node roughness, Node amount) {
        return requireNode(roughness, "wetness").builder().include("surface.glsl")
                .rawCall("nodesWetRoughness", Node.Type.FLOAT, roughness, amount);
    }

    /**
     * GLSL: {@code vec3 nodesWetAlbedo(vec3 albedo, float amount)} and
     * {@code float nodesWetRoughness(float roughness, float amount)}.
     * albedo/roughness are base material values; amount 0..1 (0 = dry, 1 = soaked).
     */
    public static Wetness wetness(Node albedo, Node roughness, float amount) {
        return new Wetness(wetAlbedo(albedo, amount), wetRoughness(roughness, amount));
    }

    /**
     * GLSL: {@code vec3 nodesWetAlbedo(vec3 albedo, float amount)} and
     * {@code float nodesWetRoughness(float roughness, float amount)}.
     * albedo/roughness are base material values; amount is a FLOAT node clamped to 0..1.
     */
    public static Wetness wetness(Node albedo, Node roughness, Node amount) {
        return new Wetness(wetAlbedo(albedo, amount), wetRoughness(roughness, amount));
    }

    /**
     * GLSL: {@code vec3 nodesSnowCover(vec3 N, float amount, vec3 snowColor)}.
     * N any normal (normalised internally); amount 0..1; snowColor >= 0; result snow * upward mask.
     */
    public static Node snowCover(Node normal, float amount, Node snowColor) {
        requireNode(normal, "snowCover");
        ShaderBuilder b = normal.builder().include("surface.glsl");
        return b.rawCall("nodesSnowCover", Node.Type.VEC3, normal, b.f(amount), snowColor);
    }

    /**
     * GLSL: {@code vec3 nodesSnowCover(vec3 N, float amount, vec3 snowColor)} followed by
     * {@code vec3 nodesLayerMix(vec3 a, vec3 b, float t)}.
     * albedo >= 0; normal any; amount 0..1; snowColor >= 0; result 0..1-ish blended colour.
     */
    public static Node snowCover(Node albedo, Node normal, float amount, Node snowColor) {
        requireNode(albedo, "snowCover");
        ShaderBuilder b = albedo.builder().include("surface.glsl").include("color.glsl").include("uv.glsl");
        Node snow = b.rawCall("nodesSnowCover", Node.Type.VEC3, normal, b.f(amount), snowColor);
        Node mask = b.rawCall("nodesLuma", Node.Type.FLOAT, snow);
        return b.rawCall("nodesLayerMix", Node.Type.VEC3, albedo, snow, mask);
    }

    /**
     * GLSL: {@code vec3 nodesMoss(vec3 N, float noise, float amount, vec3 mossColor)}.
     * N any normal; noise 0..1; amount 0..1; mossColor >= 0; result moss * upward mask.
     */
    public static Node moss(Node normal, Node noise, float amount, Node mossColor) {
        requireNode(normal, "moss");
        ShaderBuilder b = normal.builder().include("surface.glsl");
        return b.rawCall("nodesMoss", Node.Type.VEC3, normal, noise, b.f(amount), mossColor);
    }

    /**
     * GLSL: {@code vec3 nodesMoss(vec3 N, float noise, float amount, vec3 mossColor)}.
     * N any normal; noise 0..1; amount 0..1 (with default moss colour 0.12, 0.32, 0.08).
     */
    public static Node moss(Node normal, Node noise, float amount) {
        ShaderBuilder b = requireNode(normal, "moss").builder().include("surface.glsl");
        return b.rawCall("nodesMoss", Node.Type.VEC3, normal, noise, b.f(amount),
                b.v3(0.12f, 0.32f, 0.08f));
    }

    /**
     * GLSL: {@code float nodesDirtAtBase(float worldY, float height)}.
     * worldY is world-space height (no limit); height > 0 defines the transition band; result 0..1.
     */
    public static Node dirtAtBase(Node worldY, float height) {
        requireNode(worldY, "dirtAtBase");
        ShaderBuilder b = worldY.builder().include("surface.glsl");
        return b.rawCall("nodesDirtAtBase", Node.Type.FLOAT, worldY, b.f(height));
    }

    /**
     * GLSL: {@code float nodesDirtAtBase(float worldY, float height)}.
     * worldY is world-space height; default height = 1 world unit (> 0); result 0..1.
     */
    public static Node dirtAtBase(Node worldY) {
        return dirtAtBase(worldY, 1.0f);
    }

    /**
     * GLSL: {@code float nodesEdgeWear(float curvature, float noise)}.
     * Fragment stage only. curvature is any geometric scalar (N.y, height, AO; no limit),
     * noise 0..1; uses dFdx/dFdy for a cheap curvature-variation estimate; result 0..1.
     */
    public static Node edgeWear(Node curvature, Node noise) {
        return requireNode(curvature, "edgeWear").builder().include("surface.glsl")
                .rawCall("nodesEdgeWear", Node.Type.FLOAT, curvature, noise);
    }

    /**
     * GLSL: {@code float nodesAo(float cavity, float noise)}.
     * cavity 0..1 (0 = open, 1 = fully occluded); noise 0..1; result 0..1 occlusion factor.
     */
    public static Node ao(Node cavity, Node noise) {
        return requireNode(cavity, "ao").builder().include("surface.glsl")
                .rawCall("nodesAo", Node.Type.FLOAT, cavity, noise);
    }

    /**
     * GLSL: {@code float nodesAo(float cavity, float noise)}.
     * cavity 0..1; noise fixed at 0.5; result 0..1.
     */
    public static Node ao(Node cavity) {
        ShaderBuilder b = requireNode(cavity, "ao").builder().include("surface.glsl");
        return b.rawCall("nodesAo", Node.Type.FLOAT, cavity, b.f(0.5f));
    }

    /**
     * GLSL: {@code vec3 nodesHeightBlend(vec3 a, float ha, vec3 b, float hb, float t)}.
     * a/b are colours >= 0; ha/hb are heights (no limit); t 0..1; result VEC3.
     */
    public static Node heightBlend(Node a, Node ha, Node b, Node hb, Node t) {
        return requireNode(a, "heightBlend").builder().include("surface.glsl")
                .rawCall("nodesHeightBlend", Node.Type.VEC3, a, ha, b, hb, t);
    }

    /**
     * GLSL: {@code vec3 nodesTriplanarBlend(vec3 sx, vec3 sy, vec3 sz, vec3 N, float sharpness)}.
     * sx/sy/sz are projected samples; N any normal; sharpness >= 0.1 (typ. 2..8); result VEC3.
     */
    public static Node triplanarBlend(Node sx, Node sy, Node sz, Node normal, float sharpness) {
        requireNode(sx, "triplanarBlend");
        ShaderBuilder b = sx.builder().include("surface.glsl");
        return b.rawCall("nodesTriplanarBlend", Node.Type.VEC3, sx, sy, sz, normal, b.f(sharpness));
    }

    /**
     * GLSL: {@code vec4 nodesTriplanarBlend(vec4 sx, vec4 sy, vec4 sz, vec3 N, float sharpness)}.
     * sx/sy/sz are VEC4 projected samples; N any normal; sharpness >= 0.1; result VEC4.
     */
    public static Node triplanarBlendRgba(Node sx, Node sy, Node sz, Node normal, float sharpness) {
        requireNode(sx, "triplanarBlendRgba");
        ShaderBuilder b = sx.builder().include("surface.glsl");
        return b.rawCall("nodesTriplanarBlend", Node.Type.VEC4, sx, sy, sz, normal, b.f(sharpness));
    }

    /**
     * GLSL: {@code float nodesLayerWeight(float mask, float lo, float hi)} and
     * {@code vec3|vec4 nodesLayerMix(a, b, t)}.
     * mask 0..1; layers are VEC3/VEC4 samples (2..8 used); result has the type of the first layer.
     */
    public static Node layerBlend(Node mask, Node... layers) {
        requireNode(mask, "layerBlend");
        if (layers == null || layers.length < 2) {
            throw new GameException("Nodes.layerBlend: at least two layers are required");
        }
        int count = Math.min(layers.length, 8);
        Node.Type type = layers[0].type() == Node.Type.VEC4 ? Node.Type.VEC4 : Node.Type.VEC3;
        Node result = layers[0];
        for (int i = 1; i < count; i++) {
            ShaderBuilder b = result.builder().include("uv.glsl");
            Node weight = b.rawCall("nodesLayerWeight", Node.Type.FLOAT, mask,
                    b.f((i - 1) / (float) (count - 1)), b.f(i / (float) (count - 1)));
            result = b.rawCall("nodesLayerMix", type, result, layers[i], weight);
        }
        return result;
    }

    // =====================================================================
    // Depth and screen effects (screen.glsl)
    // =====================================================================

    /**
     * GLSL: {@code float nodesDepthFade(float dist, float start, float end)}.
     * dist is distance in any consistent unit; start >= 0; end > start; result 0..1.
     */
    public static Node depthFade(Node distance, float start, float end) {
        requireNode(distance, "depthFade");
        ShaderBuilder b = distance.builder().include("screen.glsl");
        return b.rawCall("nodesDepthFade", Node.Type.FLOAT, distance, b.f(start), b.f(end));
    }

    /**
     * GLSL: {@code float nodesDepthFade(float dist, float start, float end)}.
     * dist unbounded; defaults start = 0, end = 1 (end > start); result 0..1.
     */
    public static Node depthFade(Node distance) {
        return depthFade(distance, 0.0f, 1.0f);
    }

    /**
     * GLSL: {@code float nodesSoftParticle(float depthDiff, float thickness)}.
     * depthDiff >= 0 (scene depth minus particle depth); thickness > 0; result 0..1.
     */
    public static Node softParticle(Node depthDiff, float thickness) {
        requireNode(depthDiff, "softParticle");
        ShaderBuilder b = depthDiff.builder().include("screen.glsl");
        return b.rawCall("nodesSoftParticle", Node.Type.FLOAT, depthDiff, b.f(thickness));
    }

    /**
     * GLSL: {@code float nodesSoftParticle(float depthDiff, float thickness)}.
     * depthDiff is a FLOAT node; default thickness = 0.1 (> 0); result 0..1.
     */
    public static Node softParticle(Node depthDiff) {
        ShaderBuilder b = requireNode(depthDiff, "softParticle").builder().include("screen.glsl");
        return b.rawCall("nodesSoftParticle", Node.Type.FLOAT, depthDiff, b.f(0.1f));
    }

    /**
     * GLSL: {@code vec2 nodesRefraction(vec2 uv, vec3 N, float strength)}.
     * uv 0..1 (zero base gives a pure offset); N any normal; strength >= 0; result 0..1.
     */
    public static Node refraction(Node normal, float strength) {
        requireNode(normal, "refraction");
        ShaderBuilder b = normal.builder().include("screen.glsl");
        return b.rawCall("nodesRefraction", Node.Type.VEC2, b.v2(0.0f, 0.0f), normal, b.f(strength));
    }

    /**
     * GLSL: {@code vec2 nodesRefraction(vec2 uv, vec3 N, float strength)}.
     * uv 0..1; N any normal; strength >= 0; result is the distorted 0..1 UV.
     */
    public static Node refraction(Node uv, Node normal, float strength) {
        requireNode(uv, "refraction");
        ShaderBuilder b = uv.builder().include("screen.glsl");
        return b.rawCall("nodesRefraction", Node.Type.VEC2, uv, normal, b.f(strength));
    }

    /**
     * GLSL: {@code vec4 nodesRefractionSample(sampler2D scene, vec2 uv, vec3 N, float strength)}.
     * scene is a sampler2D; uv 0..1; N any normal; strength >= 0; result is a VEC4 texel.
     */
    public static Node refraction(Node scene, Node uv, Node normal, float strength) {
        requireNode(scene, "refraction");
        ShaderBuilder b = scene.builder().include("screen.glsl");
        return b.rawCall("nodesRefractionSample", Node.Type.VEC4, scene, uv, normal, b.f(strength));
    }

    /**
     * GLSL: {@code vec3 nodesChromaticRefraction(sampler2D scene, vec2 uv, vec3 N, float strength)}.
     * scene sampler2D; uv 0..1; N any normal; strength >= 0; result RGB from 3 offset taps.
     */
    public static Node chromaticRefraction(Node scene, Node uv, Node normal, float strength) {
        requireNode(scene, "chromaticRefraction");
        ShaderBuilder b = scene.builder().include("screen.glsl")
                .include("screen.glsl"); // dependency: nodesRefraction lives in the same file
        return b.rawCall("nodesChromaticRefraction", Node.Type.VEC3, scene, uv, normal, b.f(strength));
    }

    /**
     * GLSL: {@code vec3 nodesUnderwaterTint(float depth, vec3 tintColor)}.
     * depth >= 0 world units; tintColor >= 0; result is depth-scaled tint 0..1.
     */
    public static Node underwaterTint(Node depth, Node tintColor) {
        return requireNode(depth, "underwaterTint").builder().include("screen.glsl")
                .rawCall("nodesUnderwaterTint", Node.Type.VEC3, depth, tintColor);
    }

    /**
     * GLSL: {@code vec3 nodesUnderwaterTint(float depth, vec3 tintColor)}.
     * depth >= 0; default tint is deep-water teal (0.05, 0.25, 0.35); result 0..1.
     */
    public static Node underwaterTint(Node depth) {
        ShaderBuilder b = requireNode(depth, "underwaterTint").builder().include("screen.glsl");
        return b.rawCall("nodesUnderwaterTint", Node.Type.VEC3, depth,
                b.v3(0.05f, 0.25f, 0.35f));
    }

    /**
     * GLSL: {@code vec4 nodesUnderwaterTintColor(vec3 color, float depth, vec3 tintColor)}.
     * Actually returns VEC3: colour >= 0, depth >= 0, tint >= 0; result is mixed colour.
     */
    public static Node underwaterTintColor(Node color, Node depth, Node tintColor) {
        return requireNode(color, "underwaterTintColor").builder().include("screen.glsl")
                .rawCall("nodesUnderwaterTintColor", Node.Type.VEC3, color, depth, tintColor);
    }

    /**
     * GLSL: {@code vec4 nodesScreenOutlineScreen(sampler2D scene, sampler2D depth, float thickness, vec3 color)}.
     * Fragment stage only (gl_FragCoord). scene/depth are sampler2D; thickness >= 1 pixel;
     * outline colour >= 0; result is VEC4 with alpha 1.
     */
    public static Node screenOutline(Node scene, Node depth, float thickness, Node color) {
        requireNode(scene, "screenOutline");
        ShaderBuilder b = scene.builder().include("screen.glsl");
        return b.rawCall("nodesScreenOutlineScreen", Node.Type.VEC4, scene, depth, b.f(thickness), color);
    }

    /**
     * GLSL: {@code vec4 nodesScreenOutline(sampler2D scene, sampler2D depth, vec2 uv, float thickness, vec3 color)}.
     * scene/depth sampler2D; uv 0..1; thickness >= 1 pixel; outline colour >= 0; result VEC4.
     */
    public static Node screenOutline(Node scene, Node depth, Node uv, float thickness, Node color) {
        requireNode(scene, "screenOutline");
        ShaderBuilder b = scene.builder().include("screen.glsl");
        return b.rawCall("nodesScreenOutline", Node.Type.VEC4, scene, depth, uv, b.f(thickness), color);
    }

    /**
     * GLSL: {@code float nodesEdgeDetect(sampler2D scene, float thickness)}.
     * Fragment stage only. scene sampler2D; thickness >= 1 pixel (typ. 1..4); result 0..1.
     */
    public static Node edgeDetect(Node sceneColor, float thickness) {
        requireNode(sceneColor, "edgeDetect");
        ShaderBuilder b = sceneColor.builder().include("screen.glsl");
        return b.rawCall("nodesEdgeDetect", Node.Type.FLOAT, sceneColor, b.f(thickness));
    }

    /**
     * GLSL: {@code float nodesEdgeDetectUv(sampler2D scene, vec2 uv, float thickness)}.
     * scene sampler2D; uv 0..1; thickness >= 1 pixel; result 0..1.
     */
    public static Node edgeDetect(Node sceneColor, Node uv, float thickness) {
        requireNode(sceneColor, "edgeDetect");
        ShaderBuilder b = sceneColor.builder().include("screen.glsl");
        return b.rawCall("nodesEdgeDetectUv", Node.Type.FLOAT, sceneColor, uv, b.f(thickness));
    }

    /**
     * GLSL: {@code vec4 nodesBlur(sampler2D scene, float radius, int samples)}.
     * Fragment stage only. scene sampler2D; radius >= 0 pixels; samples 2..8 per axis
     * (loop capped at 16 total taps); result is a VEC4 texel.
     */
    public static Node blur(Node sceneColor, float radius, int samples) {
        requireNode(sceneColor, "blur");
        ShaderBuilder b = sceneColor.builder().include("screen.glsl");
        return b.rawCall("nodesBlur", Node.Type.VEC4, sceneColor, b.f(radius), b.i(samples));
    }

    /**
     * GLSL: {@code vec4 nodesBlur(sampler2D scene, float radius, int samples)}.
     * scene sampler2D; radius >= 0 pixels; default samples = 5 per axis (2..8); result VEC4.
     */
    public static Node blur(Node sceneColor, float radius) {
        return blur(sceneColor, radius, 5);
    }

    /**
     * GLSL: {@code vec3 nodesBloomMask(vec3 color, float threshold, float knee)}.
     * colour >= 0 (HDR allowed); threshold >= 0 (typ. 0.8..1.5); knee > 0 (typ. 0.1..0.5); result >= 0.
     */
    public static Node bloomMask(Node color, float threshold, float knee) {
        requireNode(color, "bloomMask");
        ShaderBuilder b = color.builder().include("screen.glsl");
        return b.rawCall("nodesBloomMask", Node.Type.VEC3, color, b.f(threshold), b.f(knee));
    }

    /**
     * GLSL: {@code vec3 nodesBloomMask(vec3 color, float threshold, float knee)}.
     * colour >= 0; threshold >= 0; default knee = 0.25 (> 0); result >= 0.
     */
    public static Node bloomMask(Node color, float threshold) {
        return bloomMask(color, threshold, 0.25f);
    }

    /**
     * GLSL: {@code float nodesVignette(vec2 uv, float f)}.
     * uv 0..1; f 0..1 (0 = no darkening); result 0..1 multiplier.
     */
    public static Node vignette(Node uv, float f) {
        requireNode(uv, "vignette");
        ShaderBuilder b = uv.builder().include("screen.glsl");
        return b.rawCall("nodesVignette", Node.Type.FLOAT, uv, b.f(f));
    }

    /**
     * GLSL: {@code float nodesVignette(vec2 uv, float f)}.
     * uv 0..1; default f = 0.5 (valid 0..1); result 0..1.
     */
    public static Node vignette(Node uv) {
        return vignette(uv, 0.5f);
    }

    /**
     * GLSL: {@code vec2 nodesChromaticOffset(vec2 uv, float strength)}.
     * uv 0..1; strength >= 0 (typ. 0..4); result is a small 0..1 UV offset.
     */
    public static Node chromaticAberration(Node uv, float strength) {
        requireNode(uv, "chromaticAberration");
        ShaderBuilder b = uv.builder().include("screen.glsl");
        return b.rawCall("nodesChromaticOffset", Node.Type.VEC2, uv, b.f(strength));
    }

    /**
     * GLSL: {@code vec3 nodesChromaticAberration(sampler2D scene, vec2 uv, float strength)}.
     * scene sampler2D; uv 0..1; strength >= 0; result RGB from three offset taps.
     */
    public static Node chromaticAberration(Node scene, Node uv, float strength) {
        requireNode(scene, "chromaticAberration");
        ShaderBuilder b = scene.builder().include("screen.glsl");
        return b.rawCall("nodesChromaticAberration", Node.Type.VEC3, scene, uv, b.f(strength));
    }

    /**
     * GLSL: {@code float nodesFilmGrain(vec2 uv, float time)}.
     * Calls nodesHash11 from noise.glsl. uv any screen coordinate; time seconds unbounded;
     * result is signed noise in -0.5..0.5.
     */
    public static Node filmGrain(Node uv, Node time) {
        return requireNode(uv, "filmGrain").builder().include("screen.glsl").include("noise.glsl")
                .rawCall("nodesFilmGrain", Node.Type.FLOAT, uv, time);
    }

    /**
     * GLSL: {@code float nodesFilmGrain(vec2 uv, float time)}.
     * uv any screen coordinate; time seconds wrapped as a constant; result -0.5..0.5.
     */
    public static Node filmGrain(Node uv, float time) {
        ShaderBuilder b = requireNode(uv, "filmGrain").builder().include("screen.glsl").include("noise.glsl");
        return b.rawCall("nodesFilmGrain", Node.Type.FLOAT, uv, b.f(time));
    }

    /**
     * GLSL: {@code float nodesFilmGrain(vec2 uv, float time)}.
     * uv any screen coordinate; time comes from ShaderBuilder.time(); result -0.5..0.5.
     */
    public static Node filmGrain(Node uv) {
        return requireNode(uv, "filmGrain").builder().include("screen.glsl").include("noise.glsl")
                .rawCall("nodesFilmGrain", Node.Type.FLOAT, uv, uv.builder().time());
    }

    /**
     * GLSL: {@code vec2 nodesCrt(vec2 uv)}.
     * uv 0..1; fixed 6% barrel distortion; result 0..1 UV.
     */
    public static Node crt(Node uv) {
        return requireNode(uv, "crt").builder().include("screen.glsl")
                .rawCall("nodesCrt", Node.Type.VEC2, uv);
    }

    /**
     * GLSL: {@code vec2 nodesLensDistortion(vec2 uv, float f)}.
     * uv 0..1; f clamped -0.5..0.5 (negative = barrel, positive = pincushion); result 0..1.
     */
    public static Node lensDistortion(Node uv, float f) {
        requireNode(uv, "lensDistortion");
        ShaderBuilder b = uv.builder().include("screen.glsl");
        return b.rawCall("nodesLensDistortion", Node.Type.VEC2, uv, b.f(f));
    }

    /**
     * GLSL: {@code vec2 nodesLensDistortion(vec2 uv, float f)}.
     * uv 0..1; default f = 0.15 (valid -0.5..0.5); result 0..1.
     */
    public static Node lensDistortion(Node uv) {
        return lensDistortion(uv, 0.15f);
    }

    /**
     * GLSL: {@code vec2 nodesGlitch(vec2 uv, float time, float amount)}.
     * Calls nodesHash11 from noise.glsl. uv 0..1; time seconds unbounded; amount 0..1;
     * result is a horizontally shifted 0..1 UV.
     */
    public static Node glitch(Node uv, Node time, float amount) {
        requireNode(uv, "glitch");
        ShaderBuilder b = uv.builder().include("screen.glsl").include("noise.glsl");
        return b.rawCall("nodesGlitch", Node.Type.VEC2, uv, time, b.f(amount));
    }

    /**
     * GLSL: {@code vec2 nodesGlitch(vec2 uv, float time, float amount)}.
     * uv 0..1; time seconds wrapped as a constant; amount 0..1; result 0..1 UV.
     */
    public static Node glitch(Node uv, float time, float amount) {
        ShaderBuilder b = requireNode(uv, "glitch").builder().include("screen.glsl").include("noise.glsl");
        return b.rawCall("nodesGlitch", Node.Type.VEC2, uv, b.f(time), b.f(amount));
    }

    /**
     * GLSL: {@code float nodesSsao(sampler2D depth, sampler2D normals, vec2 uv, float radius, int samples)}.
     * depth/normals sampler2D; uv 0..1; radius >= 0 in pixels; samples 2..16 (loop capped at 16);
     * result 0..1 occlusion factor (1 = unoccluded).
     */
    public static Node ssao(Node uv, Node depth, Node normals, float radius, int samples) {
        requireNode(uv, "ssao");
        ShaderBuilder b = uv.builder().include("screen.glsl").include("noise.glsl");
        return b.rawCall("nodesSsao", Node.Type.FLOAT, depth, normals, uv, b.f(radius), b.i(samples));
    }

    /**
     * GLSL: {@code float nodesSsao(sampler2D depth, sampler2D normals, vec2 uv, float radius, int samples)}.
     * depth/normals sampler2D; uv 0..1; defaults radius = 8 pixels, samples = 8 (2..16); result 0..1.
     */
    public static Node ssao(Node uv, Node depth, Node normals) {
        return ssao(uv, depth, normals, 8.0f, 8);
    }

    /**
     * GLSL: {@code vec3 nodesDepthToWorldGlobal(sampler2D depth, vec2 uv)}.
     * depth sampler2D with 0..1 device-Z; uv 0..1; uses frameUniforms.invViewProj from globals.glsl;
     * result is an unbounded world-space position (VEC3).
     */
    public static Node depthToWorld(Node depth, Node uv) {
        return requireNode(depth, "depthToWorld").builder().include("screen.glsl")
                .rawCall("nodesDepthToWorldGlobal", Node.Type.VEC3, depth, uv);
    }

    /**
     * GLSL: {@code vec3 nodesDepthToWorld(sampler2D depth, vec2 uv, mat4 invViewProj)}.
     * depth sampler2D (device-Z 0..1); uv 0..1; invViewProj is a MAT4 node; result VEC3 world position.
     */
    public static Node depthToWorld(Node depth, Node uv, Node invViewProj) {
        return requireNode(depth, "depthToWorld").builder().include("screen.glsl")
                .rawCall("nodesDepthToWorld", Node.Type.VEC3, depth, uv, invViewProj);
    }

    /**
     * GLSL: {@code vec3 nodesDepthToWorld(float depth, vec2 uv, mat4 invViewProj)}.
     * depth is a FLOAT node in 0..1 device-Z; uv 0..1; invViewProj MAT4; result VEC3.
     */
    public static Node depthToWorld(float depth, Node uv, Node invViewProj) {
        ShaderBuilder b = requireNode(uv, "depthToWorld").builder().include("screen.glsl");
        return b.rawCall("nodesDepthToWorld", Node.Type.VEC3, b.f(depth), uv, invViewProj);
    }

    /**
     * GLSL: {@code vec3 nodesReconstructNormalGlobalScreen(sampler2D depth)}.
     * Fragment stage only. depth sampler2D (device-Z 0..1); uv comes from gl_FragCoord and
     * frameUniforms.invViewProj; result is a normalised VEC3.
     */
    public static Node reconstructNormal(Node depth) {
        return requireNode(depth, "reconstructNormal").builder().include("screen.glsl")
                .rawCall("nodesReconstructNormalGlobalScreen", Node.Type.VEC3, depth);
    }

    /**
     * GLSL: {@code vec3 nodesReconstructNormalGlobal(sampler2D depth, vec2 uv)}.
     * depth sampler2D (0..1 Z); uv 0..1; uses frameUniforms.invViewProj; result VEC3 normalised.
     */
    public static Node reconstructNormal(Node depth, Node uv) {
        return requireNode(depth, "reconstructNormal").builder().include("screen.glsl")
                .rawCall("nodesReconstructNormalGlobal", Node.Type.VEC3, depth, uv);
    }

    /**
     * GLSL: {@code vec3 nodesReconstructNormal(sampler2D depth, vec2 uv, mat4 invViewProj)}.
     * depth sampler2D (0..1 Z); uv 0..1; invViewProj MAT4; result VEC3 normalised.
     */
    public static Node reconstructNormal(Node depth, Node uv, Node invViewProj) {
        return requireNode(depth, "reconstructNormal").builder().include("screen.glsl")
                .rawCall("nodesReconstructNormal", Node.Type.VEC3, depth, uv, invViewProj);
    }

    // =====================================================================
    // Vertex effects (vertex.glsl)
    // =====================================================================

    /**
     * GLSL: {@code vec3 nodesWindSwayGlobal(vec3 p, float t)}.
     * p is a local/world vertex position (no limit); t from ShaderBuilder.time() (seconds).
     * Reads global frameUniforms.windDirection / windStrength; result is the displaced VEC3.
     */
    public static Node windSway(Node pos) {
        requireNode(pos, "windSway");
        ShaderBuilder b = pos.builder().include("vertex.glsl");
        return b.rawCall("nodesWindSwayGlobal", Node.Type.VEC3, pos, b.time());
    }

    /**
     * GLSL: {@code vec3 nodesWindSway(vec3 p, float strength, float speed, float mask, float t)}.
     * p any vertex position; strength >= 0 local multiplier; speed >= 0 (cycles per ~3 s);
     * heightMask 0..1; t seconds. Global wind direction/strength are still read from frameUniforms.
     */
    public static Node windSway(Node pos, float strength, float speed, Node heightMask) {
        requireNode(pos, "windSway");
        ShaderBuilder b = pos.builder().include("vertex.glsl");
        return b.rawCall("nodesWindSway", Node.Type.VEC3, pos, b.f(strength), b.f(speed),
                heightMask, b.time());
    }

    /**
     * GLSL: {@code vec3 nodesWindSway(vec3 p, float strength, float speed, float mask, float t)}.
     * p any vertex position; strength >= 0; speed >= 0; heightMask 0..1 constant; t seconds.
     */
    public static Node windSway(Node pos, float strength, float speed, float heightMask) {
        ShaderBuilder b = requireNode(pos, "windSway").builder().include("vertex.glsl");
        return b.rawCall("nodesWindSway", Node.Type.VEC3, pos, b.f(strength), b.f(speed),
                b.f(heightMask), b.time());
    }

    /**
     * GLSL: {@code vec3 nodesWindSway(vec3 p, float strength, float speed, float mask, float t)}.
     * p any vertex position; strength >= 0; speed >= 0; default heightMask = 1; t seconds.
     */
    public static Node windSway(Node pos, float strength, float speed) {
        return windSway(pos, strength, speed, 1.0f);
    }

    /**
     * GLSL: {@code vec3 nodesWaveDisplace(vec3 p, float amplitude, float frequency, float t)}.
     * p any vertex position; amplitude >= 0 world units; frequency > 0; t seconds; result VEC3.
     */
    public static Node waveDisplace(Node pos, float amplitude, float frequency, Node time) {
        requireNode(pos, "waveDisplace");
        ShaderBuilder b = pos.builder().include("vertex.glsl");
        return b.rawCall("nodesWaveDisplace", Node.Type.VEC3, pos, b.f(amplitude), b.f(frequency), time);
    }

    /**
     * GLSL: {@code vec3 nodesWaveDisplace(vec3 p, float amplitude, float frequency, float t)}.
     * p any vertex position; amplitude >= 0; frequency > 0; t from ShaderBuilder.time(); result VEC3.
     */
    public static Node waveDisplace(Node pos, float amplitude, float frequency) {
        ShaderBuilder b = requireNode(pos, "waveDisplace").builder().include("vertex.glsl");
        return b.rawCall("nodesWaveDisplace", Node.Type.VEC3, pos, b.f(amplitude), b.f(frequency), b.time());
    }

    /**
     * GLSL: {@code vec3 nodesBillboardVertexGlobal(vec3 p, int mode)}.
     * p is a local offset (x right, y up, z forward); mode 0 = camera facing, 1 = Y-axis,
     * 2 = screen aligned (clamped to 0..2); uses frameUniforms.view from globals.glsl; result VEC3.
     */
    public static Node billboardVertex(Node pos, int mode) {
        requireNode(pos, "billboardVertex");
        ShaderBuilder b = pos.builder().include("vertex.glsl");
        return b.rawCall("nodesBillboardVertexGlobal", Node.Type.VEC3, pos, b.i(mode));
    }

    /**
     * GLSL: {@code vec3 nodesBillboardVertex(vec3 p, vec3 right, vec3 up, int mode)}.
     * p local offset; right/up are camera basis vectors (normalised internally); mode 0..2; result VEC3.
     */
    public static Node billboardVertex(Node pos, Node right, Node up, int mode) {
        requireNode(pos, "billboardVertex");
        ShaderBuilder b = pos.builder().include("vertex.glsl");
        return b.rawCall("nodesBillboardVertex", Node.Type.VEC3, pos, right, up, b.i(mode));
    }

    /**
     * GLSL: {@code vec3 nodesBendAlong(vec3 p, float curve)}.
     * p vertex position (y is the bend axis, clamped at 0); curve -2..2; result VEC3.
     */
    public static Node bendAlong(Node pos, float curve) {
        requireNode(pos, "bendAlong");
        ShaderBuilder b = pos.builder().include("vertex.glsl");
        return b.rawCall("nodesBendAlong", Node.Type.VEC3, pos, b.f(curve));
    }

    /**
     * GLSL: {@code vec3 nodesBendAlong(vec3 p, float curve)}.
     * p vertex position; curve is a FLOAT node clamped to -2..2; result VEC3.
     */
    public static Node bendAlong(Node pos, Node curve) {
        return requireNode(pos, "bendAlong").builder().include("vertex.glsl")
                .rawCall("nodesBendAlong", Node.Type.VEC3, pos, curve);
    }

    /**
     * GLSL: {@code vec3 nodesScaleByDistance(vec3 p, vec3 viewPos, float nearDist, float farDist)}.
     * p vertex position; viewPos from ShaderBuilder; nearDist >= 0; farDist > nearDist;
     * result VEC3 scaled up to 4x smaller at far distance.
     */
    public static Node scaleByDistance(Node pos, float nearDist, float farDist) {
        requireNode(pos, "scaleByDistance");
        ShaderBuilder b = pos.builder().include("vertex.glsl");
        return b.rawCall("nodesScaleByDistance", Node.Type.VEC3, pos, b.viewPos(),
                b.f(nearDist), b.f(farDist));
    }

    /**
     * GLSL: {@code vec3 nodesScaleByDistance(vec3 p, vec3 viewPos, float nearDist, float farDist)}.
     * p vertex position; viewPos explicit VEC3 node; nearDist >= 0; farDist > nearDist; result VEC3.
     */
    public static Node scaleByDistance(Node pos, Node viewPos, float nearDist, float farDist) {
        requireNode(pos, "scaleByDistance");
        ShaderBuilder b = pos.builder().include("vertex.glsl");
        return b.rawCall("nodesScaleByDistance", Node.Type.VEC3, pos, viewPos,
                b.f(nearDist), b.f(farDist));
    }

    /**
     * GLSL: {@code vec3 nodesVertexAnim(vec3 p, sampler2D tex, float t, vec2 uv)}.
     * p vertex position; tex sampler2D of offsets in 0..1; t seconds; uv 0..1; result VEC3.
     */
    public static Node vertexAnim(Node pos, Node texture, Node time, Node uv) {
        return requireNode(pos, "vertexAnim").builder().include("vertex.glsl")
                .rawCall("nodesVertexAnim", Node.Type.VEC3, pos, texture, time, uv);
    }

    /**
     * GLSL: {@code vec3 nodesVertexAnim(vec3 p, sampler2D tex, float t, vec2 uv)}.
     * p vertex position; tex sampler2D; t from ShaderBuilder.time(); uv from ShaderBuilder.uv(); result VEC3.
     */
    public static Node vertexAnim(Node pos, Node texture) {
        requireNode(pos, "vertexAnim");
        ShaderBuilder b = pos.builder().include("vertex.glsl");
        return b.rawCall("nodesVertexAnim", Node.Type.VEC3, pos, texture, b.time(), b.uv());
    }

    /**
     * GLSL: {@code vec3 nodesJelly(vec3 p, float amplitude, float t)}.
     * p vertex position; amplitude >= 0 world units; t seconds; result VEC3.
     */
    public static Node jelly(Node pos, float amplitude, Node time) {
        requireNode(pos, "jelly");
        ShaderBuilder b = pos.builder().include("vertex.glsl");
        return b.rawCall("nodesJelly", Node.Type.VEC3, pos, b.f(amplitude), time);
    }

    /**
     * GLSL: {@code vec3 nodesJelly(vec3 p, float amplitude, float t)}.
     * p vertex position; amplitude >= 0; t from ShaderBuilder.time(); result VEC3.
     */
    public static Node jelly(Node pos, float amplitude) {
        ShaderBuilder b = requireNode(pos, "jelly").builder().include("vertex.glsl");
        return b.rawCall("nodesJelly", Node.Type.VEC3, pos, b.f(amplitude), b.time());
    }

    /**
     * GLSL: {@code vec3 nodesSquash(vec3 p, float amount)}.
     * p vertex position; amount -0.9..0.9 (clamped; > 0 squashes Y, < 0 stretches Y); result VEC3.
     */
    public static Node squash(Node pos, float amount) {
        requireNode(pos, "squash");
        ShaderBuilder b = pos.builder().include("vertex.glsl");
        return b.rawCall("nodesSquash", Node.Type.VEC3, pos, b.f(amount));
    }

    /**
     * GLSL: {@code vec3 nodesExplode(vec3 p, float t)}.
     * p vertex position (any scale); t >= 0 outward distance (usually 0..1); result VEC3.
     */
    public static Node explode(Node pos, Node t) {
        return requireNode(pos, "explode").builder().include("vertex.glsl")
                .rawCall("nodesExplode", Node.Type.VEC3, pos, t);
    }

    /**
     * GLSL: {@code vec3 nodesExplode(vec3 p, float t)}.
     * p vertex position; t >= 0 constant outward distance; result VEC3.
     */
    public static Node explode(Node pos, float t) {
        ShaderBuilder b = requireNode(pos, "explode").builder().include("vertex.glsl");
        return b.rawCall("nodesExplode", Node.Type.VEC3, pos, b.f(t));
    }

    // =====================================================================
    // Misc effects and time helpers (misc.glsl)
    // =====================================================================

    /**
     * GLSL: {@code vec4 nodesHologram(vec3 color, vec2 uv, float t, float density)}.
     * Calls nodesScanlines from noise.glsl. color >= 0; uv 0..1; t seconds; density >= 1 scan rows;
     * result is HDR RGBA with alpha 0..1.
     */
    public static Node hologram(Node color, Node uv, Node time, float density) {
        requireNode(color, "hologram");
        ShaderBuilder b = color.builder().include("misc.glsl").include("noise.glsl");
        return b.rawCall("nodesHologram", Node.Type.VEC4, color, uv, time, b.f(density));
    }

    /**
     * GLSL: {@code vec4 nodesHologram(vec3 color, vec2 uv, float t, float density)}.
     * color >= 0; uv 0..1; t from ShaderBuilder.time(); default density = 24 (>= 1); result VEC4.
     */
    public static Node hologram(Node color, Node uv, float density) {
        ShaderBuilder b = requireNode(color, "hologram").builder().include("misc.glsl").include("noise.glsl");
        return b.rawCall("nodesHologram", Node.Type.VEC4, color, uv, b.time(), b.f(density));
    }

    /**
     * GLSL: {@code vec4 nodesDissolve(vec2 uv, float noise, float amount, vec3 edgeColor)}.
     * uv any coordinate (no limit); noise 0..1; amount 0..1; edgeColor >= 0;
     * result VEC4 with RGB edge glow and alpha 0..1.
     */
    public static Node dissolve(Node uv, Node noise, float amount, Node edgeColor) {
        requireNode(uv, "dissolve");
        ShaderBuilder b = uv.builder().include("misc.glsl");
        return b.rawCall("nodesDissolve", Node.Type.VEC4, uv, noise, b.f(amount), edgeColor);
    }

    /**
     * GLSL: {@code vec4 nodesDissolveDefault(vec2 uv, float noise, float amount)}.
     * uv any coordinate; noise 0..1; amount 0..1; default edge colour (0.2, 0.8, 1.0); result VEC4.
     */
    public static Node dissolve(Node uv, Node noise, float amount) {
        requireNode(uv, "dissolve");
        ShaderBuilder b = uv.builder().include("misc.glsl");
        return b.rawCall("nodesDissolveDefault", Node.Type.VEC4, uv, noise, b.f(amount));
    }

    /**
     * GLSL: {@code vec4 nodesForceField(vec2 uv, float t, vec3 color, float density)}.
     * uv 0..1; t seconds; color >= 0; density >= 1 (grid rows); result HDR RGBA.
     */
    public static Node forceField(Node uv, Node time, Node color, float density) {
        requireNode(uv, "forceField");
        ShaderBuilder b = uv.builder().include("misc.glsl").include("noise.glsl");
        return b.rawCall("nodesForceField", Node.Type.VEC4, uv, time, color, b.f(density));
    }

    /**
     * GLSL: {@code vec4 nodesForceField(vec2 uv, float t, vec3 color, float density)}.
     * uv 0..1; t from ShaderBuilder.time(); color >= 0; default density = 12 (>= 1); result VEC4.
     */
    public static Node forceField(Node uv, Node color) {
        ShaderBuilder b = requireNode(uv, "forceField").builder().include("misc.glsl").include("noise.glsl");
        return b.rawCall("nodesForceField", Node.Type.VEC4, uv, b.time(), color, b.f(12.0f));
    }

    /**
     * GLSL: {@code vec4 nodesEnergyShield(vec2 uv, float t, vec3 color, float intensity)}.
     * uv 0..1; t seconds; color >= 0; intensity 0..2; result HDR RGBA.
     */
    public static Node energyShield(Node uv, Node time, Node color, float intensity) {
        requireNode(uv, "energyShield");
        ShaderBuilder b = uv.builder().include("misc.glsl").include("noise.glsl");
        return b.rawCall("nodesEnergyShield", Node.Type.VEC4, uv, time, color, b.f(intensity));
    }

    /**
     * GLSL: {@code vec4 nodesEnergyShield(vec2 uv, float t, vec3 color, float intensity)}.
     * uv 0..1; t from ShaderBuilder.time(); color >= 0; default intensity = 1 (valid 0..2); result VEC4.
     */
    public static Node energyShield(Node uv, Node color) {
        ShaderBuilder b = requireNode(uv, "energyShield").builder().include("misc.glsl").include("noise.glsl");
        return b.rawCall("nodesEnergyShield", Node.Type.VEC4, uv, b.time(), color, b.f(1.0f));
    }

    /**
     * GLSL: {@code vec4 nodesScreenOutlineScreen(sampler2D scene, sampler2D depth, float thickness, vec3 color)}.
     * Alias of screenOutline. scene/depth sampler2D; thickness >= 1 pixel; colour >= 0; result VEC4.
     */
    public static Node outline(Node scene, Node depth, float thickness, Node color) {
        return screenOutline(scene, depth, thickness, color);
    }

    /**
     * GLSL: {@code float nodesPulse(float t, float speed)}.
     * t seconds unbounded; speed >= 0 cycles per second; result 0..1 sine pulse.
     */
    public static Node pulse(Node time, float speed) {
        requireNode(time, "pulse");
        ShaderBuilder b = time.builder().include("misc.glsl");
        return b.rawCall("nodesPulse", Node.Type.FLOAT, time, b.f(speed));
    }

    /**
     * GLSL: {@code float nodesPulse(float t, float speed)}.
     * t seconds unbounded; default speed = 1 cycle/second; result 0..1.
     */
    public static Node pulse(Node time) {
        ShaderBuilder b = requireNode(time, "pulse").builder().include("misc.glsl");
        return b.rawCall("nodesPulse", Node.Type.FLOAT, time, b.f(1.0f));
    }

    /**
     * GLSL: {@code float nodesFlicker(float t, float seed)}.
     * Calls nodesHash11 from noise.glsl. t seconds unbounded; seed any value; result 0.75..1.
     */
    public static Node flicker(Node time, float seed) {
        requireNode(time, "flicker");
        ShaderBuilder b = time.builder().include("misc.glsl").include("noise.glsl");
        return b.rawCall("nodesFlicker", Node.Type.FLOAT, time, b.f(seed));
    }

    /**
     * GLSL: {@code float nodesFlicker(float t, float seed)}.
     * t seconds unbounded; default seed = 0; result 0.75..1.
     */
    public static Node flicker(Node time) {
        ShaderBuilder b = requireNode(time, "flicker").builder().include("misc.glsl").include("noise.glsl");
        return b.rawCall("nodesFlicker", Node.Type.FLOAT, time, b.f(0.0f));
    }

    /**
     * GLSL: {@code float nodesSawtooth(float t)}.
     * t any phase (unbounded); result fract(t) in 0..1.
     */
    public static Node sawtooth(Node t) {
        return requireNode(t, "sawtooth").builder().include("misc.glsl")
                .rawCall("nodesSawtooth", Node.Type.FLOAT, t);
    }

    /**
     * GLSL: {@code float nodesTriangleWave(float t)}.
     * t any phase (unbounded); result triangle wave in 0..1.
     */
    public static Node triangleWave(Node t) {
        return requireNode(t, "triangleWave").builder().include("misc.glsl")
                .rawCall("nodesTriangleWave", Node.Type.FLOAT, t);
    }

    /**
     * GLSL: {@code float nodesSquare(float t)}.
     * t any phase (unbounded); result 0 or 1 with 50% duty cycle.
     */
    public static Node square(Node t) {
        return requireNode(t, "square").builder().include("misc.glsl")
                .rawCall("nodesSquare", Node.Type.FLOAT, t);
    }

    /**
     * GLSL: {@code float nodesEasing(float t, int mode)}.
     * t clamped 0..1; mode is Easing (LINEAR = 0 .. ELASTIC_OUT = 9); result 0..1.
     */
    public static Node easing(Node t, Easing easing) {
        requireNode(t, "easing");
        ShaderBuilder b = t.builder().include("misc.glsl");
        return b.rawCall("nodesEasing", Node.Type.FLOAT, t, b.i(easingId(easing)));
    }

    /**
     * GLSL: {@code float nodesEasing(float t, int mode)}.
     * t clamped 0..1; mode 0..9 (see Easing); result 0..1.
     */
    public static Node easing(Node t, int mode) {
        requireNode(t, "easing");
        ShaderBuilder b = t.builder().include("misc.glsl");
        return b.rawCall("nodesEasing", Node.Type.FLOAT, t, b.i(Math.max(0, Math.min(9, mode))));
    }

    // =====================================================================
    // Node-typed scalar overloads. These make every numeric parameter usable
    // with sb.paramFloat()/paramInt() as well as with a Java literal; each still
    // maps 1:1 onto the same GLSL signature and range documented above.
    // =====================================================================

    /** GLSL: {@code float nodesFbm(p, int octaves, float lac, float gain)}; octaves 1..8, lac > 0, gain 0..1. */
    public static Node fbm(Node p, Node octaves, Node lacunarity, Node gain) {
        return requireNode(p, "fbm").builder().include("noise.glsl")
                .rawCall("nodesFbm", Node.Type.FLOAT, p, octaves, lacunarity, gain);
    }

    /** GLSL: {@code float nodesRidged(p, int octaves)}; octaves 1..8. */
    public static Node ridged(Node p, Node octaves) {
        return requireNode(p, "ridged").builder().include("noise.glsl")
                .rawCall("nodesRidged", Node.Type.FLOAT, p, octaves);
    }

    /** GLSL: {@code float nodesBillow(p, int octaves)}; octaves 1..8. */
    public static Node billow(Node p, Node octaves) {
        return requireNode(p, "billow").builder().include("noise.glsl")
                .rawCall("nodesBillow", Node.Type.FLOAT, p, octaves);
    }

    /** GLSL: {@code p nodesDomainWarp(p, float strength)}; strength typically 0..2. */
    public static Node domainWarp(Node p, Node strength) {
        return requireNode(p, "domainWarp").builder().include("noise.glsl")
                .rawCall("nodesDomainWarp", p.type() == Node.Type.VEC2 ? Node.Type.VEC2 : Node.Type.VEC3,
                        p, strength);
    }

    /** GLSL: {@code float nodesChecker(vec2 uv, float scale)}; scale > 0. */
    public static Node checker(Node uv, Node scale) {
        return requireNode(uv, "checker").builder().include("noise.glsl")
                .rawCall("nodesChecker", Node.Type.FLOAT, uv, scale);
    }

    /** GLSL: {@code float nodesStripes(vec2 uv, float count)}; count > 0. */
    public static Node stripes(Node uv, Node count) {
        return requireNode(uv, "stripes").builder().include("noise.glsl")
                .rawCall("nodesStripes", Node.Type.FLOAT, uv, count);
    }

    /** GLSL: {@code float nodesGrid(vec2 uv, float thickness)}; thickness 0..0.5. */
    public static Node grid(Node uv, Node thickness) {
        return requireNode(uv, "grid").builder().include("noise.glsl")
                .rawCall("nodesGrid", Node.Type.FLOAT, uv, thickness);
    }

    /** GLSL: {@code float nodesBricks(vec2 uv, float rows, float mortar)}; rows >= 1, mortar 0..0.5. */
    public static Node bricks(Node uv, Node rows, Node mortar) {
        return requireNode(uv, "bricks").builder().include("noise.glsl")
                .rawCall("nodesBricks", Node.Type.FLOAT, uv, rows, mortar);
    }

    /** GLSL: {@code vec2 nodesTile(vec2 uv, float x, float y)}; x/y > 0. */
    public static Node tile(Node uv, Node x, Node y) {
        return requireNode(uv, "tile").builder().include("uv.glsl")
                .rawCall("nodesTile", Node.Type.VEC2, uv, x, y);
    }

    /** GLSL: {@code vec2 nodesParallax(uv, sampler2D heightMap, vec3 viewDir, float scale)}; scale >= 0. */
    public static Node parallax(Node uv, Node heightMap, Node scale) {
        requireNode(uv, "parallax");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesParallax", Node.Type.VEC2, uv, heightMap, b.viewDir(), scale);
    }

    /** GLSL: {@code vec2 nodesParallaxOcclusion(uv, sampler2D, vec3, float scale, int steps)}; scale >= 0, steps 2..32. */
    public static Node parallaxOcclusion(Node uv, Node heightMap, Node scale, Node steps) {
        requireNode(uv, "parallaxOcclusion");
        ShaderBuilder b = uv.builder().include("uv.glsl");
        return b.rawCall("nodesParallaxOcclusion", Node.Type.VEC2, uv, heightMap, b.viewDir(), scale, steps);
    }

    /** GLSL: {@code vec2 nodesKaleidoscope(vec2 uv, int segments)}; segments >= 2. */
    public static Node kaleidoscope(Node uv, Node segments) {
        return requireNode(uv, "kaleidoscope").builder().include("uv.glsl")
                .rawCall("nodesKaleidoscope", Node.Type.VEC2, uv, segments);
    }

    /** GLSL: {@code vec2 nodesSwirl(vec2 uv, float strength)}; strength typically -6.28..6.28 radians. */
    public static Node swirl(Node uv, Node strength) {
        return requireNode(uv, "swirl").builder().include("uv.glsl")
                .rawCall("nodesSwirl", Node.Type.VEC2, uv, strength);
    }

    /** GLSL: {@code vec3 nodesHueShift(vec3 c, float degrees)}; degrees any (360 = full turn). */
    public static Node hueShift(Node c, Node degrees) {
        return requireNode(c, "hueShift").builder().include("color.glsl")
                .rawCall("nodesHueShift", Node.Type.VEC3, c, degrees);
    }

    /** GLSL: {@code vec3 nodesSaturation(vec3 c, float f)}; f >= 0 (1 = unchanged). */
    public static Node saturation(Node c, Node f) {
        return requireNode(c, "saturation").builder().include("color.glsl")
                .rawCall("nodesSaturation", Node.Type.VEC3, c, f);
    }

    /** GLSL: {@code vec3 nodesContrast(vec3 c, float f)}; f >= 0. */
    public static Node contrast(Node c, Node f) {
        return requireNode(c, "contrast").builder().include("color.glsl")
                .rawCall("nodesContrast", Node.Type.VEC3, c, f);
    }

    /** GLSL: {@code vec3 nodesBrightness(vec3 c, float f)}; f >= 0. */
    public static Node brightness(Node c, Node f) {
        return requireNode(c, "brightness").builder().include("color.glsl")
                .rawCall("nodesBrightness", Node.Type.VEC3, c, f);
    }

    /** GLSL: {@code vec3 nodesLevels(c, vec2 inRange, vec2 outRange, float gamma)}; gamma > 0. */
    public static Node levels(Node c, Node inRange, Node outRange, Node gamma) {
        return requireNode(c, "levels").builder().include("color.glsl")
                .rawCall("nodesLevels", Node.Type.VEC3, c, inRange, outRange, gamma);
    }

    /** GLSL: {@code vec3 nodesInvert(vec3 c, float amount)}; amount 0..1. */
    public static Node invert(Node c, Node amount) {
        return requireNode(c, "invert").builder().include("color.glsl")
                .rawCall("nodesInvert", Node.Type.VEC3, c, amount);
    }

    /** GLSL: {@code vec3 nodesDesaturate(vec3 c, float amount)}; amount 0..1. */
    public static Node desaturate(Node c, Node amount) {
        return requireNode(c, "desaturate").builder().include("color.glsl")
                .rawCall("nodesDesaturate", Node.Type.VEC3, c, amount);
    }

    /** GLSL: {@code vec3 nodesPosterize(vec3 c, int steps)}; steps 2..16. */
    public static Node posterize(Node c, Node steps) {
        return requireNode(c, "posterize").builder().include("color.glsl")
                .rawCall("nodesPosterize", Node.Type.VEC3, c, steps);
    }

    /** GLSL: {@code vec3 nodesThreshold(vec3 c, float t)}; t >= 0. */
    public static Node threshold(Node c, Node t) {
        return requireNode(c, "threshold").builder().include("color.glsl")
                .rawCall("nodesThreshold", Node.Type.VEC3, c, t);
    }

    /** GLSL: {@code float nodesFresnel(vec3 N, vec3 V, float power)}; power > 0. */
    public static Node fresnel(Node normal, Node viewDir, Node power) {
        return requireNode(normal, "fresnel").builder().include("surface.glsl")
                .rawCall("nodesFresnel", Node.Type.FLOAT, normal, viewDir, power);
    }

    /** GLSL: {@code float nodesRim(vec3 N, vec3 V, float power)}; power > 0. */
    public static Node rim(Node normal, Node viewDir, Node power) {
        return requireNode(normal, "rim").builder().include("surface.glsl")
                .rawCall("nodesRim", Node.Type.FLOAT, normal, viewDir, power);
    }

    /** GLSL: {@code float nodesPhong(N, L, V, float shininess)}; shininess >= 1. */
    public static Node phong(Node normal, Node lightDir, Node viewDir, Node shininess) {
        return requireNode(normal, "phong").builder().include("surface.glsl")
                .rawCall("nodesPhong", Node.Type.FLOAT, normal, lightDir, viewDir, shininess);
    }

    /** GLSL: {@code float nodesBlinn(N, L, V, float shininess)}; shininess >= 1. */
    public static Node blinn(Node normal, Node lightDir, Node viewDir, Node shininess) {
        return requireNode(normal, "blinn").builder().include("surface.glsl")
                .rawCall("nodesBlinn", Node.Type.FLOAT, normal, lightDir, viewDir, shininess);
    }

    /** GLSL: {@code float nodesGgx(N, L, V, float roughness)}; roughness 0.04..1. */
    public static Node ggx(Node normal, Node lightDir, Node viewDir, Node roughness) {
        return requireNode(normal, "ggx").builder().include("surface.glsl")
                .rawCall("nodesGgx", Node.Type.FLOAT, normal, lightDir, viewDir, roughness);
    }

    /** GLSL: {@code float nodesToon(float ndotl, int steps)}; steps 2..8. */
    public static Node toon(Node ndotl, Node steps) {
        return requireNode(ndotl, "toon").builder().include("surface.glsl")
                .rawCall("nodesToon", Node.Type.FLOAT, ndotl, steps);
    }

    /** GLSL: {@code vec3 nodesNormalFromHeight(float height, vec2 uv, float strength)}; strength >= 0. */
    public static Node normalFromHeight(Node height, Node uv, Node strength) {
        return requireNode(height, "normalFromHeight").builder().include("surface.glsl")
                .rawCall("nodesNormalFromHeight", Node.Type.VEC3, height, uv, strength);
    }

    /** GLSL: {@code vec3 nodesSnowCover(vec3 N, float amount, vec3 snowColor)}; amount 0..1. */
    public static Node snowCover(Node normal, Node amount, Node snowColor) {
        return requireNode(normal, "snowCover").builder().include("surface.glsl")
                .rawCall("nodesSnowCover", Node.Type.VEC3, normal, amount, snowColor);
    }

    /** GLSL: {@code vec3 nodesMoss(vec3 N, float noise, float amount, vec3 color)}; amount 0..1. */
    public static Node moss(Node normal, Node noise, Node amount, Node mossColor) {
        return requireNode(normal, "moss").builder().include("surface.glsl")
                .rawCall("nodesMoss", Node.Type.VEC3, normal, noise, amount, mossColor);
    }

    /** GLSL: {@code float nodesDirtAtBase(float worldY, float height)}; height > 0. */
    public static Node dirtAtBase(Node worldY, Node height) {
        return requireNode(worldY, "dirtAtBase").builder().include("surface.glsl")
                .rawCall("nodesDirtAtBase", Node.Type.FLOAT, worldY, height);
    }

    /** GLSL: {@code float nodesDepthFade(float dist, float start, float end)}; start >= 0, end > start. */
    public static Node depthFade(Node distance, Node start, Node end) {
        return requireNode(distance, "depthFade").builder().include("screen.glsl")
                .rawCall("nodesDepthFade", Node.Type.FLOAT, distance, start, end);
    }

    /** GLSL: {@code float nodesSoftParticle(float depthDiff, float thickness)}; thickness > 0. */
    public static Node softParticle(Node depthDiff, Node thickness) {
        return requireNode(depthDiff, "softParticle").builder().include("screen.glsl")
                .rawCall("nodesSoftParticle", Node.Type.FLOAT, depthDiff, thickness);
    }

    /** GLSL: {@code vec2 nodesRefraction(vec2 uv, vec3 N, float strength)}; strength >= 0. */
    public static Node refraction(Node normal, Node strength) {
        requireNode(normal, "refraction");
        ShaderBuilder b = normal.builder().include("screen.glsl");
        return b.rawCall("nodesRefraction", Node.Type.VEC2, b.v2(0.0f, 0.0f), normal, strength);
    }

    /** GLSL: {@code vec2 nodesRefraction(vec2 uv, vec3 N, float strength)}; strength >= 0. */
    public static Node refraction(Node uv, Node normal, Node strength) {
        return requireNode(uv, "refraction").builder().include("screen.glsl")
                .rawCall("nodesRefraction", Node.Type.VEC2, uv, normal, strength);
    }

    /** GLSL: {@code vec4 nodesRefractionSample(sampler2D scene, vec2 uv, vec3 N, float strength)}; strength >= 0. */
    public static Node refraction(Node scene, Node uv, Node normal, Node strength) {
        return requireNode(scene, "refraction").builder().include("screen.glsl")
                .rawCall("nodesRefractionSample", Node.Type.VEC4, scene, uv, normal, strength);
    }

    /** GLSL: {@code vec3 nodesChromaticRefraction(scene, uv, N, float strength)}; strength >= 0. */
    public static Node chromaticRefraction(Node scene, Node uv, Node normal, Node strength) {
        return requireNode(scene, "chromaticRefraction").builder().include("screen.glsl")
                .rawCall("nodesChromaticRefraction", Node.Type.VEC3, scene, uv, normal, strength);
    }

    /** GLSL: {@code float nodesEdgeDetect(sampler2D, vec2 uv, float thickness)}; thickness >= 1 pixel. */
    public static Node edgeDetect(Node sceneColor, Node uv, Node thickness) {
        return requireNode(sceneColor, "edgeDetect").builder().include("screen.glsl")
                .rawCall("nodesEdgeDetectUv", Node.Type.FLOAT, sceneColor, uv, thickness);
    }

    /** GLSL: {@code float nodesEdgeDetect(sampler2D, float thickness)}; thickness >= 1 pixel. */
    public static Node edgeDetect(Node sceneColor, Node thickness) {
        return requireNode(sceneColor, "edgeDetect").builder().include("screen.glsl")
                .rawCall("nodesEdgeDetect", Node.Type.FLOAT, sceneColor, thickness);
    }

    /** GLSL: {@code vec4 nodesBlur(sampler2D, float radius, int samples)}; radius >= 0, samples 2..8 per axis. */
    public static Node blur(Node sceneColor, Node radius, int samples) {
        requireNode(sceneColor, "blur");
        ShaderBuilder b = sceneColor.builder().include("screen.glsl");
        return b.rawCall("nodesBlur", Node.Type.VEC4, sceneColor, radius, b.i(samples));
    }

    /** GLSL: {@code vec3 nodesBloomMask(vec3 c, float threshold, float knee)}; threshold >= 0, knee > 0. */
    public static Node bloomMask(Node color, Node threshold, Node knee) {
        return requireNode(color, "bloomMask").builder().include("screen.glsl")
                .rawCall("nodesBloomMask", Node.Type.VEC3, color, threshold, knee);
    }

    /** GLSL: {@code float nodesVignette(vec2 uv, float f)}; f 0..1. */
    public static Node vignette(Node uv, Node f) {
        return requireNode(uv, "vignette").builder().include("screen.glsl")
                .rawCall("nodesVignette", Node.Type.FLOAT, uv, f);
    }

    /** GLSL: {@code vec2 nodesChromaticOffset(vec2 uv, float strength)}; strength >= 0. */
    public static Node chromaticAberration(Node uv, Node strength) {
        return requireNode(uv, "chromaticAberration").builder().include("screen.glsl")
                .rawCall("nodesChromaticOffset", Node.Type.VEC2, uv, strength);
    }

    /** GLSL: {@code vec3 nodesChromaticAberration(sampler2D, vec2 uv, float strength)}; strength >= 0. */
    public static Node chromaticAberration(Node scene, Node uv, Node strength) {
        return requireNode(scene, "chromaticAberration").builder().include("screen.glsl")
                .rawCall("nodesChromaticAberration", Node.Type.VEC3, scene, uv, strength);
    }

    /** GLSL: {@code vec2 nodesLensDistortion(vec2 uv, float f)}; f -0.5..0.5. */
    public static Node lensDistortion(Node uv, Node f) {
        return requireNode(uv, "lensDistortion").builder().include("screen.glsl")
                .rawCall("nodesLensDistortion", Node.Type.VEC2, uv, f);
    }

    /** GLSL: {@code vec2 nodesGlitch(vec2 uv, float t, float amount)}; amount 0..1. */
    public static Node glitch(Node uv, Node time, Node amount) {
        return requireNode(uv, "glitch").builder().include("screen.glsl").include("noise.glsl")
                .rawCall("nodesGlitch", Node.Type.VEC2, uv, time, amount);
    }

    /** GLSL: {@code float nodesSsao(depth, normals, vec2 uv, float radius, int samples)}; radius >= 0, samples 2..16. */
    public static Node ssao(Node uv, Node depth, Node normals, Node radius, Node samples) {
        return requireNode(uv, "ssao").builder().include("screen.glsl").include("noise.glsl")
                .rawCall("nodesSsao", Node.Type.FLOAT, depth, normals, uv, radius, samples);
    }

    /** GLSL: {@code vec3 nodesWindSway(p, float strength, float speed, float mask, float t)}; strength/speed >= 0, mask 0..1. */
    public static Node windSway(Node pos, Node strength, Node speed, Node heightMask) {
        requireNode(pos, "windSway");
        ShaderBuilder b = pos.builder().include("vertex.glsl");
        return b.rawCall("nodesWindSway", Node.Type.VEC3, pos, strength, speed, heightMask, b.time());
    }

    /** GLSL: {@code vec3 nodesWaveDisplace(p, float amp, float freq, float t)}; amp >= 0, freq > 0. */
    public static Node waveDisplace(Node pos, Node amplitude, Node frequency, Node time) {
        return requireNode(pos, "waveDisplace").builder().include("vertex.glsl")
                .rawCall("nodesWaveDisplace", Node.Type.VEC3, pos, amplitude, frequency, time);
    }

    /** GLSL: {@code vec3 nodesScaleByDistance(p, viewPos, float near, float far)}; near >= 0, far > near. */
    public static Node scaleByDistance(Node pos, Node viewPos, Node nearDist, Node farDist) {
        return requireNode(pos, "scaleByDistance").builder().include("vertex.glsl")
                .rawCall("nodesScaleByDistance", Node.Type.VEC3, pos, viewPos, nearDist, farDist);
    }

    /** GLSL: {@code vec3 nodesJelly(p, float amplitude, float t)}; amplitude >= 0. */
    public static Node jelly(Node pos, Node amplitude, Node time) {
        return requireNode(pos, "jelly").builder().include("vertex.glsl")
                .rawCall("nodesJelly", Node.Type.VEC3, pos, amplitude, time);
    }

    /** GLSL: {@code vec3 nodesSquash(p, float amount)}; amount -0.9..0.9. */
    public static Node squash(Node pos, Node amount) {
        return requireNode(pos, "squash").builder().include("vertex.glsl")
                .rawCall("nodesSquash", Node.Type.VEC3, pos, amount);
    }

    /** GLSL: {@code vec4 nodesHologram(color, uv, float t, float density)}; density >= 1. */
    public static Node hologram(Node color, Node uv, Node time, Node density) {
        return requireNode(color, "hologram").builder().include("misc.glsl").include("noise.glsl")
                .rawCall("nodesHologram", Node.Type.VEC4, color, uv, time, density);
    }

    /** GLSL: {@code vec4 nodesDissolve(vec2 uv, float noise, float amount, vec3 edgeColor)}; amount 0..1. */
    public static Node dissolve(Node uv, Node noise, Node amount, Node edgeColor) {
        return requireNode(uv, "dissolve").builder().include("misc.glsl")
                .rawCall("nodesDissolve", Node.Type.VEC4, uv, noise, amount, edgeColor);
    }

    /** GLSL: {@code vec4 nodesDissolveDefault(vec2 uv, float noise, float amount)}; amount 0..1. */
    public static Node dissolve(Node uv, Node noise, Node amount) {
        return requireNode(uv, "dissolve").builder().include("misc.glsl")
                .rawCall("nodesDissolveDefault", Node.Type.VEC4, uv, noise, amount);
    }

    /** GLSL: {@code vec4 nodesForceField(uv, float t, color, float density)}; density >= 1. */
    public static Node forceField(Node uv, Node time, Node color, Node density) {
        return requireNode(uv, "forceField").builder().include("misc.glsl").include("noise.glsl")
                .rawCall("nodesForceField", Node.Type.VEC4, uv, time, color, density);
    }

    /** GLSL: {@code vec4 nodesEnergyShield(uv, float t, color, float intensity)}; intensity 0..2. */
    public static Node energyShield(Node uv, Node time, Node color, Node intensity) {
        return requireNode(uv, "energyShield").builder().include("misc.glsl").include("noise.glsl")
                .rawCall("nodesEnergyShield", Node.Type.VEC4, uv, time, color, intensity);
    }

    /** GLSL: {@code float nodesPulse(float t, float speed)}; speed >= 0 cycles/second. */
    public static Node pulse(Node time, Node speed) {
        return requireNode(time, "pulse").builder().include("misc.glsl")
                .rawCall("nodesPulse", Node.Type.FLOAT, time, speed);
    }

    /** GLSL: {@code float nodesFlicker(float t, float seed)}; seed any value. */
    public static Node flicker(Node time, Node seed) {
        return requireNode(time, "flicker").builder().include("misc.glsl").include("noise.glsl")
                .rawCall("nodesFlicker", Node.Type.FLOAT, time, seed);
    }

    /** GLSL: {@code float nodesEasing(float t, int mode)}; mode 0..9 (Easing ordinal). */
    public static Node easing(Node t, Node mode) {
        return requireNode(t, "easing").builder().include("misc.glsl")
                .rawCall("nodesEasing", Node.Type.FLOAT, t, mode);
    }
}

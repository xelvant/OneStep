package onestep.shader;

import onestep.assets.Texture;
import onestep.core.GameException;
import onestep.core.Log;
import onestep.internal.shader.CpuEvaluator;
import onestep.internal.shader.GlslEmitter;
import onestep.internal.shader.IrOptimizer;
import onestep.math.Color;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Entry point for the M5 shader graph API. Builds a pure expression graph, folds and hashes it,
 * then emits deterministic GLSL. No GPU resources are touched until {@link #build()}.
 */
public final class ShaderBuilder {
    private static final ExecutorService BUILD_WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "m5-shader-build");
        thread.setDaemon(true);
        return thread;
    });
    private static final Node[] NO_INPUTS = new Node[0];
    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern RAW_FUNCTION = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*\\(");

    private static final Map<String, Node.Type> BUILTIN_TYPES = new LinkedHashMap<>();
    private static final Set<String> FRAGMENT_ONLY = Set.of(
            "screenUv", "screenPos", "depth", "linearDepth", "fragCoord",
            "sceneColor", "sceneDepth", "prevFrame", "gbufferNormal");
    private static final Set<String> SCENE_READS = Set.of(
            "sceneColor", "sceneDepth", "prevFrame", "gbufferNormal");

    static {
        BUILTIN_TYPES.put("time", Node.Type.FLOAT);
        BUILTIN_TYPES.put("deltaTime", Node.Type.FLOAT);
        BUILTIN_TYPES.put("frame", Node.Type.INT);
        BUILTIN_TYPES.put("resolution", Node.Type.VEC2);
        BUILTIN_TYPES.put("random", Node.Type.FLOAT);
        BUILTIN_TYPES.put("uv", Node.Type.VEC2);
        BUILTIN_TYPES.put("uv2", Node.Type.VEC2);
        BUILTIN_TYPES.put("worldPos", Node.Type.VEC3);
        BUILTIN_TYPES.put("localPos", Node.Type.VEC3);
        BUILTIN_TYPES.put("viewPos", Node.Type.VEC3);
        BUILTIN_TYPES.put("normal", Node.Type.VEC3);
        BUILTIN_TYPES.put("tangent", Node.Type.VEC3);
        BUILTIN_TYPES.put("bitangent", Node.Type.VEC3);
        BUILTIN_TYPES.put("vertexColor", Node.Type.VEC4);
        BUILTIN_TYPES.put("viewDir", Node.Type.VEC3);
        BUILTIN_TYPES.put("cameraPos", Node.Type.VEC3);
        BUILTIN_TYPES.put("screenUv", Node.Type.VEC2);
        BUILTIN_TYPES.put("screenPos", Node.Type.VEC4);
        BUILTIN_TYPES.put("depth", Node.Type.FLOAT);
        BUILTIN_TYPES.put("linearDepth", Node.Type.FLOAT);
        BUILTIN_TYPES.put("fragCoord", Node.Type.VEC4);
        BUILTIN_TYPES.put("objectPos", Node.Type.VEC3);
        BUILTIN_TYPES.put("objectScale", Node.Type.VEC3);
        BUILTIN_TYPES.put("instanceId", Node.Type.INT);
        BUILTIN_TYPES.put("materialId", Node.Type.INT);
        BUILTIN_TYPES.put("sceneColor", Node.Type.VEC4);
        BUILTIN_TYPES.put("sceneDepth", Node.Type.FLOAT);
        BUILTIN_TYPES.put("prevFrame", Node.Type.VEC4);
        BUILTIN_TYPES.put("gbufferNormal", Node.Type.VEC3);
        BUILTIN_TYPES.put("lightDir", Node.Type.VEC3);
        BUILTIN_TYPES.put("lightColor", Node.Type.VEC3);
        BUILTIN_TYPES.put("shadowFactor", Node.Type.FLOAT);
        BUILTIN_TYPES.put("ambient", Node.Type.VEC3);
        BUILTIN_TYPES.put("fogFactor", Node.Type.FLOAT);
        BUILTIN_TYPES.put("sunDir", Node.Type.VEC3);
        BUILTIN_TYPES.put("isFrontFace", Node.Type.BOOL);
        BUILTIN_TYPES.put("faceIndex", Node.Type.INT);
        BUILTIN_TYPES.put("blockId", Node.Type.INT);
        BUILTIN_TYPES.put("blockLight", Node.Type.FLOAT);
        BUILTIN_TYPES.put("voxelPos", Node.Type.VEC3);
        BUILTIN_TYPES.put("faceNormal", Node.Type.VEC3);
    }

    public enum FunctionState { READY, BUILDING }

    public static final class FunctionDef {
        private final ShaderBuilder owner;
        private final String name;
        private final int argCount;
        private final Function<Node[], Node> body;
        private Node[] params;
        private Node bodyNode;
        private Node.Type resultType;
        private FunctionState state = FunctionState.READY;
        private FunctionNode handle;

        FunctionDef(ShaderBuilder owner, String name, int argCount, Function<Node[], Node> body) {
            this.owner = owner;
            this.name = name;
            this.argCount = argCount;
            this.body = body;
        }

        public String name() { return name; }
        public int argCount() { return argCount; }
        public Node[] paramNodes() { return params; }
        public Node body() { return bodyNode; }
        public Node.Type resultType() { return resultType; }
        public FunctionState state() { return state; }
        public FunctionNode handle() { return handle; }
    }

    /** A callable returned by {@link #fn}. Its {@code call} creates a CALL graph node. */
    public static final class FunctionNode extends Node {
        private final FunctionDef def;

        FunctionNode(ShaderBuilder builder, FunctionDef def) {
            super(builder, new Expr(Op.CALL, null, def.name, null, def.argCount),
                    Node.Type.FLOAT, def.name, location());
            this.def = def;
        }

        public Node call(Node... args) {
            return def.owner.invoke(def, args, location());
        }

        public String functionName() { return def.name; }
        public int argCount() { return def.argCount(); }
    }

    private final String name;
    private final ShaderKind kind;
    private final Map<String, Node> cons = new LinkedHashMap<>();
    private final Map<Integer, Node> nodesById = new LinkedHashMap<>();
    private final Map<String, Param> params = new LinkedHashMap<>();
    private final Map<String, Boolean> variants = new LinkedHashMap<>();
    private final Map<String, FunctionDef> functions = new LinkedHashMap<>();
    private final Map<String, String> rawFunctions = new LinkedHashMap<>();
    private final LinkedHashSet<String> includes = new LinkedHashSet<>();
    private final int[] computeDims = {8, 8, 1};
    private final String[] currentGroup = new String[1];

    private int nextId = 1;
    private int rawNodeCount;
    private int cseHits;
    private int foldedCount;
    private double lastCompileMs;
    private float alphaClipCutoff = 0.5f;
    private ShaderOutput output;
    private Map<Integer, Node> lineNodeMap = Collections.emptyMap();

    private boolean debugLocations;
    private boolean hotReload;
    private boolean readScene;
    private boolean cacheEnabled;
    private Path cachePath;
    private Blend blend = Blend.ALPHA;
    private Cull cull = Cull.BACK;
    private boolean depthTest = true;
    private boolean depthWrite = true;
    private float depthBias;
    private float depthBiasSlope;
    private boolean twoSided;
    private Queue queue = Queue.OPAQUE;
    private boolean lit = true;
    private boolean receivesShadows = true;
    private boolean castsShadows = true;
    private int stencil;
    private float resolutionScale = 1f;

    private ShaderBuilder(String name, ShaderKind kind) {
        if (name == null || name.isBlank()) throw new GameException("Shader name must not be blank");
        this.name = name;
        this.kind = Objects.requireNonNull(kind, "kind");
    }

    // ------------------------------------------------------------------
    // factories
    // ------------------------------------------------------------------

    public static ShaderBuilder surface(String name) { return new ShaderBuilder(name, ShaderKind.SURFACE); }
    public static ShaderBuilder unlit(String name) { return new ShaderBuilder(name, ShaderKind.UNLIT); }
    public static ShaderBuilder sprite(String name) { return new ShaderBuilder(name, ShaderKind.SPRITE); }
    public static ShaderBuilder post(String name) { return new ShaderBuilder(name, ShaderKind.POST); }
    public static ShaderBuilder particle(String name) { return new ShaderBuilder(name, ShaderKind.PARTICLE); }
    public static ShaderBuilder vertex(String name) { return new ShaderBuilder(name, ShaderKind.VERTEX); }

    public static ShaderBuilder compute(String name, int groupX, int groupY, int groupZ) {
        if (groupX < 1 || groupY < 1 || groupZ < 1) {
            throw new GameException("Compute group dimensions must be positive (got "
                    + groupX + "x" + groupY + "x" + groupZ + ")");
        }
        ShaderBuilder b = new ShaderBuilder(name, ShaderKind.COMPUTE);
        b.computeDims[0] = groupX;
        b.computeDims[1] = groupY;
        b.computeDims[2] = groupZ;
        return b;
    }

    public static ShaderBuilder fromGlsl(String path) {
        if (path == null || path.isBlank()) throw new GameException("fromGlsl path must not be blank");
        String file = path.replace('\\', '/');
        int slash = file.lastIndexOf('/');
        int dot = file.lastIndexOf('.');
        String shaderName = file.substring(slash + 1, dot > slash ? dot : file.length());
        ShaderBuilder b = new ShaderBuilder(shaderName, ShaderKind.FROM_GLSL);
        b.include(path);
        return b;
    }

    // ------------------------------------------------------------------
    // identity / registration
    // ------------------------------------------------------------------

    static String location() {
        StackTraceElement[] trace = new Throwable().getStackTrace();
        for (StackTraceElement el : trace) {
            String cls = el.getClassName();
            if (implementationClass(cls)) continue;
            String simple = cls.substring(cls.lastIndexOf('.') + 1);
            String file = el.getFileName() == null ? "?" : el.getFileName();
            return simple + "." + el.getMethodName() + "(" + file + ":" + el.getLineNumber() + ")";
        }
        return "unknown";
    }

    private static boolean implementationClass(String cls) {
        return cls.equals("onestep.shader.Node") || cls.startsWith("onestep.shader.Node$")
                || cls.equals("onestep.shader.ShaderBuilder") || cls.startsWith("onestep.shader.ShaderBuilder$")
                || cls.equals("onestep.shader.Param") || cls.equals("onestep.shader.TextureNode")
                || cls.equals("onestep.shader.ShaderOutput")
                || cls.startsWith("onestep.internal.shader.");
    }

    int nextNodeId() { return nextId++; }

    Node register(Node n) {
        cons.putIfAbsent(n.structuralKey(), n);
        nodesById.put(n.id(), n);
        if (currentGroup[0] != null) n.setGroup(currentGroup[0]);
        return n;
    }

    private static boolean constantZero(Node n) {
        return n.isConstant() && n.type() != Node.Type.BOOL && n.expr().num.length == 1 && n.expr().num[0] == 0;
    }

    private static boolean constantOne(Node n) {
        return n.isConstant() && n.type() != Node.Type.BOOL && n.expr().num.length == 1 && n.expr().num[0] == 1;
    }

    /** Hash-consing + safe algebraic rewrites + constant folding. */
    Node make(Node.Op op, Node.Type type, Node[] operands, String text, double[] numbers,
              int aux, String javaLocation) {
        rawNodeCount++;
        Node[] in = operands == null ? NO_INPUTS : operands;
        String loc = javaLocation == null ? location() : javaLocation;

        if (in.length > 0) {
            if (op == Node.Op.ADD) {
                if (constantZero(in[0])) return in[1];
                if (constantZero(in[1])) return in[0];
            } else if (op == Node.Op.SUB && constantZero(in[1])) {
                return in[0];
            } else if (op == Node.Op.MUL) {
                if (constantOne(in[0])) return in[1];
                if (constantOne(in[1])) return in[0];
            } else if (op == Node.Op.DIV && constantOne(in[1])) {
                return in[0];
            } else if (op == Node.Op.POW && constantOne(in[1])) {
                return in[0];
            } else if (op == Node.Op.SATURATE && in[0].expr().op == Node.Op.SATURATE) {
                return in[0];
            } else if ((op == Node.Op.MIN || op == Node.Op.MAX || op == Node.Op.EQ
                    || op == Node.Op.NE) && in[0].structuralKey().equals(in[1].structuralKey())) {
                if (op != Node.Op.NE) return in[0];
            } else if ((op == Node.Op.SELECT || op == Node.Op.IF_ELSE)
                    && in[1].structuralKey().equals(in[2].structuralKey())) {
                return in[1];
            }
        }

        boolean allConstants = true;
        for (Node n : in) if (!n.isConstant()) { allConstants = false; break; }
        if (allConstants) {
            Node.Expr probe = new Node.Expr(op, in, text, numbers, aux);
            Object value = CpuEvaluator.evaluateExpr(probe, type);
            if (value != null) {
                foldedCount++;
                return literalFrom(type, value, loc);
            }
        }

        String key = Node.keyOf(op, type, in, text, numbers, aux);
        Node existing = cons.get(key);
        if (existing != null) {
            cseHits++;
            return existing;
        }
        Node created = new Node(this, new Node.Expr(op, in, text, numbers, aux), type, null, loc);
        return register(created);
    }

    private Node literalFrom(Node.Type type, Object value, String loc) {
        if (value instanceof Boolean) return bool((Boolean) value);
        if (value instanceof Number) {
            double v = ((Number) value).doubleValue();
            return type == Node.Type.INT ? i((int) v) : f((float) v);
        }
        if (value instanceof double[]) {
            double[] d = (double[]) value;
            float[] v = new float[d.length];
            for (int k = 0; k < d.length; k++) v[k] = (float) d[k];
            switch (v.length) {
                case 2: return v2(v[0], v[1]);
                case 3: return v3(v[0], v[1], v[2]);
                case 4: return v4(v[0], v[1], v[2], v[3]);
                case 9: return mat3(v);
                case 16: return mat4(v);
                default: return f(v[0]);
            }
        }
        throw new GameException("Unsupported constant value " + value + " at " + loc);
    }

    // ------------------------------------------------------------------
    // constants and conversions
    // ------------------------------------------------------------------

    private Node constant(Node.Type type, double[] numbers) {
        String key = Node.keyOf(Node.Op.CONST, type, null, null, numbers, 0);
        Node existing = cons.get(key);
        if (existing != null) { cseHits++; return existing; }
        Node n = new Node(this, new Node.Expr(Node.Op.CONST, null, null, numbers, 0),
                type, null, location());
        return register(n);
    }

    public Node f(float value) { return constant(Node.Type.FLOAT, new double[]{value}); }
    public Node v2(float x, float y) { return constant(Node.Type.VEC2, new double[]{x, y}); }
    public Node v3(float x, float y, float z) { return constant(Node.Type.VEC3, new double[]{x, y, z}); }
    public Node v4(float x, float y, float z, float w) {
        return constant(Node.Type.VEC4, new double[]{x, y, z, w});
    }
    public Node color(float r, float g, float b) { return v3(r, g, b); }
    public Node color(Color c) {
        if (c == null) return v3(0, 0, 0);
        return v3(c.r, c.g, c.b);
    }
    public Node i(int value) { return constant(Node.Type.INT, new double[]{value}); }
    public Node bool(boolean value) { return constant(Node.Type.BOOL, new double[]{value ? 1 : 0}); }

    public Node mat4(float... values) {
        if (values == null || values.length != 16) {
            throw new GameException("mat4 requires 16 floats, got " + (values == null ? 0 : values.length));
        }
        double[] d = new double[16];
        for (int k = 0; k < 16; k++) d[k] = values[k];
        return constant(Node.Type.MAT4, d);
    }

    public Node mat3(float... values) {
        if (values == null || values.length != 9) {
            throw new GameException("mat3 requires 9 floats, got " + (values == null ? 0 : values.length));
        }
        double[] d = new double[9];
        for (int k = 0; k < 9; k++) d[k] = values[k];
        return constant(Node.Type.MAT3, d);
    }

    public Node toFloat(Node n) { return n.toFloat(); }
    public Node toInt(Node n) { return n.toInt(); }

    public Node mul(Node a, Node b) { return a.mul(b); }
    public Node inverse(Node m) { return m.inverse(); }
    public Node transpose(Node m) { return m.transpose(); }
    public Node transformPoint(Node m, Node p) {
        if (p.type() == Node.Type.VEC3) return m.mul(p.vec4(f(1f))).vec3();
        return m.mul(p);
    }
    public Node transformDir(Node m, Node d) {
        if (d.type() == Node.Type.VEC3) return m.mul(d.vec4(f(0f))).vec3();
        return m.mul(d);
    }

    // ------------------------------------------------------------------
    // material parameters
    // ------------------------------------------------------------------

    private static void requireKey(String key) {
        if (key == null || !IDENT.matcher(key).matches()) {
            throw new GameException("Shader parameter key must be an identifier, got '" + key + "'");
        }
    }

    void addParam(Param p) {
        if (params.containsKey(p.paramKey())) {
            throw new GameException("Duplicate shader parameter '" + p.paramKey() + "'");
        }
        params.put(p.paramKey(), p);
    }

    void renameParam(Param p, String newKey) {
        requireKey(newKey);
        Param old = params.get(p.paramKey());
        if (old != p) throw new GameException("Parameter '" + p.paramKey() + "' is not registered");
        params.remove(p.paramKey());
        p.setParamKey(newKey);
        p.setDefaultValue(p.defaultValue());
        params.put(newKey, p);
        p.setDisplayName(newKey);
    }

    public Param paramFloat(String key, float defaultValue) {
        requireKey(key);
        return new Param(this, Node.Type.FLOAT, key, defaultValue, location());
    }

    public Param paramVec2(String key, float x, float y) {
        requireKey(key);
        return new Param(this, Node.Type.VEC2, key, new float[]{x, y}, location());
    }

    public Param paramVec3(String key, float x, float y, float z) {
        requireKey(key);
        return new Param(this, Node.Type.VEC3, key, new float[]{x, y, z}, location());
    }

    public Param paramColor(String key, Color color) {
        requireKey(key);
        Color c = color == null ? Color.WHITE : color;
        return new Param(this, Node.Type.VEC3, key, c, location());
    }

    public Param paramInt(String key, int defaultValue) {
        requireKey(key);
        return new Param(this, Node.Type.INT, key, defaultValue, location());
    }

    public Param paramBool(String key, boolean defaultValue) {
        requireKey(key);
        return new Param(this, Node.Type.BOOL, key, defaultValue, location());
    }

    public TextureNode paramTexture(String key, Texture texture) {
        requireKey(key);
        return new TextureNode(this, key, texture, location());
    }

    /** Convenience sampler for node-library helpers: derives a stable schema key from the path. */
    public TextureNode texture(Texture texture) {
        String path = texture == null || texture.path() == null ? "texture" : texture.path();
        path = path.replace('\\', '/');
        int slash = path.lastIndexOf('/');
        String key = path.substring(slash + 1);
        int dot = key.lastIndexOf('.');
        if (dot > 0) key = key.substring(0, dot);
        StringBuilder safe = new StringBuilder();
        for (int k = 0; k < key.length(); k++) {
            char c = key.charAt(k);
            safe.append(Character.isLetterOrDigit(c) || c == '_' ? c : '_');
        }
        key = safe.length() == 0 ? "texture" : safe.toString();
        if (Character.isDigit(key.charAt(0))) key = "_" + key;
        String base = key;
        for (int suffix = 2; params.containsKey(key); suffix++) key = base + "_" + suffix;
        return paramTexture(key, texture);
    }

    // ------------------------------------------------------------------
    // builtins
    // ------------------------------------------------------------------

    public Node.Type builtinType(String key) {
        return BUILTIN_TYPES.get(key == null ? "" : key.split(":", 2)[0]);
    }

    private void checkBuiltin(String key) {
        if ((kind == ShaderKind.VERTEX || kind == ShaderKind.COMPUTE) && FRAGMENT_ONLY.contains(key)) {
            throw new GameException("Builtin '" + key + "' is fragment-only and cannot be used in a "
                    + kind + " shader (created at " + location() + ")");
        }
        if (SCENE_READS.contains(key) && kind != ShaderKind.POST) {
            boolean allowed = readScene
                    && (kind == ShaderKind.SURFACE || kind == ShaderKind.UNLIT || kind == ShaderKind.PARTICLE);
            if (!allowed) {
                throw new GameException("Builtin '" + key + "' requires POST kind or readScene(true) on "
                        + "SURFACE/UNLIT/PARTICLE (kind=" + kind + ", created at " + location() + ")");
            }
        }
    }

    private Node builtin(String key, String extra) {
        checkBuiltin(key);
        Node.Type type = BUILTIN_TYPES.get(key);
        if (type == null) throw new GameException("Unknown shader builtin '" + key + "'");
        return make(Node.Op.BUILTIN, type, NO_INPUTS, extra == null ? key : extra, null, 0, location());
    }

    public Node time() { return builtin("time", null); }
    public Node deltaTime() { return builtin("deltaTime", null); }
    public Node frame() { return builtin("frame", null); }
    public Node resolution() { return builtin("resolution", null); }
    public Node random(float seed) { return builtin("random", "random:" + seed); }

    public Node uv() { return builtin("uv", null); }
    public Node uv2() { return builtin("uv2", null); }
    public Node worldPos() { return builtin("worldPos", null); }
    public Node localPos() { return builtin("localPos", null); }
    public Node viewPos() { return builtin("viewPos", null); }
    public Node normal() { return builtin("normal", null); }
    public Node tangent() { return builtin("tangent", null); }
    public Node bitangent() { return builtin("bitangent", null); }
    public Node vertexColor() { return builtin("vertexColor", null); }
    public Node viewDir() { return builtin("viewDir", null); }
    public Node cameraPos() { return builtin("cameraPos", null); }
    public Node screenUv() { return builtin("screenUv", null); }
    public Node screenPos() { return builtin("screenPos", null); }
    public Node depth() { return builtin("depth", null); }
    public Node linearDepth() { return builtin("linearDepth", null); }
    public Node fragCoord() { return builtin("fragCoord", null); }
    public Node objectPos() { return builtin("objectPos", null); }
    public Node objectScale() { return builtin("objectScale", null); }
    public Node instanceId() { return builtin("instanceId", null); }
    public Node materialId() { return builtin("materialId", null); }
    public Node sceneColor(Node uv) {
        return sceneSample(builtin("sceneColor", null), uv, Node.Type.VEC4);
    }
    public Node sceneDepth(Node uv) {
        return sceneSample(builtin("sceneDepth", null), uv, Node.Type.FLOAT);
    }
    public Node prevFrame(Node uv) {
        return sceneSample(builtin("prevFrame", null), uv, Node.Type.VEC4);
    }
    public Node gbufferNormal(Node uv) {
        return sceneSample(builtin("gbufferNormal", null), uv, Node.Type.VEC3);
    }
    public Node lightDir() { return builtin("lightDir", null); }
    public Node lightColor() { return builtin("lightColor", null); }
    public Node shadowFactor() { return builtin("shadowFactor", null); }
    public Node ambient() { return builtin("ambient", null); }
    public Node fogFactor() { return builtin("fogFactor", null); }
    public Node sunDir() { return builtin("sunDir", null); }
    public Node isFrontFace() { return builtin("isFrontFace", null); }
    public Node faceIndex() { return builtin("faceIndex", null); }
    public Node blockId() { return builtin("blockId", null); }
    public Node blockLight() { return builtin("blockLight", null); }
    public Node voxelPos() { return builtin("voxelPos", null); }
    public Node faceNormal() { return builtin("faceNormal", null); }

    /** Scene-read builtins are sampler-backed: keep the uv operand in the graph. */
    private Node sceneSample(Node sampler, Node uv, Node.Type resultType) {
        if (uv.type() != Node.Type.VEC2) {
            throw new GameException("Scene lookup requires VEC2 uv but got " + uv.type()
                    + " created at " + uv.javaLocation());
        }
        return make(Node.Op.TEX_SAMPLE, resultType, new Node[]{sampler, uv},
                null, null, 0, uv.javaLocation());
    }

    // ------------------------------------------------------------------
    // control flow and functions
    // ------------------------------------------------------------------

    public Node ifElse(Node cond, Node a, Node b) { return Node.select(cond, a, b); }

    public Node forLoop(int count, IntFunction<Node> body) {
        if (count < 1 || count > 256) {
            throw new GameException("forLoop count must be between 1 and 256 (got " + count
                    + ") at " + location());
        }
        Objects.requireNonNull(body, "forLoop body");
        Node[] iterations = new Node[count];
        for (int k = 0; k < count; k++) {
            Node n = body.apply(k);
            if (n == null) throw new GameException("forLoop body returned null at " + location());
            iterations[k] = n;
        }
        Node.Type type = iterations[0].type();
        for (int k = 1; k < count; k++) {
            if (iterations[k].type() != type) {
                throw new GameException("forLoop iteration " + k + " returned " + iterations[k].type()
                        + " but iteration 0 returned " + type + " at " + location());
            }
        }
        return make(Node.Op.FOR_LOOP, type, iterations, null, null, count, location());
    }

    public FunctionNode fn(String name, int argCount, Function<Node[], Node> body) {
        requireFunctionName(name);
        if (argCount < 0 || argCount > 8) {
            throw new GameException("Function '" + name + "' arity must be 0..8 (got " + argCount + ")");
        }
        Objects.requireNonNull(body, "fn body");
        FunctionDef existing = functions.get(name);
        if (existing != null) {
            if (existing.argCount != argCount) {
                throw new GameException("Function '" + name + "' is already defined with arity "
                        + existing.argCount);
            }
            return existing.handle;
        }
        FunctionDef def = new FunctionDef(this, name, argCount, body);
        functions.put(name, def);
        def.handle = new FunctionNode(this, def);
        register(def.handle);
        return def.handle;
    }

    public FunctionNode fn(String name, Function<Node, Node> body) {
        Objects.requireNonNull(body, "fn body");
        return fn(name, 1, args -> body.apply(args[0]));
    }

    public FunctionNode fn(String name, BiFunction<Node, Node, Node> body) {
        Objects.requireNonNull(body, "fn body");
        return fn(name, 2, args -> body.apply(args[0], args[1]));
    }

    private static void requireFunctionName(String name) {
        if (name == null || !IDENT.matcher(name).matches()) {
            throw new GameException("GLSL function name must be an identifier, got '" + name + "'");
        }
    }

    private Node invoke(FunctionDef def, Node[] args, String loc) {
        if (args == null || args.length != def.argCount) {
            throw new GameException("Function '" + def.name + "' expects " + def.argCount
                    + " arguments but got " + (args == null ? 0 : args.length) + " at " + loc);
        }
        if (def.state == FunctionState.BUILDING) {
            throw new GameException("Recursive shader function call detected: '" + def.name
                    + "' while building at " + loc);
        }
        if (def.bodyNode == null) {
            def.state = FunctionState.BUILDING;
            Node[] locals = new Node[args.length];
            for (int k = 0; k < args.length; k++) {
                locals[k] = make(Node.Op.LOCAL_PARAM, args[k].type(), NO_INPUTS,
                        "a" + k, null, k, loc);
            }
            Node result;
            try {
                result = def.body.apply(locals);
            } finally {
                def.state = FunctionState.READY;
            }
            if (result == null) throw new GameException("Function '" + def.name + "' returned null");
            def.params = locals;
            def.bodyNode = result;
            def.resultType = result.type();
        } else {
            for (int k = 0; k < args.length; k++) {
                if (args[k].type() != def.params[k].type()) {
                    throw new GameException("Function '" + def.name + "' argument " + k + " expects "
                            + def.params[k].type() + " but got " + args[k].type()
                            + " created at " + args[k].javaLocation());
                }
            }
        }
        return make(Node.Op.CALL, def.resultType, args, def.name, null, def.argCount, loc);
    }

    public ShaderBuilder rawGlsl(String snippet) {
        if (snippet == null || snippet.isBlank()) {
            throw new GameException("rawGlsl snippet must not be blank");
        }
        Matcher m = RAW_FUNCTION.matcher(snippet);
        String key = m.find() ? m.group(1) : "__raw_" + rawFunctions.size();
        rawFunctions.put(key, snippet);
        return this;
    }

    public Node rawCall(String functionName, Node.Type resultType, Node... args) {
        requireFunctionName(functionName);
        if (resultType == null || resultType.isSampler()) {
            throw new GameException("rawCall result type must be a value type, got " + resultType);
        }
        Node[] actual = args == null ? NO_INPUTS : args;
        return make(Node.Op.CALL, resultType, actual, functionName, null, actual.length, location());
    }

    public ShaderBuilder include(String path) {
        if (path == null || path.isBlank()) throw new GameException("include path must not be blank");
        includes.add(path.replace('\\', '/'));
        return this;
    }

    // ------------------------------------------------------------------
    // graph tools
    // ------------------------------------------------------------------

    public ShaderBuilder name(Node node, String displayName) {
        Objects.requireNonNull(node, "node");
        node.setDisplayName(displayName);
        return this;
    }

    public ShaderBuilder comment(Node node, String comment) {
        Objects.requireNonNull(node, "node");
        node.setComment(comment);
        return this;
    }

    public ShaderBuilder group(String groupName, Runnable body) {
        Objects.requireNonNull(body, "group body");
        String previous = currentGroup[0];
        currentGroup[0] = groupName;
        try {
            body.run();
        } finally {
            currentGroup[0] = previous;
        }
        return this;
    }

    public List<Diagnostic> validate() {
        List<Diagnostic> out = new ArrayList<>();
        if (output == null || output.values().isEmpty()) {
            out.add(new Diagnostic(Diagnostic.Severity.ERROR, "Shader '" + name
                    + "' has no outputs", "", location()));
        }
        if (kind == ShaderKind.SURFACE && (output == null || !output.has(ShaderOutput.ALBEDO))) {
            out.add(new Diagnostic(Diagnostic.Severity.ERROR,
                    "SURFACE shader '" + name + "' requires an albedo output", "", location()));
        }
        if ((kind == ShaderKind.UNLIT || kind == ShaderKind.SPRITE
                || kind == ShaderKind.POST || kind == ShaderKind.PARTICLE)
                && (output == null || !output.has(ShaderOutput.COLOR))) {
            out.add(new Diagnostic(Diagnostic.Severity.ERROR, kind + " shader '" + name
                    + "' requires a color output", "", location()));
        }
        for (Param p : params.values()) {
            if (p.type().isSampler()) {
                out.add(new Diagnostic(Diagnostic.Severity.WARNING,
                        "Texture parameter '" + p.paramKey()
                                + "' has no sampler binding in the M5 renderer; samples are stubbed to vec4(0.0)",
                        p.paramKey(), p.javaLocation()));
                continue;
            }
            if (p.hasRange() && p.rangeMin() > p.rangeMax()) {
                out.add(new Diagnostic(Diagnostic.Severity.WARNING,
                        "Parameter '" + p.paramKey() + "' has an inverted range", p.paramKey(),
                        p.javaLocation()));
            }
            if (!isReachable(p, reachableOutputNodes())) {
                out.add(new Diagnostic(Diagnostic.Severity.INFO,
                        "Parameter '" + p.paramKey() + "' is not used by any output",
                        p.paramKey(), p.javaLocation()));
            }
        }
        return out;
    }

    private boolean isReachable(Node needle, Collection<Node> reachable) {
        for (Node n : reachable) if (n == needle) return true;
        return false;
    }

    private Collection<Node> reachableOutputNodes() {
        if (output == null) return Collections.emptyList();
        return IrOptimizer.reachable(output.values().values());
    }

    public void requireOutputs() {
        if (kind == ShaderKind.SURFACE && (output == null || !output.has(ShaderOutput.ALBEDO))) {
            throw new GameException("SURFACE shader '" + name + "' requires output().albedo(...)");
        }
        if ((kind == ShaderKind.UNLIT || kind == ShaderKind.SPRITE
                || kind == ShaderKind.POST || kind == ShaderKind.PARTICLE)
                && (output == null || !output.has(ShaderOutput.COLOR))) {
            throw new GameException(kind + " shader '" + name + "' requires output().color(...)");
        }
        if (kind == ShaderKind.VERTEX && (output == null
                || (!output.has(ShaderOutput.VERTEX_OFFSET) && !output.has("vertexOutput")
                && !output.has(ShaderOutput.COLOR)))) {
            throw new GameException("VERTEX shader '" + name
                    + "' requires output().vertex(...) or output().vertexOffset(...)");
        }
    }

    public ShaderStats stats() {
        Collection<Node> reachable = reachableOutputNodes();
        int declared = 0;
        for (Node n : reachable) {
            Node.Op op = n.expr().op;
            if (op != Node.Op.CONST && op != Node.Op.PARAM && op != Node.Op.BUILTIN
                    && op != Node.Op.LOCAL_PARAM) declared++;
        }
        return new ShaderStats(cons.size(), reachable.size(), declared, lastCompileMs, false,
                rawNodeCount, cseHits, foldedCount);
    }

    public String toGlsl() {
        requireOutputs();
        long start = System.nanoTime();
        GlslEmitter emitter = new GlslEmitter(this);
        String glsl = emitter.emit();
        lastCompileMs = (System.nanoTime() - start) / 1_000_000.0;
        lineNodeMap = emitter.lineNodeMap();
        return glsl;
    }

    public java.nio.ByteBuffer toSpirv() { return build().spirv(); }

    public ShaderBuilder dump(String path) { return dump(Paths.get(path)); }

    public ShaderBuilder dump(Path path) {
        write(path, toGlsl());
        return this;
    }

    public ShaderBuilder graphDot(String path) { return graphDot(Paths.get(path)); }

    public ShaderBuilder graphDot(Path path) {
        Collection<Node> nodes = IrOptimizer.sortedByKey(reachableOutputNodes());
        Map<Node, String> names = GlslEmitter.stableNames(nodes);
        StringBuilder dot = new StringBuilder("digraph shader {\n");
        for (Node n : nodes) {
            dot.append("  \"").append(names.get(n)).append("\" [label=\"")
                    .append(n.expr().op).append(" | ").append(n.type())
                    .append("\\n").append(n.name().isEmpty() ? n.javaLocation() : n.name())
                    .append("\"];\n");
        }
        for (Node n : nodes) {
            for (Node in : n.expr().in) {
                if (names.containsKey(in)) {
                    dot.append("  \"").append(names.get(in)).append("\" -> \"")
                            .append(names.get(n)).append("\";\n");
                }
            }
        }
        dot.append("}\n");
        write(path, dot.toString());
        return this;
    }

    private static void write(Path path, String text) {
        try {
            Path parent = path == null ? null : path.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.writeString(path, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new GameException("Failed to write shader debug file '" + path + "': " + e.getMessage(), e);
        }
    }

    public Shader build() {
        Map<String, Param> schema = Collections.unmodifiableMap(new LinkedHashMap<>(params));
        Map<String, Boolean> shaderVariants = Collections.unmodifiableMap(new LinkedHashMap<>(variants));
        return Shader.compileFromBuilder(name, kind, toGlsl(), schema, shaderVariants, stats());
    }

    /** Compiles on the shared M5 build worker; never blocks the calling thread. */
    public void buildAsync(Consumer<Shader> onReady, Consumer<Throwable> onError) {
        ShaderBuilder source = this;
        BUILD_WORKER.execute(() -> {
            try {
                Shader shader = source.build();
                if (onReady != null) onReady.accept(shader);
            } catch (Throwable t) {
                Log.error("[ShaderBuilder] async build failed for '%s': %s", source.name, t.getMessage());
                if (onError != null) onError.accept(t);
            }
        });
    }

    /** Compiles on the shared M5 build worker and reports only successful results. */
    public void buildAsync(Consumer<Shader> onReady) { buildAsync(onReady, null); }

    // ------------------------------------------------------------------
    // configuration / state
    // ------------------------------------------------------------------

    public ShaderBuilder debugLocations(boolean value) { this.debugLocations = value; return this; }
    public ShaderBuilder hotReload(boolean value) { this.hotReload = value; return this; }
    public ShaderBuilder cache(Path path) { this.cacheEnabled = true; this.cachePath = path; return this; }
    public ShaderBuilder warmup() { toGlsl(); return this; }
    public ShaderBuilder variant(String key, boolean value) {
        if (key == null || key.isBlank()) throw new GameException("Variant key must not be blank");
        variants.put(key, value);
        return this;
    }
    public ShaderBuilder readScene(boolean value) { this.readScene = value; return this; }

    public ShaderBuilder blend(Blend value) { this.blend = Objects.requireNonNull(value); return this; }
    public ShaderBuilder cull(Cull value) { this.cull = Objects.requireNonNull(value); return this; }
    public ShaderBuilder depthTest(boolean value) { this.depthTest = value; return this; }
    public ShaderBuilder depthWrite(boolean booleanValue) { this.depthWrite = booleanValue; return this; }
    public ShaderBuilder depthBias(float bias, float slope) {
        this.depthBias = bias; this.depthBiasSlope = slope; return this;
    }
    public ShaderBuilder twoSided(boolean value) { this.twoSided = value; return this; }
    public ShaderBuilder queue(Queue value) { this.queue = Objects.requireNonNull(value); return this; }
    public ShaderBuilder lit(boolean value) { this.lit = value; return this; }
    public ShaderBuilder receivesShadows(boolean value) { this.receivesShadows = value; return this; }
    public ShaderBuilder castsShadows(boolean value) { this.castsShadows = value; return this; }
    public ShaderBuilder stencil(int value) { this.stencil = value; return this; }
    public ShaderBuilder resolutionScale(float value) { this.resolutionScale = value; return this; }

    public String name() { return name; }
    public ShaderKind kind() { return kind; }
    public ShaderOutput output() {
        if (output == null) output = new ShaderOutput(this);
        return output;
    }
    public Map<String, Param> params() { return Collections.unmodifiableMap(params); }
    public Map<String, Boolean> variants() { return Collections.unmodifiableMap(variants); }
    public Map<String, FunctionDef> functions() { return Collections.unmodifiableMap(functions); }
    public Map<String, String> rawFunctions() { return Collections.unmodifiableMap(rawFunctions); }
    public Set<String> includes() { return Collections.unmodifiableSet(includes); }
    public Map<Integer, Node> nodesById() { return Collections.unmodifiableMap(nodesById); }
    public Map<Integer, Node> lineNodeMap() { return Collections.unmodifiableMap(lineNodeMap); }
    void setLineNodeMap(Map<Integer, Node> map) { this.lineNodeMap = new LinkedHashMap<>(map); }
    public int[] computeDims() { return computeDims.clone(); }
    public boolean debugLocations() { return debugLocations; }
    public boolean hotReload() { return hotReload; }
    public boolean readScene() { return readScene; }
    public boolean cacheEnabled() { return cacheEnabled; }
    public Path cachePath() { return cachePath; }
    public float alphaClipCutoff() { return alphaClipCutoff; }
    void setAlphaClipCutoff(float value) { this.alphaClipCutoff = value; }

    public Blend blend() { return blend; }
    public Cull cull() { return cull; }
    public boolean depthTest() { return depthTest; }
    public boolean depthWrite() { return depthWrite; }
    public float depthBias() { return depthBias; }
    public float depthBiasSlope() { return depthBiasSlope; }
    public boolean twoSided() { return twoSided; }
    public Queue queue() { return queue; }
    public boolean lit() { return lit; }
    public boolean receivesShadows() { return receivesShadows; }
    public boolean castsShadows() { return castsShadows; }
    public int stencil() { return stencil; }
    public float resolutionScale() { return resolutionScale; }
}

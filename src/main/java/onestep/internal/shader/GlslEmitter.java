package onestep.internal.shader;

import onestep.core.GameException;
import onestep.shader.Node;
import onestep.shader.Param;
import onestep.shader.ShaderBuilder;
import onestep.shader.ShaderKind;
import onestep.shader.ShaderOutput;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic GLSL 450 emitter. Uses a stable structural name map and a priority topological
 * sort so independent branches can be created in any order without changing a single byte.
 */
public final class GlslEmitter {
    private final ShaderBuilder b;
    private final Map<Node, String> names;
    private final Map<Integer, Node> lineMap = new LinkedHashMap<>();
    private final StringBuilder out = new StringBuilder();

    private final Set<String> usedFunctions = new LinkedHashSet<>();
    private final Set<String> usedRaw = new LinkedHashSet<>();
    private final Set<String> emittedFunctions = new HashSet<>();
    private final Deque<String> emitting = new ArrayDeque<>();
    private final Set<String> usedBuiltins = new LinkedHashSet<>();
    private final Map<String, LinkedHashSet<Node>> functionBodies = new LinkedHashMap<>();

    private int line = 1;
    private boolean useDither;

    public GlslEmitter(ShaderBuilder builder) {
        this.b = builder;
        collect(b.output() == null ? Collections.emptyList() : b.output().values().values());
        Set<Node> all = new LinkedHashSet<>();
        if (b.output() != null) all.addAll(IrOptimizer.reachable(b.output().values().values()));
        for (LinkedHashSet<Node> body : functionBodies.values()) all.addAll(body);
        this.names = stableNames(all);
    }

    // ------------------------------------------------------------------
    // analysis
    // ------------------------------------------------------------------

    private void collect(Collection<Node> roots) {
        LinkedHashSet<Node> main = IrOptimizer.reachable(roots);
        Deque<String> pending = new ArrayDeque<>();
        for (Node n : main) noteCall(n, pending);
        while (!pending.isEmpty()) {
            String fn = pending.poll();
            if (functionBodies.containsKey(fn)) continue;
            ShaderBuilder.FunctionDef def = b.functions().get(fn);
            if (def == null || def.body() == null) continue;
            LinkedHashSet<Node> body = IrOptimizer.reachable(Collections.singletonList(def.body()));
            functionBodies.put(fn, body);
            for (Node n : body) noteCall(n, pending);
        }
        Set<Node> all = new LinkedHashSet<>(main);
        for (LinkedHashSet<Node> body : functionBodies.values()) all.addAll(body);
        for (Node n : all) {
            if (n.expr().op == Node.Op.BUILTIN) {
                usedBuiltins.add(n.expr().text.split(":", 2)[0]);
            } else if (n.expr().op == Node.Op.DITHER) {
                useDither = true;
            }
        }
    }

    private void noteCall(Node n, Deque<String> pending) {
        if (n.expr().op != Node.Op.CALL) return;
        String fn = n.expr().text;
        if (b.functions().containsKey(fn)) {
            if (usedFunctions.add(fn)) pending.add(fn);
        } else if (b.rawFunctions().containsKey(fn)) {
            usedRaw.add(fn);
        }
    }

    /** Short stable names assigned by structural key, never by creation order. */
    public static Map<Node, String> stableNames(Collection<Node> nodes) {
        List<Node> sorted = IrOptimizer.sortedByKey(nodes);
        Map<Node, String> result = new LinkedHashMap<>();
        Set<String> taken = new HashSet<>();
        int index = 0;
        for (Node n : sorted) {
            String candidate = sanitize(n.name());
            if (candidate.isEmpty() || taken.contains(candidate) || candidate.startsWith("gl_")) {
                candidate = "n" + index;
            }
            taken.add(candidate);
            result.put(n, candidate);
            index++;
        }
        return result;
    }

    private Comparator<Node> nameComparator() {
        return Comparator.comparing(n -> names.getOrDefault(n, "n" + n.id()));
    }

    private static Set<Node> declaredNodes(Collection<Node> reachable) {
        Set<Node> out = new LinkedHashSet<>();
        for (Node n : reachable) {
            switch (n.expr().op) {
                case CONST: case PARAM: case BUILTIN: case LOCAL_PARAM:
                    break;
                default:
                    out.add(n);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // output helpers
    // ------------------------------------------------------------------

    public Map<Integer, Node> lineNodeMap() { return new LinkedHashMap<>(lineMap); }

    private void appendLine(String text) {
        out.append(text).append('\n');
        line++;
    }

    /** Creation-order independent id so debug markers survive independent branch reordering. */
    private static int stableNodeId(Node n) {
        return n.structuralKey().hashCode() & 0x7fffffff;
    }

    private void marker(Node n) {
        String location = n.javaLocation();
        int paren = location.lastIndexOf('(');
        if (paren >= 0 && location.endsWith(")")) {
            location = location.substring(paren + 1, location.length() - 1);
        }
        if (b.debugLocations()) {
            appendLine("    // M5NODE:" + stableNodeId(n) + "|" + (n.hasName() ? sanitize(n.name()) : "")
                    + "|" + location);
            lineMap.put(line - 1, n);
        }
        appendLine("    // " + n.javaLocation() + " | op=" + n.expr().op + " | " + n.type()
                + (n.comment().isEmpty() ? "" : " | " + n.comment()));
        lineMap.put(line - 1, n);
    }

    private void emitStatement(Node n, Set<Node> predefined) {
        if (predefined.contains(n)) return;
        Node.Expr e = n.expr();
        String var = names.get(n);
        marker(n);
        if (e.op == Node.Op.FOR_LOOP) {
            appendLine("    " + glslType(n.type()) + " " + var + " = " + expr(e.in[0]) + ";");
            for (int k = 1; k < e.in.length; k++) {
                appendLine("    " + var + " = " + expr(e.in[k]) + ";");
            }
            return;
        }
        appendLine("    " + glslType(n.type()) + " " + var + " = " + expr(n) + ";");
    }

    private LinkedHashSet<Node> emitStatements(Collection<Node> roots) {
        LinkedHashSet<Node> reachable = IrOptimizer.reachable(roots);
        List<Node> order = IrOptimizer.topological(declaredNodes(reachable), nameComparator());
        for (Node n : order) emitStatement(n, Collections.emptySet());
        return reachable;
    }

    // ------------------------------------------------------------------
    // top-level emission
    // ------------------------------------------------------------------

    public String emit() {
        b.requireOutputs();
        out.setLength(0);
        line = 1;
        lineMap.clear();
        appendHeader();
        appendParameterBlock();
        appendBuiltinPreamble();
        appendInterface();
        appendHelpers();
        List<String> raw = new ArrayList<>(usedRaw);
        Collections.sort(raw);
        for (String fn : raw) appendRaw(fn);
        List<String> functions = new ArrayList<>(usedFunctions);
        Collections.sort(functions);
        for (String fn : functions) emitFunction(fn);
        appendMain();
        return out.toString();
    }

    private void appendHeader() {
        appendLine("#version 450");
        appendLine("#extension GL_GOOGLE_include_directive : require");
        appendLine("// OneStep M5 generated shader '" + b.name() + "' (" + b.kind() + ")");
        appendLine("#include \"globals.glsl\"");
        if (b.kind() == ShaderKind.SURFACE) appendLine("#include \"lighting.glsl\"");
        List<String> includes = new ArrayList<>(b.includes());
        // `misc.glsl` and `screen.glsl` call helpers declared in `noise.glsl`.
        // Individual Nodes methods usually add that dependency explicitly, but
        // presets can reach the helpers through other nodes, so close it here.
        boolean needsNoise = false;
        for (String inc : includes) {
            String name = inc.substring(inc.lastIndexOf('/') + 1);
            if (name.equals("misc.glsl") || name.equals("screen.glsl")) needsNoise = true;
        }
        if (needsNoise && includes.stream().noneMatch(inc ->
                inc.substring(inc.lastIndexOf('/') + 1).equals("noise.glsl"))) {
            includes.add("noise.glsl");
        }
        // GLSL requires definitions before use. `misc.glsl` and `screen.glsl`
        // call helpers declared in `noise.glsl`, so alphabetical order is not
        // a valid include order.
        includes.sort(Comparator
                .comparingInt((String inc) -> includeRank(inc))
                .thenComparing(Comparator.naturalOrder()));
        for (String inc : includes) {
            appendLine("#include \"" + inc + "\"");
        }
    }

    private void appendParameterBlock() {
        StringBuilder members = new StringBuilder();
        int offset = 0;
        for (Param p : b.params().values()) {
            String glslType;
            int align;
            int size;
            switch (p.type()) {
                case FLOAT: glslType = "float"; align = 4; size = 4; break;
                case INT: glslType = "int"; align = 4; size = 4; break;
                case BOOL: glslType = "uint"; align = 4; size = 4; break;
                case VEC2: glslType = "vec2"; align = 8; size = 8; break;
                case VEC3: case VEC4: glslType = "vec4"; align = 16; size = 16; break;
                default:
                    appendLine("// texture parameter '" + p.paramKey() + "' is NOT DONE in renderer integration");
                    continue;
            }
            offset = alignTo(offset, align);
            members.append("    ").append(glslType).append(' ')
                    .append(sanitize(p.paramKey())).append(";\n");
            offset += size;
        }
        int total = alignTo(offset, 16);
        if (total > 256) {
            throw new GameException("M5Params for shader '" + b.name() + "' needs " + total
                    + " bytes (limit 256): too many material parameters");
        }
        if (total == 0) return; // empty interface blocks are rejected by some GLSL compilers
        appendLine("// per-material dynamic uniform buffer (set 1 owns only binding 0)");
        appendLine("layout(set = 1, binding = 0) uniform M5Params {");
        append(members.toString());
        appendLine("} m5p;");
    }

    private void append(String text) {
        String[] lines = text.split("\\r?\\n", -1);
        for (String l : lines) appendLine(l);
    }

    private static int alignTo(int offset, int alignment) {
        return (offset + alignment - 1) / alignment * alignment;
    }

    private void appendBuiltinPreamble() {
        if (usedBuiltins.isEmpty()) return;
        appendLine("// used builtins: " + String.join(", ", usedBuiltins));
        for (String key : usedBuiltins) {
            if (key.equals("sceneColor") || key.equals("sceneDepth")
                    || key.equals("prevFrame") || key.equals("gbufferNormal")) {
                if (b.kind() != ShaderKind.POST) {
                    appendLine("// scene read '" + key + "' needs a bound sampler (renderer NOT DONE)");
                }
            }
        }
    }

    private void appendInterface() {
        switch (b.kind()) {
            case SURFACE:
            case UNLIT:
            case PARTICLE:
                appendLine("layout(push_constant) uniform Draw3DPC {");
                appendLine("    mat4 model;");
                appendLine("    vec4 material;");
                appendLine("    vec4 options;");
                appendLine("} pc;");
                appendLine("");
                appendLine("layout(location = 0) in vec3 vWorldPos;");
                appendLine("layout(location = 1) in vec3 vNormal;");
                appendLine("layout(location = 2) in vec2 vUV;");
                appendLine("layout(location = 3) in vec4 vColor;");
                appendLine("");
                appendLine("layout(location = 0) out vec4 outColor;");
                if (b.kind() != ShaderKind.SURFACE && needsCam()) appendCameraBlock(false);
                break;
            case VERTEX:
                appendLine("layout(set = 0, binding = 0) uniform CameraUBO {");
                appendLine("    mat4 view;");
                appendLine("    mat4 proj;");
                appendLine("    vec4 camPos;");
                appendLine("    int tilesPerRow;");
                appendLine("    int atlasSize;");
                appendLine("    mat4 lightViewProj;");
                appendLine("    vec4 shadowParams;");
                appendLine("    mat4 invViewProj;");
                appendLine("} cam;");
                appendLine("");
                appendLine("layout(push_constant) uniform Draw3DPC {");
                appendLine("    mat4 model;");
                appendLine("    vec4 material;");
                appendLine("    vec4 options;");
                appendLine("} pc;");
                appendLine("");
                appendLine("layout(location = 0) in vec3 inPos;");
                appendLine("layout(location = 1) in vec3 inNormal;");
                appendLine("layout(location = 2) in vec2 inUV;");
                appendLine("layout(location = 3) in vec4 inColor;");
                appendLine("");
                appendLine("layout(location = 0) out vec3 vWorldPos;");
                appendLine("layout(location = 1) out vec3 vNormal;");
                appendLine("layout(location = 2) out vec2 vUV;");
                appendLine("layout(location = 3) out vec4 vColor;");
                break;
            case SPRITE:
                appendLine("layout(location = 0) in vec2 vUV;");
                appendLine("layout(location = 0) out vec4 outColor;");
                break;
            case POST:
                appendLine("layout(location = 0) in vec2 vUV;");
                appendLine("layout(location = 0) out vec4 outColor;");
                appendLine("layout(set = 0, binding = 0) uniform sampler2D sceneColorTex;");
                appendLine("layout(set = 0, binding = 1) uniform sampler2D sceneDepthTex;");
                break;
            case COMPUTE: {
                int[] dims = b.computeDims();
                appendLine("layout(local_size_x = " + dims[0] + ", local_size_y = " + dims[1]
                        + ", local_size_z = " + dims[2] + ") in;");
                break;
            }
            case FROM_GLSL:
                appendLine("layout(location = 0) in vec2 vUV;");
                appendLine("layout(location = 0) out vec4 outColor;");
                break;
            default:
                break;
        }
    }

    private boolean needsCam() {
        return usedBuiltins.contains("cameraPos") || usedBuiltins.contains("viewDir")
                || usedBuiltins.contains("lightDir");
    }

    private void appendCameraBlock(boolean includeRenderFlags) {
        appendLine("layout(set = 0, binding = 0) uniform CameraUBO {");
        appendLine("    mat4 view;");
        appendLine("    mat4 proj;");
        appendLine("    vec4 camPos;");
        appendLine("    int tilesPerRow;");
        appendLine("    int atlasSize;");
        appendLine("    mat4 lightViewProj;");
        appendLine("    vec4 shadowParams;");
        appendLine("    mat4 invViewProj;");
        if (includeRenderFlags) appendLine("    vec4 renderFlags;");
        appendLine("} cam;");
    }

    private void appendHelpers() {
        if (!useDither) return;
        appendLine("");
        appendLine("float osDither(float x, vec2 seed) {");
        appendLine("    float n = fract(sin(dot(seed, vec2(12.9898, 78.233))) * 43758.5453);");
        appendLine("    return x + (n - 0.5) / 255.0;");
        appendLine("}");
        appendLine("vec2 osDither(vec2 x, vec2 seed) { return vec2(osDither(x.x, seed), osDither(x.y, seed + 1.0)); }");
        appendLine("vec3 osDither(vec3 x, vec2 seed) { return vec3(osDither(x.xy, seed), osDither(x.z, seed + 2.0)); }");
        appendLine("vec4 osDither(vec4 x, vec2 seed) { return vec4(osDither(x.xyz, seed), osDither(x.w, seed + 3.0)); }");
    }

    private void appendRaw(String fn) {
        String snippet = b.rawFunctions().get(fn);
        if (snippet == null) return;
        appendLine("");
        appendLine("// raw GLSL declaration: " + fn);
        append(snippet);
    }

    private void emitFunction(String fn) {
        if (emittedFunctions.contains(fn)) return;
        ShaderBuilder.FunctionDef def = b.functions().get(fn);
        if (def == null || def.body() == null) return;
        if (emitting.contains(fn)) {
            throw new GameException("Recursive GLSL function dependency detected: '" + fn + "'");
        }
        emitting.push(fn);
        LinkedHashSet<Node> body = functionBodies.getOrDefault(fn,
                IrOptimizer.reachable(Collections.singletonList(def.body())));
        for (Node n : body) {
            if (n.expr().op != Node.Op.CALL) continue;
            String dep = n.expr().text;
            if (b.functions().containsKey(dep)) emitFunction(dep);
        }
        emitting.pop();
        emittedFunctions.add(fn);

        appendLine("");
        appendLine("// generated function: " + fn);
        StringBuilder signature = new StringBuilder();
        signature.append(glslType(def.resultType())).append(' ').append(fn).append('(');
        Node[] params = def.paramNodes();
        for (int k = 0; k < params.length; k++) {
            if (k > 0) signature.append(", ");
            signature.append(glslType(params[k].type())).append(' ').append(params[k].expr().text);
        }
        signature.append(')');
        appendLine(signature.toString() + " {");
        List<Node> order = IrOptimizer.topological(declaredNodes(body), nameComparator());
        Set<Node> predefined = new HashSet<>(Arrays.asList(params));
        for (Node n : order) emitStatement(n, predefined);
        appendLine("    return " + expr(def.body()) + ";");
        appendLine("}");
    }

    // ------------------------------------------------------------------
    // main functions
    // ------------------------------------------------------------------

    private void appendMain() {
        appendLine("");
        appendLine("void main() {");
        switch (b.kind()) {
            case COMPUTE:
                appendLine("    // compute stage skeleton; dispatch work arrives in stage 6");
                break;
            case SURFACE:
                appendSurfaceMain();
                break;
            case VERTEX:
                appendVertexMain();
                break;
            case FROM_GLSL:
                appendLine("    outColor = vec4(0.0, 0.0, 0.0, 1.0);");
                break;
            default:
                appendSimpleMain();
                break;
        }
        appendLine("}");
    }

    private Collection<Node> outputRoots() {
        if (b.output() == null) return Collections.emptyList();
        return new ArrayList<>(b.output().values().values());
    }

    private Node output(String key) {
        return b.output() == null ? null : b.output().get(key);
    }

    private String outputExpr(String key, String fallback) {
        Node n = output(key);
        return n == null ? fallback : expr(n);
    }

    private void appendSurfaceMain() {
        appendLine("    if (pc.options.x > 0.5) {");
        appendLine("        outColor = vColor;");
        appendLine("        return;");
        appendLine("    }");
        emitStatements(outputRoots());

        Node clip = output(ShaderOutput.ALPHA_CLIP);
        if (clip != null) {
            appendLine("    if (" + castFloat(expr(clip), clip.type()) + " < "
                    + floatLiteral(b.alphaClipCutoff()) + ") discard;");
        }

        Node normalNode = output(ShaderOutput.NORMAL);
        if (normalNode != null && normalNode.type() == Node.Type.VEC3) {
            appendLine("    vec3 osN0 = normalize(vNormal);");
            appendLine("    vec3 osDP1 = dFdx(vWorldPos);");
            appendLine("    vec3 osDP2 = dFdy(vWorldPos);");
            appendLine("    vec2 osDUV1 = dFdx(vUV);");
            appendLine("    vec2 osDUV2 = dFdy(vUV);");
            appendLine("    vec3 osT = normalize(osDP1 * osDUV2.y - osDP2 * osDUV1.y);");
            appendLine("    vec3 osB = normalize(-osDP1 * osDUV2.x + osDP2 * osDUV1.x);");
            appendLine("    vec3 N = normalize(mat3(osT, osB, osN0) * " + expr(normalNode) + ");");
        } else {
            appendLine("    vec3 N = normalize(vNormal);");
        }

        String albedo = castVec3(outputExpr(ShaderOutput.ALBEDO, "vColor.rgb"),
                output(ShaderOutput.ALBEDO) == null ? Node.Type.VEC3 : output(ShaderOutput.ALBEDO).type());
        String emissive = castVec3(outputExpr(ShaderOutput.EMISSIVE, "vColor.rgb * max(pc.material.w, 0.0)"),
                output(ShaderOutput.EMISSIVE) == null ? Node.Type.VEC3 : output(ShaderOutput.EMISSIVE).type());
        String alpha = outputExpr(ShaderOutput.ALPHA,
                output(ShaderOutput.ALPHA_CLIP) == null ? "vColor.a" : expr(output(ShaderOutput.ALPHA_CLIP)));
        Node alphaNode = output(ShaderOutput.ALPHA);
        if (alphaNode != null) alpha = castFloat(alpha, alphaNode.type());

        appendLine("    vec3 V = normalize(cam.camPos.xyz - vWorldPos);");
        appendLine("    vec3 osShaded = lightingShade(vWorldPos, N, V, " + albedo + ", "
                + outputExpr(ShaderOutput.ROUGHNESS, "clamp(pc.material.x, 0.04, 1.0)") + ", "
                + outputExpr(ShaderOutput.METALLIC, "clamp(pc.material.y, 0.0, 1.0)") + ", "
                + outputExpr(ShaderOutput.AO, "clamp(pc.material.z, 0.0, 8.0)") + ", "
                + emissive + ");");
        appendLine("    outColor = vec4(osShaded, " + alpha + ");");
    }

    private void appendSimpleMain() {
        if (b.kind() == ShaderKind.UNLIT || b.kind() == ShaderKind.PARTICLE) {
            appendLine("    if (pc.options.x > 0.5) {");
            appendLine("        outColor = vColor;");
            appendLine("        return;");
            appendLine("    }");
        }
        emitStatements(outputRoots());
        Node color = output(ShaderOutput.COLOR);
        if (color == null) {
            appendLine("    outColor = vec4(1.0);");
            return;
        }
        appendLine("    outColor = " + toVec4(expr(color), color.type()) + ";");
    }

    private void appendVertexMain() {
        emitStatements(outputRoots());
        appendLine("    vec4 world = pc.model * vec4(inPos, 1.0);");
        Node offset = output(ShaderOutput.VERTEX_OFFSET);
        if (offset == null) offset = output("vertexOutput");
        if (offset != null) {
            String o = expr(offset);
            if (offset.type() == Node.Type.VEC4) appendLine("    world += " + o + ";");
            else if (offset.type() == Node.Type.VEC3) appendLine("    world.xyz += " + o + ";");
            else appendLine("    world.xyz += vec3(" + castFloat(o, offset.type()) + ");");
        }
        Node worldOffset = output(ShaderOutput.WORLD_POSITION_OFFSET);
        if (worldOffset != null) {
            String o = expr(worldOffset);
            if (worldOffset.type() == Node.Type.VEC4) appendLine("    world += " + o + ";");
            else if (worldOffset.type() == Node.Type.VEC3) appendLine("    world.xyz += " + o + ";");
            else appendLine("    world.xyz += vec3(" + castFloat(o, worldOffset.type()) + ");");
        }
        appendLine("    vWorldPos = world.xyz;");
        appendLine("    vNormal = normalize(mat3(pc.model) * inNormal);");
        appendLine("    vUV = inUV;");
        appendLine("    vColor = inColor;");
        appendLine("    gl_Position = cam.proj * cam.view * world;");
    }

    // ------------------------------------------------------------------
    // expression rendering
    // ------------------------------------------------------------------

    private String expr(Node n) {
        Node.Expr e = n.expr();
        switch (e.op) {
            case CONST: return literal(n);
            case PARAM: {
                Param p = (Param) n;
                if (p.type().isSampler()) {
                    return "/* texture param " + p.paramKey() + " NOT DONE */ osTex_" + sanitize(p.paramKey());
                }
                String base = "m5p." + sanitize(p.paramKey());
                // std140 vec3 parameters are stored in vec4 slots; expressions
                // still have the node's declared VEC3 type.
                return p.type() == Node.Type.VEC3 ? base + ".xyz" : base;
            }
            case BUILTIN: return builtinExpr(e.text);
            case LOCAL_PARAM: return e.text;
            case FOR_LOOP: return names.get(n);
            case TEX_SAMPLE: {
                Node sampler = e.in[0];
                String fn = e.text == null ? "texture" : e.text;
                if (sampler.expr().op == Node.Op.PARAM && sampler.type().isSampler()) {
                    return "vec4(0.0) /* texture param '" + ((Param) sampler).paramKey()
                            + "' NOT DONE: no sampler binding */";
                }
                if (sampler.expr().op == Node.Op.BUILTIN && isUnboundSceneRead(sampler)) {
                    return "vec4(0.0) /* scene read '" + sampler.expr().text
                            + "' NOT DONE: no sampler binding */";
                }
                return call(fn, e.in);
            }
            case CONVERT:
                return (n.type() == Node.Type.INT ? "int(" : "float(") + expr(e.in[0]) + ")";
            case ADD: return bin(e, "+");
            case SUB: return bin(e, "-");
            case MUL: return bin(e, "*");
            case DIV: return bin(e, "/");
            case MOD: return n.type() == Node.Type.INT ? bin(e, "%") : call("mod", e.in);
            case POW: return call("pow", e.in);
            case MIN: return call("min", e.in);
            case MAX: return call("max", e.in);
            case CLAMP: return call("clamp", e.in);
            case SATURATE: return "clamp(" + expr(e.in[0]) + ", 0.0, 1.0)";
            case ABS: return call("abs", e.in);
            case SIGN: return call("sign", e.in);
            case NEG: return "(-" + expr(e.in[0]) + ")";
            case MIX: return call("mix", e.in);
            case STEP: return call("step", e.in);
            case SMOOTHSTEP: return call("smoothstep", e.in);
            case FLOOR: return call("floor", e.in);
            case CEIL: return call("ceil", e.in);
            case FRACT: return call("fract", e.in);
            case ROUND: return call("round", e.in);
            case SQRT: return call("sqrt", e.in);
            case INV_SQRT: return call("inversesqrt", e.in);
            case EXP: return call("exp", e.in);
            case LOG: return call("log", e.in);
            case SIN: return call("sin", e.in);
            case COS: return call("cos", e.in);
            case TAN: return call("tan", e.in);
            case ASIN: return call("asin", e.in);
            case ACOS: return call("acos", e.in);
            case ATAN: return call("atan", e.in);
            case ATAN2: return call("atan", e.in);
            case RADIANS: return call("radians", e.in);
            case DEGREES: return call("degrees", e.in);
            case DOT: return call("dot", e.in);
            case CROSS: return call("cross", e.in);
            case LENGTH: return call("length", e.in);
            case NORMALIZE: return call("normalize", e.in);
            case DISTANCE: return call("distance", e.in);
            case REFLECT: return call("reflect", e.in);
            case REFRACT: return call("refract", e.in);
            case FACE_FORWARD: return call("faceforward", e.in);
            case SWIZZLE: return expr(e.in[0]) + "." + e.text;
            case APPEND: return constructor(typeName(n.type()), e.in);
            case SPLAT: {
                StringBuilder sb = new StringBuilder(typeName(n.type())).append('(');
                for (int k = 0; k < e.aux; k++) {
                    if (k > 0) sb.append(", ");
                    sb.append(expr(e.in[0]));
                }
                return sb.append(')').toString();
            }
            case VEC3: case VEC4:
                return constructor(typeName(n.type()), e.in);
            case EQ: case NE: case LT: case GT: case LE: case GE:
                return comparison(n, e.in);
            case AND: return "(" + expr(e.in[0]) + " && " + expr(e.in[1]) + ")";
            case OR: return "(" + expr(e.in[0]) + " || " + expr(e.in[1]) + ")";
            case NOT: return "!(" + expr(e.in[0]) + ")";
            case SELECT: case IF_ELSE:
                return "(" + expr(e.in[0]) + " ? " + expr(e.in[1]) + " : " + expr(e.in[2]) + ")";
            case INVERSE: return call("inverse", e.in);
            case TRANSPOSE: return call("transpose", e.in);
            case DITHER: return call("osDither", e.in);
            case CALL: return call(e.text, e.in);
            default: return names.get(n);
        }
    }

    private boolean isUnboundSceneRead(Node sampler) {
        String key = sampler.expr().text.split(":", 2)[0];
        if (key.equals("prevFrame") || key.equals("gbufferNormal")) return true;
        return (key.equals("sceneColor") || key.equals("sceneDepth")) && b.kind() != ShaderKind.POST;
    }

    private String bin(Node.Expr e, String op) {
        return "(" + expr(e.in[0]) + " " + op + " " + expr(e.in[1]) + ")";
    }

    private String call(String fn, Node[] args) {
        StringBuilder sb = new StringBuilder(fn).append('(');
        for (int k = 0; k < args.length; k++) {
            if (k > 0) sb.append(", ");
            sb.append(expr(args[k]));
        }
        return sb.append(')').toString();
    }

    private String constructor(String type, Node[] args) {
        return call(type, args);
    }

    private String comparison(Node n, Node[] args) {
        String a = expr(args[0]), c = expr(args[1]);
        if (args[0].type().isScalar()) {
            String op;
            switch (n.expr().op) {
                case EQ: op = "=="; break;
                case NE: op = "!="; break;
                case LT: op = "<"; break;
                case GT: op = ">"; break;
                case LE: op = "<="; break;
                default: op = ">="; break;
            }
            return "(" + a + " " + op + " " + c + ")";
        }
        String fn;
        switch (n.expr().op) {
            case EQ: fn = "equal"; break;
            case NE: fn = "notEqual"; break;
            case LT: fn = "lessThan"; break;
            case GT: fn = "greaterThan"; break;
            case LE: fn = "lessThanEqual"; break;
            default: fn = "greaterThanEqual"; break;
        }
        return "all(" + fn + "(" + a + ", " + c + "))";
    }

    private String builtinExpr(String text) {
        String key = text.split(":", 2)[0];
        switch (key) {
            case "time": return "m5Time()";
            case "deltaTime": return "frame.resolution_deltaTime.w";
            case "frame": return "int(frame.frame_counts.x)";
            case "resolution": return "m5Resolution()";
            case "random": {
                String seed = text.contains(":") ? text.split(":", 2)[1] : "0.0";
                return "fract(sin((" + seed + ") * 12.9898 + m5Time()) * 43758.5453)";
            }
            case "uv": return b.kind() == ShaderKind.VERTEX ? "inUV" : "vUV";
            case "uv2": return "vUV";
            case "worldPos": return b.kind() == ShaderKind.VERTEX
                    ? "(pc.model * vec4(inPos, 1.0)).xyz" : "vWorldPos";
            // Fragment stages have no local-position varying; the world position is
            // the closest available object-space stand-in for procedural helpers.
            case "localPos": return b.kind() == ShaderKind.VERTEX ? "inPos" : "vWorldPos";
            case "viewPos": return "osViewPos";
            case "normal": return b.kind() == ShaderKind.VERTEX ? "inNormal" : "normalize(vNormal)";
            case "tangent": return "osTangent";
            case "bitangent": return "osBitangent";
            case "vertexColor": return b.kind() == ShaderKind.VERTEX ? "inColor" : "vColor";
            case "viewDir": return b.kind() == ShaderKind.VERTEX
                    ? "normalize(cam.camPos.xyz - (pc.model * vec4(inPos, 1.0)).xyz)"
                    : "normalize(cam.camPos.xyz - vWorldPos)";
            case "cameraPos": return "cam.camPos.xyz";
            // Generated fragment interfaces all expose vUV, including POST where it
            // carries the authoritative screen-space mapping. Vertex stages use their
            // own UV input because gl_Position/gl_FragCoord are not available here.
            case "screenUv": return b.kind() == ShaderKind.VERTEX ? "inUV" : "vUV";
            case "screenPos": return b.kind() == ShaderKind.VERTEX ? "inPos.xy" : "gl_FragCoord.xy";
            case "depth": return b.kind() == ShaderKind.VERTEX ? "inPos.z" : "gl_FragCoord.z";
            case "linearDepth": return b.kind() == ShaderKind.VERTEX ? "inPos.z" : "gl_FragCoord.z";
            case "fragCoord": return "gl_FragCoord";
            case "objectPos": return "osObjectPos";
            case "objectScale": return "osObjectScale";
            case "instanceId": return "gl_InstanceIndex";
            case "materialId": return "pc.options.y";
            case "sceneColor": return "sceneColorTex";
            case "sceneDepth": return "sceneDepthTex";
            case "prevFrame": return "osPrevFrameTex";
            case "gbufferNormal": return "osGBufferNormalTex";
            case "lightDir": return b.kind() == ShaderKind.SURFACE
                    ? "normalize(lights.sunDirIntensity.xyz)"
                    : "normalize(frame.sunDirection_intensity.xyz)";
            case "lightColor": return "osLightColor";
            case "shadowFactor": return "osShadowFactor";
            case "ambient": return "frame.ambientColor";
            case "fogFactor": return "frame.fogColor_density.w";
            case "sunDir": return "normalize(frame.sunDirection_intensity.xyz)";
            case "isFrontFace": return "gl_FrontFacing";
            case "faceIndex": return "gl_PrimitiveID";
            case "blockId": return "osBlockId";
            case "blockLight": return "osBlockLight";
            case "voxelPos": return "osVoxelPos";
            case "faceNormal": return "osFaceNormal";
            default: return "os" + key;
        }
    }

    private String literal(Node n) {
        double[] v = n.expr().num;
        switch (n.type()) {
            case BOOL: return v[0] != 0 ? "true" : "false";
            case INT: return Integer.toString((int) v[0]);
            case FLOAT: return floatLiteral((float) v[0]);
            case VEC2: return constructor("vec2", new double[]{v[0], v[1]});
            case VEC3: return constructor("vec3", v);
            case VEC4: return constructor("vec4", v);
            case MAT3: return constructor("mat3", v);
            case MAT4: return constructor("mat4", v);
            default: return "0.0";
        }
    }

    private static String constructor(String type, double[] values) {
        StringBuilder sb = new StringBuilder(type).append('(');
        for (int k = 0; k < values.length; k++) {
            if (k > 0) sb.append(", ");
            sb.append(floatLiteral((float) values[k]));
        }
        return sb.append(')').toString();
    }

    private static String floatLiteral(float value) {
        if (Float.isNaN(value)) return "0.0";
        if (Float.isInfinite(value)) return value > 0 ? "1e30" : "-1e30";
        String s = Float.toString(value);
        if (s.indexOf('.') < 0 && s.indexOf('e') < 0 && s.indexOf('E') < 0) s += ".0";
        return s;
    }

    private static String glslType(Node.Type type) {
        switch (type) {
            case FLOAT: return "float";
            case VEC2: return "vec2";
            case VEC3: return "vec3";
            case VEC4: return "vec4";
            case INT: return "int";
            case BOOL: return "bool";
            case MAT3: return "mat3";
            case MAT4: return "mat4";
            case SAMPLER2D: return "sampler2D";
            case SAMPLERCUBE: return "samplerCube";
            default: return "float";
        }
    }

    private static String typeName(Node.Type type) { return glslType(type); }

    /** Deterministic dependency-safe order for generated #include directives. */
    private static int includeRank(String include) {
        String name = include.substring(include.lastIndexOf('/') + 1);
        return switch (name) {
            case "globals.glsl" -> 0;
            case "lighting.glsl" -> 1;
            case "noise.glsl" -> 2;
            case "color.glsl" -> 3;
            case "uv.glsl" -> 4;
            case "surface.glsl" -> 5;
            case "misc.glsl" -> 6;
            case "screen.glsl" -> 7;
            case "vertex.glsl" -> 8;
            default -> 100;
        };
    }

    private static String castFloat(String value, Node.Type type) {
        return type == Node.Type.INT || type == Node.Type.BOOL ? "float(" + value + ")" : value;
    }

    private static String castVec3(String value, Node.Type type) {
        if (type == Node.Type.VEC4) return value + ".rgb";
        if (type == Node.Type.FLOAT) return "vec3(" + value + ")";
        return value;
    }

    private static String toVec4(String value, Node.Type type) {
        switch (type) {
            case VEC4: return value;
            case VEC3: return "vec4(" + value + ", 1.0)";
            case VEC2: return "vec4(" + value + ", 0.0, 1.0)";
            case FLOAT: return "vec4(vec3(" + value + "), 1.0)";
            default: return "vec4(" + castFloat(value, type) + ")";
        }
    }

    private static String sanitize(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int k = 0; k < raw.length(); k++) {
            char c = raw.charAt(k);
            sb.append(Character.isLetterOrDigit(c) || c == '_' ? c : '_');
        }
        String s = sb.toString();
        if (s.isEmpty()) return "_";
        if (Character.isDigit(s.charAt(0))) return "_" + s;
        return s;
    }
}

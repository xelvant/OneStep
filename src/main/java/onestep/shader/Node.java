package onestep.shader;

import onestep.core.GameException;

import java.util.Arrays;

/**
 * One immutable node in a shader expression graph.
 *
 * <p>Nodes are created through {@link ShaderBuilder} and are hash-consed by their structural
 * key, so two independently built but identical subtrees are the same canonical object. The
 * structural identity of a node never changes; only the optional display name/comment set by
 * {@link ShaderBuilder#name(Node, String)} may be updated for diagnostics.</p>
 *
 * <p>{@code Node} itself has a package-private constructor but is not {@code final} because the
 * public {@code Param} / {@code TextureNode} schema types must be Node subclasses.</p>
 */
public class Node {
    public enum Type {
        FLOAT(1), VEC2(2), VEC3(3), VEC4(4), INT(1), BOOL(1),
        MAT3(9), MAT4(16), SAMPLER2D(0), SAMPLERCUBE(0);

        private final int components;

        Type(int components) { this.components = components; }

        public int components() { return components; }
        public boolean isScalar() { return components == 1; }
        public boolean isVector() { return this == VEC2 || this == VEC3 || this == VEC4; }
        public boolean isFloatVector() { return isVector(); }
        public boolean isMatrix() { return this == MAT3 || this == MAT4; }
        public boolean isSampler() { return this == SAMPLER2D || this == SAMPLERCUBE; }
        public boolean isFloatLike() { return this == FLOAT || isVector(); }

        public static Type vector(int count) {
            switch (count) {
                case 1: return FLOAT;
                case 2: return VEC2;
                case 3: return VEC3;
                case 4: return VEC4;
                default: throw new GameException("Unsupported vector component count: " + count);
            }
        }
    }

    /** Graph operations. The emitter switches on these; the key uses their names. */
    public enum Op {
        CONST, PARAM, BUILTIN, LOCAL_PARAM, TEX_SAMPLE, CONVERT,
        ADD, SUB, MUL, DIV, MOD, POW, MIN, MAX, CLAMP, SATURATE, ABS, SIGN, NEG,
        MIX, STEP, SMOOTHSTEP, FLOOR, CEIL, FRACT, ROUND, SQRT, INV_SQRT, EXP, LOG,
        SIN, COS, TAN, ASIN, ACOS, ATAN, ATAN2, RADIANS, DEGREES,
        DOT, CROSS, LENGTH, NORMALIZE, DISTANCE, REFLECT, REFRACT, FACE_FORWARD,
        SWIZZLE, APPEND, SPLAT, VEC3, VEC4,
        EQ, NE, LT, GT, LE, GE, AND, OR, NOT, SELECT, IF_ELSE, FOR_LOOP,
        INVERSE, TRANSPOSE, DITHER, CALL
    }

    /** Immutable description of how a node was produced. */
    public static final class Expr {
        public final Op op;
        public final Node[] in;
        /** Function name, swizzle string, builtin name, or parameter key. */
        public final String text;
        /** Literal payload for {@link Op#CONST}. */
        public final double[] num;
        /** Loop count / function arity / splat width. */
        public final int aux;

        public Expr(Op op, Node[] in, String text, double[] num, int aux) {
            this.op = op;
            this.in = in == null ? EMPTY_NODES : in.clone();
            this.text = text;
            this.num = num == null ? EMPTY_NUMBERS : num.clone();
            this.aux = aux;
        }
    }

    private static final Node[] EMPTY_NODES = new Node[0];
    private static final double[] EMPTY_NUMBERS = new double[0];

    private final ShaderBuilder builder;
    private final int id;
    private final Expr expr;
    private final Type type;
    private final String structuralKey;
    private final String javaLocation;
    private String displayName;
    private String comment;
    private String group;

    protected Node(ShaderBuilder builder, Expr expr, Type type, String name, String javaLocation) {
        this.builder = builder;
        this.id = builder.nextNodeId();
        this.expr = expr;
        this.type = type;
        this.structuralKey = keyOf(expr.op, type, expr.in, expr.text, expr.num, expr.aux);
        this.javaLocation = javaLocation == null ? "unknown" : javaLocation;
        this.displayName = name;
    }

    static String keyOf(Op op, Type type, Node[] in, String text, double[] num, int aux) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(op.name()).append('|').append(type == null ? "" : type.name())
                .append('|').append(aux).append('|').append(text == null ? "" : text);
        if (in != null) {
            for (Node n : in) sb.append('|').append(n == null ? "null" : n.structuralKey);
        }
        if (num != null) {
            for (double d : num) sb.append('|').append(Double.toHexString(d));
        }
        return sb.toString();
    }

    public Type type() { return type; }
    public String name() { return displayName == null ? "" : displayName; }
    public boolean hasName() { return displayName != null && !displayName.isEmpty(); }
    public int id() { return id; }
    public String javaLocation() { return javaLocation; }
    public String comment() { return comment == null ? "" : comment; }
    public String group() { return group == null ? "" : group; }
    public Expr expr() { return expr; }
    public String structuralKey() { return structuralKey; }
    public ShaderBuilder builder() { return builder; }
    public boolean isConstant() { return expr.op == Op.CONST; }

    void setDisplayName(String value) { this.displayName = value == null ? "" : value; }
    void setComment(String value) { this.comment = value; }
    void setGroup(String value) { this.group = value; }

    /** Convenience for node-library functions: delegate a raw GLSL call to the owning builder. */
    public Node call(String glslFunction, Type resultType, Node... args) {
        return builder.rawCall(glslFunction, resultType, args);
    }

    // ------------------------------------------------------------------
    // type checking helpers
    // ------------------------------------------------------------------

    private static GameException typeError(String operation, Node a, Node b) {
        String detail = b == null
                ? "operand " + a.type()
                : "operands " + a.type() + " and " + b.type();
        Node locNode = b == null ? a : b;
        return new GameException("Shader operation '" + operation + "' is invalid for " + detail
                + " created at " + locNode.javaLocation());
    }

    private static GameException typeError(String operation, Node a) {
        return typeError(operation, a, null);
    }

    /** Numeric promotion for arithmetic (not matrices, not logic). */
    private static Type numericResult(Op op, Node a, Node b) {
        Type ta = a.type(), tb = b.type();
        if (ta.isSampler() || tb.isSampler()) throw typeError(opName(op), a, b);
        if (ta == Type.BOOL || tb == Type.BOOL) throw typeError(opName(op), a, b);
        if (ta == Type.INT && tb == Type.INT) return Type.INT;
        boolean fa = ta == Type.FLOAT || ta.isVector();
        boolean fb = tb == Type.FLOAT || tb.isVector();
        if (!fa || !fb) throw typeError(opName(op), a, b);
        if (op == Op.POW && (ta == Type.INT || tb == Type.INT)) throw typeError(opName(op), a, b);
        if (ta.isScalar()) return tb;
        if (tb.isScalar()) return ta;
        if (ta == tb) return ta;
        throw typeError(opName(op), a, b);
    }

    private static String opName(Op op) {
        return op.name().toLowerCase().replace('_', ' ');
    }

    private Node binary(Node other, Op op) {
        Type result;
        if (op == Op.MUL) {
            Type ta = type(), tb = other.type();
            if (ta == Type.MAT4 && (tb == Type.VEC4 || tb == Type.VEC3)) result = tb;
            else if (tb == Type.MAT4 && (ta == Type.VEC4 || ta == Type.VEC3)) result = ta;
            else if (ta == Type.MAT3 && tb == Type.VEC3) result = Type.VEC3;
            else if (tb == Type.MAT3 && ta == Type.VEC3) result = Type.VEC3;
            else if (ta == Type.MAT4 && tb == Type.MAT4) result = Type.MAT4;
            else if (ta == Type.MAT3 && tb == Type.MAT3) result = Type.MAT3;
            else result = numericResult(op, this, other);
        } else {
            result = numericResult(op, this, other);
        }
        return builder.make(op, result, new Node[]{this, other}, null, null, 0, other.javaLocation);
    }

    private Node unary(Op op) {
        if (type().isSampler() || type().isMatrix() || type() == Type.BOOL || type() == Type.INT) {
            throw typeError(opName(op), this);
        }
        return builder.make(op, type(), new Node[]{this}, null, null, 0, javaLocation);
    }

    private Node comparison(Node other, Op op) {
        Type ta = type(), tb = other.type();
        boolean ok;
        if (ta == Type.INT && tb == Type.INT) ok = true;
        else if (ta == Type.BOOL && tb == Type.BOOL) ok = (op == Op.EQ || op == Op.NE);
        else {
            boolean fa = ta == Type.FLOAT || ta.isVector();
            boolean fb = tb == Type.FLOAT || tb.isVector();
            ok = fa && fb && (ta.isScalar() || tb.isScalar() || ta == tb);
        }
        if (!ok) throw typeError(opName(op), this, other);
        return builder.make(op, Type.BOOL, new Node[]{this, other}, null, null, 0, other.javaLocation);
    }

    private static Type mixedFloatType(Node a, Node b, String operation) {
        boolean fa = a.type() == Type.FLOAT || a.type().isVector();
        boolean fb = b.type() == Type.FLOAT || b.type().isVector();
        if (!fa || !fb) throw typeError(operation, a, b);
        if (a.type().isScalar()) return b.type();
        if (b.type().isScalar()) return a.type();
        if (a.type() == b.type()) return a.type();
        throw typeError(operation, a, b);
    }

    private static void requireVector(Node n, String operation) {
        if (!n.type().isVector()) throw typeError(operation, n);
    }

    private static void requireSameVector(Node a, Node b, String operation) {
        requireVector(a, operation);
        requireVector(b, operation);
        if (a.type() != b.type()) throw typeError(operation, a, b);
    }

    // ------------------------------------------------------------------
    // arithmetic
    // ------------------------------------------------------------------

    public Node add(Node o) { return binary(o, Op.ADD); }
    public Node add(float o) { return binary(builder.f(o), Op.ADD); }
    public Node add(int o) { return binary(builder.i(o), Op.ADD); }
    public Node sub(Node o) { return binary(o, Op.SUB); }
    public Node sub(float o) { return binary(builder.f(o), Op.SUB); }
    public Node sub(int o) { return binary(builder.i(o), Op.SUB); }
    public Node mul(Node o) { return binary(o, Op.MUL); }
    public Node mul(float o) { return binary(builder.f(o), Op.MUL); }
    public Node mul(int o) { return binary(builder.i(o), Op.MUL); }
    public Node div(Node o) { return binary(o, Op.DIV); }
    public Node div(float o) { return binary(builder.f(o), Op.DIV); }
    public Node div(int o) { return binary(builder.i(o), Op.DIV); }
    public Node mod(Node o) { return binary(o, Op.MOD); }
    public Node mod(float o) { return binary(builder.f(o), Op.MOD); }
    public Node mod(int o) { return binary(builder.i(o), Op.MOD); }
    public Node pow(Node o) { return binary(o, Op.POW); }
    public Node pow(float o) { return binary(builder.f(o), Op.POW); }

    public Node min(Node o) { return binary(o, Op.MIN); }
    public Node min(float o) { return binary(builder.f(o), Op.MIN); }
    public Node min(int o) { return binary(builder.i(o), Op.MIN); }
    public Node max(Node o) { return binary(o, Op.MAX); }
    public Node max(float o) { return binary(builder.f(o), Op.MAX); }
    public Node max(int o) { return binary(builder.i(o), Op.MAX); }

    public Node clamp(Node lo, Node hi) {
        Type rt = numericResult(Op.CLAMP, this, lo);
        numericResult(Op.CLAMP, this, hi);
        return builder.make(Op.CLAMP, rt, new Node[]{this, lo, hi}, null, null, 0, hi.javaLocation);
    }

    public Node clamp(float lo, float hi) { return clamp(builder.f(lo), builder.f(hi)); }
    public Node saturate() { return builder.make(Op.SATURATE, type(), new Node[]{this}, null, null, 0, javaLocation); }
    public Node abs() { return unary(Op.ABS); }
    public Node sign() { return unary(Op.SIGN); }
    public Node neg() { return unary(Op.NEG); }

    // ------------------------------------------------------------------
    // interpolation and scalar math
    // ------------------------------------------------------------------

    public Node mix(Node b, Node t) {
        Type ab = mixedFloatType(this, b, "mix");
        boolean fa = aIsScalar(t);
        if (!fa && t.type() != ab) throw typeError("mix", b, t);
        if (t.type().isSampler() || t.type() == Type.BOOL || t.type() == Type.INT) throw typeError("mix", b, t);
        return builder.make(Op.MIX, ab, new Node[]{this, b, t}, null, null, 0, t.javaLocation);
    }

    private static boolean aIsScalar(Node n) { return n.type().isScalar(); }

    public Node mix(Node b, float t) { return mix(b, builder.f(t)); }
    public Node mix(float b, float t) { return mix(builder.f(b), builder.f(t)); }

    public Node step(Node x) {
        Type t = mixedFloatType(this, x, "step");
        return builder.make(Op.STEP, t, new Node[]{this, x}, null, null, 0, x.javaLocation);
    }
    public Node step(float x) { return step(builder.f(x)); }
    public static Node step(Node edge, Node x) { return x.step(edge); }

    public Node smoothstep(Node e1, Node e2) {
        Type t = mixedFloatType(e1, e2, "smoothstep");
        mixedFloatType(this, e1, "smoothstep");
        return builder.make(Op.SMOOTHSTEP, t == type() ? t : type(),
                new Node[]{e1, e2, this}, null, null, 0, e2.javaLocation);
    }
    public Node smoothstep(float e1, float e2) {
        return smoothstep(builder.f(e1), builder.f(e2));
    }
    public static Node smoothstep(Node e0, Node e1, Node x) { return x.smoothstep(e0, e1); }

    public Node floor() { return unary(Op.FLOOR); }
    public Node ceil() { return unary(Op.CEIL); }
    public Node fract() { return unary(Op.FRACT); }
    public Node round() { return unary(Op.ROUND); }
    public Node sqrt() { return unary(Op.SQRT); }
    public Node inverseSqrt() { return unary(Op.INV_SQRT); }
    public Node exp() { return unary(Op.EXP); }
    public Node log() { return unary(Op.LOG); }

    // ------------------------------------------------------------------
    // trigonometry
    // ------------------------------------------------------------------

    public Node sin() { return unary(Op.SIN); }
    public Node cos() { return unary(Op.COS); }
    public Node tan() { return unary(Op.TAN); }
    public Node asin() { return unary(Op.ASIN); }
    public Node acos() { return unary(Op.ACOS); }
    public Node atan() { return unary(Op.ATAN); }
    public Node atan2(Node x) { return binary(x, Op.ATAN2); }
    public static Node atan2(Node y, Node x) { return y.atan2(x); }
    public Node radians() { return unary(Op.RADIANS); }
    public Node degrees() { return unary(Op.DEGREES); }

    // ------------------------------------------------------------------
    // vector math
    // ------------------------------------------------------------------

    public Node dot(Node o) {
        requireSameVector(this, o, "dot");
        return builder.make(Op.DOT, Type.FLOAT, new Node[]{this, o}, null, null, 0, o.javaLocation);
    }

    public Node cross(Node o) {
        if (type() != Type.VEC3 || o.type() != Type.VEC3) throw typeError("cross", this, o);
        return builder.make(Op.CROSS, Type.VEC3, new Node[]{this, o}, null, null, 0, o.javaLocation);
    }

    public Node length() {
        requireVector(this, "length");
        return builder.make(Op.LENGTH, Type.FLOAT, new Node[]{this}, null, null, 0, javaLocation);
    }

    public Node normalize() {
        requireVector(this, "normalize");
        return builder.make(Op.NORMALIZE, type(), new Node[]{this}, null, null, 0, javaLocation);
    }

    public Node distance(Node o) {
        requireSameVector(this, o, "distance");
        return builder.make(Op.DISTANCE, Type.FLOAT, new Node[]{this, o}, null, null, 0, o.javaLocation);
    }

    public Node reflect(Node n) {
        requireSameVector(this, n, "reflect");
        return builder.make(Op.REFLECT, type(), new Node[]{this, n}, null, null, 0, n.javaLocation);
    }

    public Node refract(Node n, float eta) {
        return refract(n, builder.f(eta));
    }

    public Node refract(Node n, Node eta) {
        requireSameVector(this, n, "refract");
        if (eta.type() != Type.FLOAT) throw typeError("refract", n, eta);
        return builder.make(Op.REFRACT, type(), new Node[]{this, n, eta}, null, null, 0, eta.javaLocation);
    }

    /** {@code N.faceForward(I, Nref)} maps to GLSL {@code faceforward(N, I, Nref)}. */
    public Node faceForward(Node i, Node nref) {
        requireSameVector(this, i, "face forward");
        requireSameVector(this, nref, "face forward");
        return builder.make(Op.FACE_FORWARD, type(), new Node[]{this, i, nref}, null, null, 0, nref.javaLocation);
    }

    // ------------------------------------------------------------------
    // components
    // ------------------------------------------------------------------

    public Node swizzle(String swizzle) {
        if (swizzle == null || swizzle.isEmpty() || swizzle.length() > 4) {
            throw new GameException("Shader swizzle must contain 1..4 channels, got '"
                    + swizzle + "' on node created at " + javaLocation);
        }
        int available = type().isScalar() ? 1 : type().components();
        StringBuilder canonical = new StringBuilder(swizzle.length());
        for (int i = 0; i < swizzle.length(); i++) {
            char c = swizzle.charAt(i);
            int index;
            switch (c) {
                case 'x': case 'r': case 's': index = 0; break;
                case 'y': case 'g': case 't': index = 1; break;
                case 'z': case 'b': case 'p': index = 2; break;
                case 'w': case 'a': case 'q': index = 3; break;
                default: throw new GameException("Shader swizzle '" + swizzle
                        + "' has invalid channel '" + c + "' at index " + i
                        + " for " + type() + " node created at " + javaLocation);
            }
            if (index >= available) {
                throw new GameException("Shader swizzle '" + swizzle + "' needs channel '"
                        + c + "' but " + type() + " has only " + available
                        + " components; node created at " + javaLocation);
            }
            canonical.append("xyzw".charAt(index));
        }
        String s = canonical.toString();
        if (s.equals("x") || s.equals("y") || s.equals("z") || s.equals("w")) {
            return builder.make(Op.SWIZZLE, Type.FLOAT, new Node[]{this}, s, null, 0, javaLocation);
        }
        return builder.make(Op.SWIZZLE, Type.vector(s.length()), new Node[]{this}, s, null, 0, javaLocation);
    }

    private Node channel(String name, int index) {
        if (!type().isScalar() && type().components() <= index) {
            throw new GameException("Shader channel '" + name + "' is not available on "
                    + type() + " node created at " + javaLocation);
        }
        if (type().isScalar() && index != 0) {
            throw new GameException("Shader channel '" + name + "' is not available on "
                    + type() + " node created at " + javaLocation);
        }
        return swizzle(name);
    }

    public Node x() { return channel("x", 0); }
    public Node y() { return channel("y", 1); }
    public Node z() { return channel("z", 2); }
    public Node w() { return channel("w", 3); }
    public Node xy() { return swizzle("xy"); }
    public Node xyz() { return swizzle("xyz"); }
    public Node rgb() { return swizzle("rgb"); }

    public Node append(Node other) {
        int total = (type().isScalar() ? 1 : type().components())
                + (other.type().isScalar() ? 1 : other.type().components());
        if (total < 2 || total > 4 || type().isSampler() || other.type().isSampler()
                || type().isMatrix() || other.type().isMatrix()
                || type() == Type.BOOL || other.type() == Type.BOOL
                || type() == Type.INT || other.type() == Type.INT) {
            throw typeError("append", this, other);
        }
        return builder.make(Op.APPEND, Type.vector(total), new Node[]{this, other},
                null, null, 0, other.javaLocation);
    }

    public Node splat() {
        if (isConstant() && type() == Type.FLOAT) {
            double v = expr.num.length > 0 ? expr.num[0] : 0;
            return builder.v3((float) v, (float) v, (float) v);
        }
        if (type().isVector()) return this;
        if (type() != Type.FLOAT) throw typeError("splat", this);
        return builder.make(Op.SPLAT, Type.VEC3, new Node[]{this}, null, null, 3, javaLocation);
    }

    public Node vec3() {
        if (type() == Type.VEC3) return this;
        if (type() == Type.VEC4) return swizzle("xyz");
        if (type() == Type.FLOAT) return splat();
        if (type() == Type.VEC2) return append(builder.f(0f));
        throw typeError("vec3", this);
    }

    public Node vec4(Node w) {
        if (type() == Type.VEC3) return append(w);
        if (type() == Type.FLOAT) return splat().append(w);
        if (type() == Type.VEC2) return append(builder.f(0f)).append(w);
        if (type() == Type.VEC4) return swizzle("xyz").append(w);
        throw typeError("vec4", this, w);
    }

    // ------------------------------------------------------------------
    // logic
    // ------------------------------------------------------------------

    public Node eq(Node o) { return comparison(o, Op.EQ); }
    public Node eq(float o) { return comparison(builder.f(o), Op.EQ); }
    public Node eq(int o) { return comparison(builder.i(o), Op.EQ); }
    public Node ne(Node o) { return comparison(o, Op.NE); }
    public Node ne(float o) { return comparison(builder.f(o), Op.NE); }
    public Node ne(int o) { return comparison(builder.i(o), Op.NE); }
    public Node lt(Node o) { return comparison(o, Op.LT); }
    public Node lt(float o) { return comparison(builder.f(o), Op.LT); }
    public Node lt(int o) { return comparison(builder.i(o), Op.LT); }
    public Node gt(Node o) { return comparison(o, Op.GT); }
    public Node gt(float o) { return comparison(builder.f(o), Op.GT); }
    public Node gt(int o) { return comparison(builder.i(o), Op.GT); }
    public Node le(Node o) { return comparison(o, Op.LE); }
    public Node le(float o) { return comparison(builder.f(o), Op.LE); }
    public Node le(int o) { return comparison(builder.i(o), Op.LE); }
    public Node ge(Node o) { return comparison(o, Op.GE); }
    public Node ge(float o) { return comparison(builder.f(o), Op.GE); }
    public Node ge(int o) { return comparison(builder.i(o), Op.GE); }

    public Node and(Node o) {
        if (type() != Type.BOOL || o.type() != Type.BOOL) throw typeError("and", this, o);
        return builder.make(Op.AND, Type.BOOL, new Node[]{this, o}, null, null, 0, o.javaLocation);
    }

    public Node or(Node o) {
        if (type() != Type.BOOL || o.type() != Type.BOOL) throw typeError("or", this, o);
        return builder.make(Op.OR, Type.BOOL, new Node[]{this, o}, null, null, 0, o.javaLocation);
    }

    public Node not() {
        if (type() != Type.BOOL) throw typeError("not", this);
        return builder.make(Op.NOT, Type.BOOL, new Node[]{this}, null, null, 0, javaLocation);
    }

    /** This node is the condition. */
    public Node select(Node ifTrue, Node ifFalse) { return select(this, ifTrue, ifFalse); }

    public static Node select(Node cond, Node ifTrue, Node ifFalse) {
        if (cond.type() != Type.BOOL) throw typeError("select", cond, ifTrue);
        Type t = mixedFloatType(ifTrue, ifFalse, "select");
        if (ifTrue.type() == Type.INT || ifFalse.type() == Type.INT) {
            if (ifTrue.type() != ifFalse.type()) throw typeError("select", ifTrue, ifFalse);
            t = Type.INT;
        }
        return cond.builder.make(Op.SELECT, t, new Node[]{cond, ifTrue, ifFalse},
                null, null, 0, ifFalse.javaLocation);
    }

    // ------------------------------------------------------------------
    // derived math (composed from primitive ops so folding/CSE apply uniformly)
    // ------------------------------------------------------------------

    public Node remap(Node inMin, Node inMax, Node outMin, Node outMax) {
        Node t = sub(inMin).div(inMax.sub(inMin));
        return outMin.mix(outMax, t);
    }

    public Node remap(float inMin, float inMax, float outMin, float outMax) {
        return remap(builder.f(inMin), builder.f(inMax), builder.f(outMin), builder.f(outMax));
    }

    public Node inverseLerp(Node a, Node b) { return sub(a).div(b.sub(a)); }
    public Node inverseLerp(float a, float b) { return inverseLerp(builder.f(a), builder.f(b)); }
    public Node lerp(Node b, Node t) { return mix(b, t); }
    public Node lerp(Node b, float t) { return mix(b, t); }

    public Node pingPong() { return mul(0.5f).fract().mul(2f).sub(1f).abs(); }
    public Node wrap() { return fract(); }
    public Node quantize(float steps) { return quantize(builder.f(steps)); }
    public Node quantize(Node steps) { return mul(steps).add(0.5f).floor().div(steps); }
    public Node dither(Node seed) {
        return builder.make(Op.DITHER, type(), new Node[]{this, seed}, null, null, 0, seed.javaLocation);
    }

    // ------------------------------------------------------------------
    // conversions and matrices
    // ------------------------------------------------------------------

    public Node toFloat() {
        if (type() == Type.FLOAT || type().isVector()) return this;
        if (type() != Type.INT && type() != Type.BOOL) throw typeError("to float", this);
        return builder.make(Op.CONVERT, Type.FLOAT, new Node[]{this}, null, null, 0, javaLocation);
    }

    public Node toInt() {
        if (type() == Type.INT) return this;
        if (type() != Type.FLOAT && type() != Type.BOOL) throw typeError("to int", this);
        return builder.make(Op.CONVERT, Type.INT, new Node[]{this}, null, null, 0, javaLocation);
    }

    public Node inverse() {
        if (!type().isMatrix()) throw typeError("inverse", this);
        return builder.make(Op.INVERSE, type(), new Node[]{this}, null, null, 0, javaLocation);
    }

    public Node transpose() {
        if (!type().isMatrix()) throw typeError("transpose", this);
        return builder.make(Op.TRANSPOSE, type(), new Node[]{this}, null, null, 0, javaLocation);
    }

    @Override
    public String toString() {
        return (hasName() ? name() : "n" + id) + ":" + type + "@" + expr.op;
    }
}

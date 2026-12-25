package onestep.internal.shader;

import onestep.shader.Node;

/**
 * Small pure-Java evaluator used for constant folding. A {@code null} result means the
 * subtree is not fully constant (or the operation is intentionally not folded).
 */
public final class CpuEvaluator {
    private CpuEvaluator() {}

    public static boolean canEvaluate(Node n) {
        return evaluate(n) != null;
    }

    /** Returns Double (scalars), boolean (BOOL) or double[] (vectors/matrices). */
    public static Object evaluate(Node n) {
        return n == null ? null : evaluateExpr(n.expr(), n.type());
    }

    /** Evaluates an expression before a node is interned, so folding never creates dead nodes. */
    public static Object evaluateExpr(Node.Expr e, Node.Type type) {
        if (e.op == Node.Op.CONST) {
            if (e.num.length == 0) return null;
            if (type == Node.Type.BOOL) return e.num[0] != 0;
            return e.num.length == 1 ? Double.valueOf(e.num[0]) : e.num.clone();
        }
        Object[] a = new Object[e.in.length];
        for (int i = 0; i < e.in.length; i++) {
            a[i] = evaluate(e.in[i]);
            if (a[i] == null) return null;
        }
        switch (e.op) {
            case ADD: return componentwise(2, a, (x, y) -> x + y);
            case SUB: return componentwise(2, a, (x, y) -> x - y);
            case MUL:
                if (type.isMatrix()) return null;
                return componentwise(2, a, (x, y) -> x * y);
            case DIV: return componentwise(2, a, (x, y) -> x / y);
            case MOD: return componentwise(2, a, (x, y) -> x - y * Math.floor(x / y));
            case POW:
                if (type == Node.Type.INT) return null;
                return componentwise(2, a, Math::pow);
            case MIN: return componentwise(2, a, Math::min);
            case MAX: return componentwise(2, a, Math::max);
            case CLAMP: return componentwise(3, a, (x, lo, hi) -> Math.min(Math.max(x, lo), hi));
            case SATURATE: return componentwise(1, a, x -> clamp01(x));
            case ABS: return componentwise(1, a, Math::abs);
            case SIGN: return componentwise(1, a, Math::signum);
            case NEG: return componentwise(1, a, x -> -x);
            case FLOOR: return componentwise(1, a, Math::floor);
            case CEIL: return componentwise(1, a, Math::ceil);
            case FRACT: return componentwise(1, a, x -> x - Math.floor(x));
            case ROUND: return componentwise(1, a, x -> Math.floor(x + 0.5));
            case SQRT: return componentwise(1, a, x -> Math.sqrt(Math.max(0, x)));
            case INV_SQRT: return componentwise(1, a, x -> 1.0 / Math.sqrt(Math.max(1e-20, x)));
            case EXP: return componentwise(1, a, Math::exp);
            case LOG: return componentwise(1, a, x -> Math.log(Math.max(1e-20, x)));
            case SIN: return componentwise(1, a, Math::sin);
            case COS: return componentwise(1, a, Math::cos);
            case TAN: return componentwise(1, a, Math::tan);
            case ASIN: return componentwise(1, a, x -> Math.asin(clamp(x, -1, 1)));
            case ACOS: return componentwise(1, a, x -> Math.acos(clamp(x, -1, 1)));
            case ATAN: return componentwise(1, a, Math::atan);
            case ATAN2: return componentwise(2, a, Math::atan2);
            case RADIANS: return componentwise(1, a, Math::toRadians);
            case DEGREES: return componentwise(1, a, Math::toDegrees);
            case MIX: return componentwise(3, a, (x, y, t) -> x + (y - x) * t);
            case STEP: return componentwise(2, a, (edge, x) -> x < edge ? 0 : 1);
            case SMOOTHSTEP:
                return componentwise(3, a, (e0, e1, x) -> {
                    double t = clamp01((x - e0) / Math.max(1e-20, e1 - e0));
                    return t * t * (3 - 2 * t);
                });
            case DOT: {
                double[] x = arr(a[0]), y = arr(a[1]);
                double sum = 0;
                for (int i = 0; i < x.length; i++) sum += x[i] * y[i];
                return sum;
            }
            case LENGTH: {
                double[] x = arr(a[0]);
                return norm(x);
            }
            case DISTANCE: {
                double[] x = arr(a[0]), y = arr(a[1]);
                double sum = 0;
                for (int i = 0; i < x.length; i++) { double d = x[i] - y[i]; sum += d * d; }
                return Math.sqrt(sum);
            }
            case NORMALIZE: {
                double[] x = arr(a[0]);
                double len = norm(x);
                double[] out = new double[x.length];
                for (int i = 0; i < x.length; i++) out[i] = x[i] / Math.max(len, 1e-20);
                return pack(type, out);
            }
            case CROSS: {
                double[] x = arr(a[0]), y = arr(a[1]);
                if (x.length < 3 || y.length < 3) return null;
                return pack(type, new double[]{
                        x[1] * y[2] - x[2] * y[1],
                        x[2] * y[0] - x[0] * y[2],
                        x[0] * y[1] - x[1] * y[0]});
            }
            case REFLECT: {
                double[] i = arr(a[0]), nn = arr(a[1]);
                double d = 2 * dot(i, nn);
                double[] out = new double[i.length];
                for (int k = 0; k < out.length; k++) out[k] = i[k] - d * nn[k];
                return pack(type, out);
            }
            case FACE_FORWARD: {
                double[] nn = arr(a[0]), inc = arr(a[1]), ref = arr(a[2]);
                return Boolean.valueOf(dot(ref, inc) < 0) ? pack(type, nn) : pack(type, scale(nn, -1));
            }
            case SWIZZLE: {
                double[] x = arr(a[0]);
                double[] out = new double[e.text.length()];
                for (int k = 0; k < out.length; k++) {
                    char c = e.text.charAt(k);
                    int idx = "xyzw".indexOf(c);
                    if (idx < 0 || idx >= x.length) return null;
                    out[k] = x[idx];
                }
                return pack(type, out);
            }
            case APPEND: {
                double[] x = arr(a[0]), y = arr(a[1]);
                double[] out = new double[x.length + y.length];
                System.arraycopy(x, 0, out, 0, x.length);
                System.arraycopy(y, 0, out, x.length, y.length);
                return pack(type, out);
            }
            case SPLAT: {
                double v = scalar(a[0]);
                double[] out = new double[e.aux];
                for (int k = 0; k < out.length; k++) out[k] = v;
                return pack(type, out);
            }
            case EQ: case NE: case LT: case GT: case LE: case GE: {
                double[] x = arr(a[0]), y = arr(a[1]);
                boolean all = true;
                for (int k = 0; k < x.length; k++) {
                    boolean bit;
                    switch (e.op) {
                        case EQ: bit = x[k] == y[k]; break;
                        case NE: bit = x[k] != y[k]; break;
                        case LT: bit = x[k] < y[k]; break;
                        case GT: bit = x[k] > y[k]; break;
                        case LE: bit = x[k] <= y[k]; break;
                        default: bit = x[k] >= y[k]; break;
                    }
                    all &= bit;
                }
                return all;
            }
            case AND: return bool(a[0]) && bool(a[1]);
            case OR: return bool(a[0]) || bool(a[1]);
            case NOT: return !bool(a[0]);
            case SELECT: case IF_ELSE: return bool(a[0]) ? a[1] : a[2];
            case CONVERT:
                if (type == Node.Type.INT) return (double) (long) scalar(a[0]);
                return scalar(a[0]);
            case FOR_LOOP:
                return a.length == 0 ? null : a[a.length - 1];
            case TRANSPOSE: {
                double[] m = arr(a[0]);
                int dim = (int) Math.sqrt(m.length);
                double[] out = new double[m.length];
                for (int r = 0; r < dim; r++)
                    for (int c = 0; c < dim; c++) out[c * dim + r] = m[r * dim + c];
                return out;
            }
            default:
                return null;
        }
    }

    @FunctionalInterface
    private interface Op1 { double apply(double x); }
    @FunctionalInterface
    private interface Op2 { double apply(double x, double y); }
    @FunctionalInterface
    private interface Op3 { double apply(double x, double y, double z); }

    private static Object componentwise(int count, Object[] in, Op1 op) {
        double[] x = arr(in[0]);
        double[] out = new double[x.length];
        for (int k = 0; k < x.length; k++) out[k] = op.apply(x[k]);
        return pack(in[0] instanceof double[] ? Node.Type.VEC4 : Node.Type.FLOAT, out, count);
    }

    private static Object componentwise(int count, Object[] in, Op2 op) {
        double[] x = arr(in[0]), y = arr(in[1]);
        int n = Math.max(x.length, y.length);
        double[] out = new double[n];
        for (int k = 0; k < n; k++) out[k] = op.apply(at(x, k), at(y, k));
        return pack(resultType(in[0], in[1]), out, count);
    }

    private static Object componentwise(int count, Object[] in, Op3 op) {
        double[] x = arr(in[0]), y = arr(in[1]), z = arr(in[2]);
        int n = Math.max(x.length, Math.max(y.length, z.length));
        double[] out = new double[n];
        for (int k = 0; k < n; k++) out[k] = op.apply(at(x, k), at(y, k), at(z, k));
        return pack(resultType(in[0], in[1], in[2]), out, count);
    }

    private static Node.Type resultType(Object... values) {
        for (Object v : values) if (v instanceof double[]) return Node.Type.vector(((double[]) v).length);
        return Node.Type.FLOAT;
    }

    private static Object pack(Node.Type type, double[] v) {
        if (type.isScalar()) return Double.valueOf(v[0]);
        return v;
    }

    private static Object pack(Node.Type fallback, double[] v, int count) {
        return pack(fallback, v);
    }

    private static double[] arr(Object v) {
        if (v instanceof double[]) return (double[]) v;
        return new double[]{((Number) v).doubleValue()};
    }

    private static double scalar(Object v) {
        return v instanceof double[] ? ((double[]) v)[0] : ((Number) v).doubleValue();
    }

    private static double at(double[] a, int i) { return a[Math.min(i, a.length - 1)]; }

    private static boolean bool(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        return ((Number) v).doubleValue() != 0;
    }

    private static double dot(double[] a, double[] b) {
        double s = 0;
        for (int i = 0; i < a.length; i++) s += a[i] * b[i];
        return s;
    }

    private static double[] scale(double[] a, double k) {
        double[] out = new double[a.length];
        for (int i = 0; i < a.length; i++) out[i] = a[i] * k;
        return out;
    }

    private static double norm(double[] a) { return Math.sqrt(dot(a, a)); }
    private static double clamp(double x, double lo, double hi) { return Math.min(Math.max(x, lo), hi); }
    private static double clamp01(double x) { return clamp(x, 0, 1); }
}

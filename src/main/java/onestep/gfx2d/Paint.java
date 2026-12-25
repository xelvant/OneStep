package onestep.gfx2d;

import onestep.math.Color;

/** Per-vertex color source. Canvas samples Paint at each generated corner. */
public abstract class Paint {
    public abstract Color sample(float u, float v);

    /** Allocation-free variant used by the Canvas vertex emitter. */
    public Color sampleInto(float u, float v, Color out) {
        Color c = sample(u, v);
        out.r = c.r; out.g = c.g; out.b = c.b; out.a = c.a;
        return out;
    }

    public static Paint color(Color c) {
        Color color = c == null ? Color.WHITE : c;
        return new Paint() {
            @Override public Color sample(float u, float v){ return color; }
            @Override public String toString(){ return "SolidPaint" + color; }
        };
    }
}

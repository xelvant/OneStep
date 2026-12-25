package onestep.gfx2d;

import onestep.math.Color;

import java.util.ArrayList;
import java.util.List;

/** Linear multi-stop gradient sampled in normalized rect space. */
public final class Gradient extends Paint {
    private final float x0, y0, x1, y1;
    private final List<Float> stops = new ArrayList<>();
    private final List<Color> colors = new ArrayList<>();

    public Gradient(float x0, float y0, float x1, float y1){
        this.x0=x0; this.y0=y0; this.x1=x1; this.y1=y1;
    }

    public static Gradient horizontal(Color a, Color b){ return new Gradient(0,0,1,0).add(0,a).add(1,b); }
    public static Gradient vertical(Color a, Color b){ return new Gradient(0,0,0,1).add(0,a).add(1,b); }

    public Gradient add(float stop, Color color) {
        stops.add(Math.max(0f, Math.min(1f, stop)));
        colors.add(color == null ? Color.WHITE : color);
        return this;
    }

    @Override public Color sample(float u, float v) {
        return sampleInto(u, v, new Color());
    }

    @Override public Color sampleInto(float u, float v, Color out) {
        if (colors.isEmpty()) { out.r=out.g=out.b=out.a=1f; return out; }
        float dx=x1-x0, dy=y1-y0;
        float len2=dx*dx+dy*dy;
        float t = len2 <= 1e-8f ? 0f : ((u-x0)*dx+(v-y0)*dy)/len2;
        t = Math.max(0f, Math.min(1f, t));
        Color a=colors.get(0), b=colors.get(colors.size()-1);
        float f=0f;
        if (colors.size()>1) {
            for (int i=1;i<stops.size();i++) {
                float stop=stops.get(i);
                if (t<=stop || i==stops.size()-1) {
                    a=colors.get(i-1); b=colors.get(i);
                    float s=stops.get(i-1);
                    f=stop<=s?0f:(t-s)/(stop-s);
                    break;
                }
            }
        }
        out.r=a.r+(b.r-a.r)*f;
        out.g=a.g+(b.g-a.g)*f;
        out.b=a.b+(b.b-a.b)*f;
        out.a=a.a+(b.a-a.a)*f;
        return out;
    }
}

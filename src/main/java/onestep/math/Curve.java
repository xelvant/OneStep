package onestep.math;

import java.util.List;

/** Piecewise-linear 2D curve with cached cumulative chord lengths. */
public final class Curve {
    public final List<Vec2> points;
    private float[] cumulative = new float[]{0f};
    private int cachedCount = -1;

    public Curve(List<Vec2> pts){ points=pts; }
    public static Curve of(List<Vec2> pts){ return new Curve(pts); }

    /** Recomputes cached lengths after the backing point list changes. */
    public Curve refresh(){ cachedCount=-1; return this; }

    private void rebuild(){
        int count=points==null?0:points.size();
        if (count==cachedCount) return;
        cachedCount=count;
        if (count<2) { cumulative=new float[]{0f}; return; }
        cumulative=new float[count];
        float sum=0f;
        float px=points.get(0).x, py=points.get(0).y;
        cumulative[0]=0f;
        for (int i=1;i<count;i++) {
            Vec2 p=points.get(i);
            float dx=p.x-px, dy=p.y-py;
            sum+=(float)Math.sqrt(dx*dx+dy*dy);
            cumulative[i]=sum;
            px=p.x; py=p.y;
        }
    }

    /** Linear interpolation of the Y channel over the control-point index parameter. */
    public float sample(float t){
        if (points==null || points.isEmpty()) return 0f;
        if (points.size()==1) return points.get(0).y;
        float u=Mathf.clamp(t,0f,1f);
        float pos=u*(points.size()-1);
        int i=Math.min(points.size()-2, (int)pos);
        float lt=pos-i;
        return Mathf.lerp(points.get(i).y, points.get(i+1).y, lt);
    }

    /** Derivative of {@link #sample(float)} with respect to the 0..1 parameter. */
    public float tangent(float t){
        float u=Mathf.clamp(t,0f,1f);
        float h=1e-3f;
        float a=sample(Math.max(0f,u-h));
        float b=sample(Math.min(1f,u+h));
        float span=Math.min(1f,u+h)-Math.max(0f,u-h);
        return span>1e-8f ? (b-a)/span : 0f;
    }

    public float length(){
        rebuild();
        return cumulative[cumulative.length-1];
    }

    /** Maps a normalized arc-length position (0..1) to the control-point parameter (0..1). */
    public float arcLengthParam(float s){
        rebuild();
        int n=cumulative.length;
        if (n<2) return 0f;
        float total=cumulative[n-1];
        if (total<=1e-8f) return 0f;
        float target=Mathf.clamp(s,0f,1f)*total;
        int lo=0, hi=n-1;
        while (lo<hi-1) {
            int mid=(lo+hi)>>>1;
            if (cumulative[mid]<=target) lo=mid; else hi=mid;
        }
        float span=cumulative[hi]-cumulative[lo];
        float f=span>1e-8f ? (target-cumulative[lo])/span : 0f;
        return (lo+f)/(n-1);
    }

    /** Maps a distance in world units to the control-point parameter (0..1). */
    public float paramAtDistance(float distance){
        rebuild();
        float total=cumulative[cumulative.length-1];
        return total<=1e-8f ? 0f : arcLengthParam(distance/total);
    }
}

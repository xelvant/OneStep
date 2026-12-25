package onestep.math;

import java.util.List;

/** 3D spline with cached arc-length table for constant-speed traversal. */
public final class Spline {
    public enum Kind { LINEAR, CATMULL_ROM, BEZIER }

    public final List<Vec3> pts;
    public final Kind kind;
    private final Vec3 scratchA = new Vec3();
    private final Vec3 scratchB = new Vec3();
    private float[] cumulative = new float[]{0f};
    private int cachedCount = -1;
    private int cachedSteps = -1;
    private int samplesPerSegment = 24;

    public Spline(List<Vec3> p){ this(p, Kind.LINEAR); }

    private Spline(List<Vec3> p, Kind kind){
        this.pts = p;
        this.kind = kind == null ? Kind.LINEAR : kind;
    }

    public static Spline catmullRom(List<Vec3> p){ return new Spline(p, Kind.CATMULL_ROM); }
    public static Spline bezier(List<Vec3> p){ return new Spline(p, Kind.BEZIER); }

    /** Number of sub-samples used per control segment when integrating arc length. */
    public Spline samplesPerSegment(int value){
        samplesPerSegment=Math.max(2, value);
        cachedSteps=-1;
        return this;
    }

    public Spline refresh(){ cachedCount=-1; cachedSteps=-1; return this; }

    private int size(){ return pts==null?0:pts.size(); }

    private int segments(){
        int n=size();
        if (n<2) return 1;
        return kind==Kind.BEZIER ? Math.max(1, (n-1)/3) : n-1;
    }

    public Vec3 sample(float t){ return sample(t, new Vec3()); }

    /** Writes the point at parameter t (0..1) into {@code out}; no heap allocation. */
    public Vec3 sample(float t, Vec3 out){
        int n=size();
        if (n==0) return out.set(0f,0f,0f);
        if (n==1) return out.set(pts.get(0));
        float u=Mathf.clamp(t,0f,1f);
        int segs=segments();
        float pos=u*segs;
        int i=Math.min(segs-1, (int)pos);
        float s=pos-i;

        if (kind==Kind.BEZIER && n>=4) {
            int base=i*3;
            if (base+3>=n) base=n-4;
            return bezierPoint(pts.get(base), pts.get(base+1), pts.get(base+2), pts.get(base+3), s, out);
        }
        if (kind==Kind.CATMULL_ROM && n>=3) {
            Vec3 p0=pts.get(Math.max(0,i-1));
            Vec3 p1=pts.get(i);
            Vec3 p2=pts.get(i+1);
            Vec3 p3=pts.get(Math.min(n-1,i+2));
            float s2=s*s, s3=s2*s;
            out.x=0.5f*(2f*p1.x+(-p0.x+p2.x)*s+(2f*p0.x-5f*p1.x+4f*p2.x-p3.x)*s2
                    +(-p0.x+3f*p1.x-3f*p2.x+p3.x)*s3);
            out.y=0.5f*(2f*p1.y+(-p0.y+p2.y)*s+(2f*p0.y-5f*p1.y+4f*p2.y-p3.y)*s2
                    +(-p0.y+3f*p1.y-3f*p2.y+p3.y)*s3);
            out.z=0.5f*(2f*p1.z+(-p0.z+p2.z)*s+(2f*p0.z-5f*p1.z+4f*p2.z-p3.z)*s2
                    +(-p0.z+3f*p1.z-3f*p2.z+p3.z)*s3);
            return out;
        }
        Vec3 a=pts.get(i), b=pts.get(Math.min(n-1,i+1));
        out.x=a.x+(b.x-a.x)*s;
        out.y=a.y+(b.y-a.y)*s;
        out.z=a.z+(b.z-a.z)*s;
        return out;
    }

    private static Vec3 bezierPoint(Vec3 p0,Vec3 p1,Vec3 p2,Vec3 p3,float s,Vec3 out){
        float q=1f-s;
        float a=q*q*q, b=3f*q*q*s, c=3f*q*s*s, d=s*s*s;
        out.x=a*p0.x+b*p1.x+c*p2.x+d*p3.x;
        out.y=a*p0.y+b*p1.y+c*p2.y+d*p3.y;
        out.z=a*p0.z+b*p1.z+c*p2.z+d*p3.z;
        return out;
    }

    /** Unit tangent at parameter t. */
    public Vec3 tangent(float t){ return tangent(t, new Vec3()); }

    /** Unit tangent written into {@code out} without allocating. */
    public Vec3 tangent(float t, Vec3 out){
        int n=size();
        if (n<2) return out.set(0f,0f,1f);
        float u=Mathf.clamp(t,0f,1f);
        int segs=segments();
        float pos=u*segs;
        int i=Math.min(segs-1,(int)pos);
        float s=pos-i;
        if (kind==Kind.BEZIER && n>=4) {
            int base=i*3;
            if (base+3>=n) base=n-4;
            Vec3 p0=pts.get(base),p1=pts.get(base+1),p2=pts.get(base+2),p3=pts.get(base+3);
            float q=1f-s;
            out.x=3f*q*q*(p1.x-p0.x)+6f*q*s*(p2.x-p1.x)+3f*s*s*(p3.x-p2.x);
            out.y=3f*q*q*(p1.y-p0.y)+6f*q*s*(p2.y-p1.y)+3f*s*s*(p3.y-p2.y);
            out.z=3f*q*q*(p1.z-p0.z)+6f*q*s*(p2.z-p1.z)+3f*s*s*(p3.z-p2.z);
        } else if (kind==Kind.CATMULL_ROM && n>=3) {
            Vec3 p0=pts.get(Math.max(0,i-1)),p1=pts.get(i),p2=pts.get(i+1),p3=pts.get(Math.min(n-1,i+2));
            float s2=s*s;
            out.x=0.5f*((-p0.x+p2.x)+2f*(2f*p0.x-5f*p1.x+4f*p2.x-p3.x)*s
                    +3f*(-p0.x+3f*p1.x-3f*p2.x+p3.x)*s2);
            out.y=0.5f*((-p0.y+p2.y)+2f*(2f*p0.y-5f*p1.y+4f*p2.y-p3.y)*s
                    +3f*(-p0.y+3f*p1.y-3f*p2.y+p3.y)*s2);
            out.z=0.5f*((-p0.z+p2.z)+2f*(2f*p0.z-5f*p1.z+4f*p2.z-p3.z)*s
                    +3f*(-p0.z+3f*p1.z-3f*p2.z+p3.z)*s2);
        } else {
            Vec3 a=pts.get(i), b=pts.get(Math.min(n-1,i+1));
            out.set(b.x-a.x, b.y-a.y, b.z-a.z);
        }
        float l=(float)Math.sqrt(out.x*out.x+out.y*out.y+out.z*out.z);
        if (l>1e-8f) { out.x/=l; out.y/=l; out.z/=l; }
        return out;
    }

    private void rebuild(){
        int count=size();
        int steps=segments()*samplesPerSegment;
        if (count==cachedCount && steps==cachedSteps) return;
        cachedCount=count;
        cachedSteps=steps;
        cumulative=new float[steps+1];
        Vec3 cur=scratchA, prev=scratchB;
        sample(0f, prev);
        cumulative[0]=0f;
        float sum=0f;
        for (int k=1;k<=steps;k++) {
            sample((float)k/steps, cur);
            float dx=cur.x-prev.x, dy=cur.y-prev.y, dz=cur.z-prev.z;
            sum+=(float)Math.sqrt(dx*dx+dy*dy+dz*dz);
            cumulative[k]=sum;
            Vec3 t=cur; cur=prev; prev=t;
        }
    }

    public float length(){
        rebuild();
        return cumulative[cumulative.length-1];
    }

    /** Maps normalized arc length (0..1) to the spline parameter (0..1). */
    public float arcLengthParam(float s){
        rebuild();
        return paramAtDistance(Mathf.clamp(s,0f,1f)*cumulative[cumulative.length-1]);
    }

    /** Maps a world-space distance along the spline to its 0..1 parameter. */
    public float paramAtDistance(float distance){
        rebuild();
        int last=cumulative.length-1;
        float total=cumulative[last];
        if (total<=1e-8f) return 0f;
        float target=Mathf.clamp(distance,0f,total);
        int lo=0, hi=last;
        while (lo<hi-1) {
            int mid=(lo+hi)>>>1;
            if (cumulative[mid]<=target) lo=mid; else hi=mid;
        }
        float span=cumulative[hi]-cumulative[lo];
        float f=span>1e-8f?(target-cumulative[lo])/span:0f;
        return (lo+f)/last;
    }
}

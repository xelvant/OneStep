package onestep.math;

/** Half-line used for picking. All hit methods report distance along {@link #direction}. */
public final class Ray {
    public Vec3 origin, direction;
    /** Last intersection distance written by a hit method ({@code -1} on a miss). */
    public float hitT = -1f;

    public Ray(){ this(new Vec3(), new Vec3(0,0,1)); }
    public Ray(Vec3 o, Vec3 d){
        origin=new Vec3(o);
        float l=(float)Math.sqrt(d.x*d.x+d.y*d.y+d.z*d.z);
        direction = l<1e-8f ? new Vec3(0,0,1)
                : new Vec3(d.x/l, d.y/l, d.z/l);
    }

    public Vec3 at(float t){ return at(t, new Vec3()); }

    /** Allocation-free point along the ray. */
    public Vec3 at(float t, Vec3 out){
        out.set(origin.x+direction.x*t, origin.y+direction.y*t, origin.z+direction.z*t);
        return out;
    }

    public boolean hitAabb(Aabb b, float[] t){
        float tmin=0, tmax=Float.POSITIVE_INFINITY;
        float[] o={origin.x,origin.y,origin.z}, d={direction.x,direction.y,direction.z};
        float[] mn={b.minX,b.minY,b.minZ}, mx={b.maxX,b.maxY,b.maxZ};
        for (int i=0;i<3;i++){
            if (Math.abs(d[i])<Mathf.EPS){ if (o[i]<mn[i]||o[i]>mx[i]) return false; }
            else {
                float inv=1f/d[i];
                float t1=(mn[i]-o[i])*inv; float t2=(mx[i]-o[i])*inv;
                if (t1>t2){ float tmp=t1;t1=t2;t2=tmp; }
                tmin=Math.max(tmin,t1); tmax=Math.min(tmax,t2);
                if (tmin>tmax) return false;
            }
        }
        hitT=tmin;
        if (t!=null && t.length>0) t[0]=tmin;
        return true;
    }

    /** Real ray/sphere intersection, taking the nearest non-negative root. */
    public boolean hitSphere(Sphere s){ return hitSphere(s, null); }

    public boolean hitSphere(Sphere s, float[] outT){
        float ox=origin.x-s.center.x, oy=origin.y-s.center.y, oz=origin.z-s.center.z;
        float b=ox*direction.x+oy*direction.y+oz*direction.z;
        float c=ox*ox+oy*oy+oz*oz-s.radius*s.radius;
        float disc=b*b-c;
        if (disc<0f) { hitT=-1f; return false; }
        float root=(float)Math.sqrt(disc);
        float t=-b-root;
        if (t<0f) t=-b+root;
        if (t<0f) { hitT=-1f; return false; }
        hitT=t;
        if (outT!=null && outT.length>0) outT[0]=t;
        return true;
    }

    /** True when the ray reaches the plane in its forward direction. */
    public boolean hitPlane(Plane p){ return hitPlane(p, null); }

    public boolean hitPlane(Plane p, float[] outT){
        float denom=direction.dot(p.normal);
        if (Math.abs(denom)<Mathf.EPS) { hitT=-1f; return false; }
        float dist=origin.dot(p.normal)+p.d;
        float t=-dist/denom;
        if (t<-Mathf.EPS) { hitT=-1f; return false; }
        if (t<0f) t=0f;
        hitT=t;
        if (outT!=null && outT.length>0) outT[0]=t;
        return true;
    }

    /** Möller-Trumbore triangle test (double sided). Distance is written to {@link #hitT}. */
    public boolean hitTriangle(Vec3 a, Vec3 b, Vec3 c){ return hitTriangle(a, b, c, null); }

    /** Same test, returning the distance or {@code -1} on a miss. */
    public float hitTriangle(Vec3 a, Vec3 b, Vec3 c, boolean distanceOnly){
        return hitTriangle(a, b, c, null) ? hitT : -1f;
    }

    /** Named variant of the boolean-distance overload. */
    public float hitTriangleDistance(Vec3 a, Vec3 b, Vec3 c){
        return hitTriangle(a, b, c, true);
    }

    public boolean hitTriangle(Vec3 a, Vec3 b, Vec3 c, float[] outT){
        float e1x=b.x-a.x, e1y=b.y-a.y, e1z=b.z-a.z;
        float e2x=c.x-a.x, e2y=c.y-a.y, e2z=c.z-a.z;
        float px=direction.y*e2z-direction.z*e2y;
        float py=direction.z*e2x-direction.x*e2z;
        float pz=direction.x*e2y-direction.y*e2x;
        float det=e1x*px+e1y*py+e1z*pz;
        if (Math.abs(det)<1e-8f) { hitT=-1f; return false; }
        float inv=1f/det;
        float tx=origin.x-a.x, ty=origin.y-a.y, tz=origin.z-a.z;
        float u=(tx*px+ty*py+tz*pz)*inv;
        if (u<-1e-6f || u>1f+1e-6f) { hitT=-1f; return false; }
        float qx=ty*e1z-tz*e1y;
        float qy=tz*e1x-tx*e1z;
        float qz=tx*e1y-ty*e1x;
        float v=(direction.x*qx+direction.y*qy+direction.z*qz)*inv;
        if (v<-1e-6f || u+v>1f+1e-6f) { hitT=-1f; return false; }
        float t=(e2x*qx+e2y*qy+e2z*qz)*inv;
        if (t<Mathf.EPS) { hitT=-1f; return false; }
        hitT=t;
        if (outT!=null && outT.length>0) outT[0]=t;
        return true;
    }
}

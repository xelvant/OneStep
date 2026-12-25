package onestep.math;

import org.joml.Matrix4f;

/**
 * Six world-space clip planes in the engine convention: {@code normal.dot(p) + d >= 0}
 * means inside. Planes are reused so culling does not allocate.
 */
public final class Frustum {
    public final Plane left = new Plane();
    public final Plane rightPlane = new Plane();
    public final Plane top = new Plane();
    public final Plane bottom = new Plane();
    public final Plane nearPlane = new Plane();
    public final Plane farPlane = new Plane();

    public Frustum(){ }

    /** Extracts planes from a view-projection matrix with Vulkan 0..1 depth. */
    public Frustum(Mat4 viewProj){ set(viewProj); }

    /** Extracts planes from a JOML view-projection matrix with Vulkan 0..1 depth. */
    public Frustum(Matrix4f viewProj){ set(viewProj); }

    public Frustum set(Mat4 viewProj){ return set(viewProj, true); }

    public Frustum set(Matrix4f viewProj){ return set(viewProj, true); }

    /** @param zeroToOneDepth true for Vulkan (0..1), false for OpenGL (-1..1) depth. */
    public Frustum set(Mat4 vp, boolean zeroToOneDepth){
        float[] m=vp.m;
        // Gribb/Hartmann uses rows of the clip matrix; Mat4 is column-major.
        // r0=row3, r1=row2, r2=row1, r3=row0 of the column-major array.
        float r0x=m[3], r0y=m[7], r0z=m[11], r0w=m[15];
        float r1x=m[2], r1y=m[6], r1z=m[10], r1w=m[14];
        float r2x=m[1], r2y=m[5], r2z=m[9],  r2w=m[13];
        float r3x=m[0], r3y=m[4], r3z=m[8],  r3w=m[12];
        return extract(r0x,r0y,r0z,r0w, r1x,r1y,r1z,r1w,
                r2x,r2y,r2z,r2w, r3x,r3y,r3z,r3w, zeroToOneDepth);
    }

    public Frustum set(Matrix4f vp, boolean zeroToOneDepth){
        return extract(vp.m03(),vp.m13(),vp.m23(),vp.m33(),
                vp.m02(),vp.m12(),vp.m22(),vp.m32(),
                vp.m01(),vp.m11(),vp.m21(),vp.m31(),
                vp.m00(),vp.m10(),vp.m20(),vp.m30(), zeroToOneDepth);
    }

    private Frustum extract(
            float r0x,float r0y,float r0z,float r0w,
            float r1x,float r1y,float r1z,float r1w,
            float r2x,float r2y,float r2z,float r2w,
            float r3x,float r3y,float r3z,float r3w,
            boolean zeroToOneDepth){
        setPlane(left,     r0x+r3x, r0y+r3y, r0z+r3z, r0w+r3w);
        setPlane(rightPlane,r0x-r3x, r0y-r3y, r0z-r3z, r0w-r3w);
        // The renderer's Vulkan projection flips Y, so +row1 is screen top.
        setPlane(top,      r0x+r2x, r0y+r2y, r0z+r2z, r0w+r2w);
        setPlane(bottom,   r0x-r2x, r0y-r2y, r0z-r2z, r0w-r2w);
        if (zeroToOneDepth) {
            setPlane(nearPlane, r1x,r1y,r1z,r1w);
            setPlane(farPlane,  r0x-r1x, r0y-r1y, r0z-r1z, r0w-r1w);
        } else {
            setPlane(nearPlane, r0x+r1x, r0y+r1y, r0z+r1z, r0w+r1w);
            setPlane(farPlane,  r0x-r1x, r0y-r1y, r0z-r1z, r0w-r1w);
        }
        return this;
    }

    private static void setPlane(Plane p,float a,float b,float c,float d){
        float len=(float)Math.sqrt(a*a+b*b+c*c);
        if (len>1e-8f) { a/=len; b/=len; c/=len; d/=len; }
        p.normal.set(a,b,c);
        p.d=d;
    }

    private static float distance(Plane p,float x,float y,float z){
        return p.normal.x*x+p.normal.y*y+p.normal.z*z+p.d;
    }

    public boolean contains(Vec3 p){ return contains(p.x,p.y,p.z); }

    public boolean contains(float x,float y,float z){
        return distance(left,x,y,z)>=0f && distance(rightPlane,x,y,z)>=0f
                && distance(top,x,y,z)>=0f && distance(bottom,x,y,z)>=0f
                && distance(nearPlane,x,y,z)>=0f && distance(farPlane,x,y,z)>=0f;
    }

    /** Conservative AABB test using the positive vertex of each plane. */
    public boolean contains(Aabb b){
        return aabbPlane(left,b) && aabbPlane(rightPlane,b) && aabbPlane(top,b)
                && aabbPlane(bottom,b) && aabbPlane(nearPlane,b) && aabbPlane(farPlane,b);
    }

    private static boolean aabbPlane(Plane p,Aabb b){
        float x=p.normal.x>=0f?b.maxX:b.minX;
        float y=p.normal.y>=0f?b.maxY:b.minY;
        float z=p.normal.z>=0f?b.maxZ:b.minZ;
        return distance(p,x,y,z)>=0f;
    }
}

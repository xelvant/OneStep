package onestep.math;

/** Unit quaternion. {@code toMat4()} columns are the rotated local X/Y/Z axes. */
public final class Quat {
    public float x,y,z,w;
    public Quat(){ this(0,0,0,1); }
    public Quat(float x,float y,float z,float w){ this.x=x;this.y=y;this.z=z;this.w=w; }
    public Quat(Quat o){ this(o.x,o.y,o.z,o.w); }

    public Quat set(float x,float y,float z,float w){ this.x=x;this.y=y;this.z=z;this.w=w; return this; }
    public Quat set(Quat o){ return set(o.x,o.y,o.z,o.w); }

    /**
     * Euler angles in radians. The convention is the inverse of {@link #toEuler()}:
     * yaw about Z, pitch about Y, roll about X, applied in that order.
     */
    public static Quat fromEuler(float pitch,float yaw,float roll){
        float cp=(float)Math.cos(pitch/2), sp=(float)Math.sin(pitch/2);
        float cy=(float)Math.cos(yaw/2), sy=(float)Math.sin(yaw/2);
        float cr=(float)Math.cos(roll/2), sr=(float)Math.sin(roll/2);
        return new Quat(
            cy*cp*sr - sy*sp*cr,
            cy*sp*cr + sy*cp*sr,
            sy*cp*cr - cy*sp*sr,
            cy*cp*cr + sy*sp*sr
        );
    }

    public static Quat fromAxis(Vec3 axis,float angle){
        float h=angle/2, s=(float)Math.sin(h);
        float l=(float)Math.sqrt(axis.x*axis.x+axis.y*axis.y+axis.z*axis.z);
        if (l<1e-8f) return new Quat();
        return new Quat(axis.x/l*s, axis.y/l*s, axis.z/l*s, (float)Math.cos(h));
    }

    /**
     * Rotation whose local +Z axis points along {@code forward} and local +Y is as
     * close as possible to {@code up} (Unity-style). Degenerate/parallel inputs fall
     * back to a stable orthogonal basis instead of producing NaNs.
     */
    public static Quat lookRotation(Vec3 forward, Vec3 up){
        return lookRotation(forward, up, new Quat());
    }

    public static Quat lookRotation(Vec3 forward, Vec3 up, Quat out){
        return lookRotation(forward.x, forward.y, forward.z, up, out);
    }

    /** Direction-and-up variant that writes into {@code out} without allocating. */
    public static Quat lookRotation(float fx,float fy,float fz, Vec3 up, Quat out){
        float fl=(float)Math.sqrt(fx*fx+fy*fy+fz*fz);
        if (fl<1e-8f) return out.set(0f,0f,0f,1f);
        fx/=fl; fy/=fl; fz/=fl;
        float ux=up==null?0f:up.x, uy=up==null?1f:up.y, uz=up==null?0f:up.z;
        float rx=uy*fz-uz*fy, ry=uz*fx-ux*fz, rz=ux*fy-uy*fx;
        float rl=(float)Math.sqrt(rx*rx+ry*ry+rz*rz);
        if (rl<1e-8f) {
            ux=0f; uy=Math.abs(fy)>0.99f?0f:1f; uz=Math.abs(fy)>0.99f?1f:0f;
            rx=uy*fz-uz*fy; ry=uz*fx-ux*fz; rz=ux*fy-uy*fx;
            rl=(float)Math.sqrt(rx*rx+ry*ry+rz*rz);
        }
        if (rl<1e-8f) return out.set(0f,0f,0f,1f);
        rx/=rl; ry/=rl; rz/=rl;
        // corrected up = forward x right
        float vx=fy*rz-fz*ry, vy=fz*rx-fx*rz, vz=fx*ry-fy*rx;
        // Basis columns: right=(rx,ry,rz), up=(vx,vy,vz), forward=(fx,fy,fz).
        float trace=rx+vy+fz;
        float qx,qy,qz,qw;
        if (trace>0f) {
            float s=(float)Math.sqrt(trace+1f)*2f;
            qw=0.25f*s;
            qx=(vz-fy)/s;
            qy=(fx-rz)/s;
            qz=(ry-vx)/s;
        } else if (rx>vy && rx>fz) {
            float s=(float)Math.sqrt(1f+rx-vy-fz)*2f;
            qw=(vz-fy)/s;
            qx=0.25f*s;
            qy=(vx+ry)/s;
            qz=(fx+rz)/s;
        } else if (vy>fz) {
            float s=(float)Math.sqrt(1f+vy-rx-fz)*2f;
            qw=(fx-rz)/s;
            qx=(vx+ry)/s;
            qy=0.25f*s;
            qz=(fy+vz)/s;
        } else {
            float s=(float)Math.sqrt(1f+fz-rx-vy)*2f;
            qw=(ry-vx)/s;
            qx=(fx+rz)/s;
            qy=(fy+vz)/s;
            qz=0.25f*s;
        }
        out.set(qx,qy,qz,qw);
        return out.normQ(out);
    }

    public Quat slerp(Quat o,float t){
        float dot=x*o.x+y*o.y+z*o.z+w*o.w;
        if (dot<0){ o=new Quat(-o.x,-o.y,-o.z,-o.w); dot=-dot; }
        if (dot>0.9995f){
            return new Quat(Mathf.lerp(x,o.x,t), Mathf.lerp(y,o.y,t), Mathf.lerp(z,o.z,t), Mathf.lerp(w,o.w,t)).normQ();
        }
        float th0=(float)Math.acos(Mathf.clamp(dot,-1f,1f));
        float th=t*th0;
        float sin=(float)Math.sin(th0);
        if (Math.abs(sin)<1e-8f) return new Quat(this);
        float s0=(float)Math.cos(th)-dot*(float)Math.sin(th)/sin;
        float s1=(float)Math.sin(th)/sin;
        return new Quat(s0*x+s1*o.x, s0*y+s1*o.y, s0*z+s1*o.z, s0*w+s1*o.w);
    }

    public Quat normQ(){ return normQ(new Quat()); }

    /** Normalizes into {@code out}; {@code out == this} is allowed and allocation-free. */
    public Quat normQ(Quat out){
        float l=(float)Math.sqrt(x*x+y*y+z*z+w*w);
        if (l<1e-8f) { out.x=0; out.y=0; out.z=0; out.w=1; return out; }
        out.x=x/l; out.y=y/l; out.z=z/l; out.w=w/l;
        return out;
    }

    public Vec3 toEuler(){
        float sinp=2*(w*y - z*x);
        float pitch = Math.abs(sinp)>=1 ? (float)Math.copySign(Math.PI/2, sinp) : (float)Math.asin(sinp);
        float yaw = (float)Math.atan2(2*(w*z + x*y), 1-2*(y*y+z*z));
        float roll = (float)Math.atan2(2*(w*x + y*z), 1-2*(x*x+y*y));
        return new Vec3(pitch,yaw,roll);
    }

    public Mat4 toMat4(){ return toMat4(new Mat4()); }

    /** Writes the rotation matrix into {@code out} without allocating. */
    public Mat4 toMat4(Mat4 out){
        float qx=x,qy=y,qz=z,qw=w;
        float len=(float)Math.sqrt(qx*qx+qy*qy+qz*qz+qw*qw);
        if (len>1e-8f) { qx/=len; qy/=len; qz/=len; qw/=len; }
        else { qx=0; qy=0; qz=0; qw=1; }
        float xx=qx*qx, yy=qy*qy, zz=qz*qz;
        float xy=qx*qy, xz=qx*qz, yz=qy*qz;
        float wx=qw*qx, wy=qw*qy, wz=qw*qz;
        float[] m=out.m;
        m[0]=1-2*(yy+zz); m[1]=2*(xy+wz);     m[2]=2*(xz-wy);     m[3]=0;
        m[4]=2*(xy-wz);     m[5]=1-2*(xx+zz); m[6]=2*(yz+wx);     m[7]=0;
        m[8]=2*(xz+wy);     m[9]=2*(yz-wx);   m[10]=1-2*(xx+yy);  m[11]=0;
        m[12]=0; m[13]=0; m[14]=0; m[15]=1;
        return out;
    }

    /** Rotates a vector into {@code out} without allocating. */
    public Vec3 rotate(Vec3 v, Vec3 out){
        float tx=2f*(y*v.z-z*v.y), ty=2f*(z*v.x-x*v.z), tz=2f*(x*v.y-y*v.x);
        out.x=v.x+w*tx+y*tz-z*ty;
        out.y=v.y+w*ty+z*tx-x*tz;
        out.z=v.z+w*tz+x*ty-y*tx;
        return out;
    }

    public Vec3 rotate(Vec3 v){ return rotate(v, new Vec3()); }

    public boolean equals(Object o){ if(!(o instanceof Quat))return false; Quat q=(Quat)o; return Float.compare(x,q.x)==0&&Float.compare(y,q.y)==0&&Float.compare(z,q.z)==0&&Float.compare(w,q.w)==0; }
    public String toString(){ return "Quat("+x+","+y+","+z+","+w+")"; }
}

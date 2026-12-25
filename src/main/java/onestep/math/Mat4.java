package onestep.math;

/**
 * Column-major 4x4 matrix. Multiplication follows the same convention as the engine's
 * renderer ({@code result = left * right}), where translation lives in m[12..14].
 */
public final class Mat4 {
    public final float[] m = new float[16];
    public Mat4(){ identity(); }
    public void identity(){ for (int i=0;i<16;i++) m[i]=(i%5==0)?1:0; }
    public Mat4(Mat4 o){ System.arraycopy(o.m, 0, m, 0, 16); }
    public Mat4 set(Mat4 o){ System.arraycopy(o.m, 0, m, 0, 16); return this; }
    public static Mat4 identityM(){ return new Mat4(); }
    public Mat4 mul(Mat4 o){ return mul(o, new Mat4()); }

    /** Computes {@code this * o} into {@code out}; {@code out} may alias either input. */
    public Mat4 mul(Mat4 o, Mat4 out){
        float[] a = m, b = o.m;
        if (out == this) a = m.clone();
        if (out == o) b = o.m.clone();
        float[] c = out.m;
        for (int col=0; col<4; col++) {
            for (int row=0; row<4; row++) {
                float s = 0f;
                for (int k=0;k<4;k++) s += a[k*4+row] * b[col*4+k];
                c[col*4+row] = s;
            }
        }
        return out;
    }

    public Mat4 translate(Vec3 v){ Mat4 t=new Mat4(); t.m[12]=v.x; t.m[13]=v.y; t.m[14]=v.z; return t.mul(this); }
    public Mat4 scale(Vec3 v){ Mat4 t=new Mat4(); t.m[0]=v.x; t.m[5]=v.y; t.m[10]=v.z; return t.mul(this); }
    public Mat4 rotateX(float a){ Mat4 t=new Mat4(); float c=(float)Math.cos(a),s=(float)Math.sin(a); t.m[5]=c; t.m[6]=s; t.m[9]=-s; t.m[10]=c; return t.mul(this); }
    public Mat4 rotateY(float a){ Mat4 t=new Mat4(); float c=(float)Math.cos(a),s=(float)Math.sin(a); t.m[0]=c; t.m[2]=-s; t.m[8]=s; t.m[10]=c; return t.mul(this); }
    public Mat4 rotateZ(float a){ Mat4 t=new Mat4(); float c=(float)Math.cos(a),s=(float)Math.sin(a); t.m[0]=c; t.m[1]=s; t.m[4]=-s; t.m[5]=c; return t.mul(this); }

    public static Mat4 perspective(float fov,float aspect,float near,float far){
        return perspective(fov, aspect, near, far, false, false);
    }

    /**
     * @param zeroToOne true for a Vulkan-style 0..1 depth range, false for OpenGL -1..1.
     * @param flipY true to invert projection Y (matches the renderer's Vulkan projection).
     */
    public static Mat4 perspective(float fov,float aspect,float near,float far,
                                   boolean zeroToOne,boolean flipY){
        return perspective(fov, aspect, near, far, zeroToOne, flipY, new Mat4());
    }

    public static Mat4 perspective(float fov,float aspect,float near,float far,
                                   boolean zeroToOne,boolean flipY,Mat4 out){
        float f = 1f/(float)Math.tan(fov*0.5f);
        float a = Math.max(1e-6f, aspect);
        out.identity();
        out.m[0] = f/a;
        out.m[5] = flipY ? -f : f;
        out.m[11] = -1f;
        out.m[15] = 0f;
        if (zeroToOne) {
            out.m[10] = far/(near-far);
            out.m[14] = (far*near)/(near-far);
        } else {
            out.m[10] = (far+near)/(near-far);
            out.m[14] = (2f*far*near)/(near-far);
        }
        return out;
    }

    public static Mat4 ortho(float l,float r,float b,float t,float n,float f){
        return ortho(l, r, b, t, n, f, false, false);
    }

    public static Mat4 ortho(float l,float r,float b,float t,float n,float f,
                             boolean zeroToOne,boolean flipY){
        return ortho(l, r, b, t, n, f, zeroToOne, flipY, new Mat4());
    }

    public static Mat4 ortho(float l,float r,float b,float t,float n,float f,
                             boolean zeroToOne,boolean flipY,Mat4 out){
        out.identity();
        out.m[0] = 2f/(r-l);
        out.m[5] = flipY ? -2f/(t-b) : 2f/(t-b);
        out.m[12] = -(r+l)/(r-l);
        out.m[13] = -(t+b)/(t-b);
        if (zeroToOne) {
            out.m[10] = 1f/(n-f);
            out.m[14] = n/(n-f);
        } else {
            out.m[10] = -2f/(f-n);
            out.m[14] = -(f+n)/(f-n);
        }
        return out;
    }

    public static Mat4 lookAt(Vec3 eye, Vec3 center, Vec3 up){
        return lookAt(eye, center, up, new Mat4());
    }

    /** View matrix without allocating. Forward is {@code center - eye}. */
    public static Mat4 lookAt(Vec3 eye, Vec3 center, Vec3 up, Mat4 out){
        float fx = center.x-eye.x, fy = center.y-eye.y, fz = center.z-eye.z;
        float fl = (float)Math.sqrt(fx*fx+fy*fy+fz*fz);
        if (fl < 1e-8f) { out.identity(); return out; }
        fx/=fl; fy/=fl; fz/=fl;
        float sx = fy*up.z-fz*up.y, sy = fz*up.x-fx*up.z, sz = fx*up.y-fy*up.x;
        float sl = (float)Math.sqrt(sx*sx+sy*sy+sz*sz);
        if (sl < 1e-8f) { out.identity(); return out; }
        sx/=sl; sy/=sl; sz/=sl;
        float ux = sy*fz-sz*fy, uy = sz*fx-sx*fz, uz = sx*fy-sy*fx;
        out.m[0]=sx; out.m[4]=sy; out.m[8]=sz;  out.m[12]=-(sx*eye.x+sy*eye.y+sz*eye.z);
        out.m[1]=ux; out.m[5]=uy; out.m[9]=uz;  out.m[13]=-(ux*eye.x+uy*eye.y+uz*eye.z);
        out.m[2]=-fx;out.m[6]=-fy;out.m[10]=-fz;out.m[14]=fx*eye.x+fy*eye.y+fz*eye.z;
        out.m[3]=0f; out.m[7]=0f; out.m[11]=0f; out.m[15]=1f;
        return out;
    }

    /**
     * General 4x4 inverse (cofactor expansion). Singular matrices keep the identity.
     * Works for view, projection and affine matrices alike.
     */
    public Mat4 invert(){ return invert(new Mat4()); }

    public Mat4 invert(Mat4 out){
        float[] a = m;
        float a00=a[0],a01=a[1],a02=a[2],a03=a[3];
        float a10=a[4],a11=a[5],a12=a[6],a13=a[7];
        float a20=a[8],a21=a[9],a22=a[10],a23=a[11];
        float a30=a[12],a31=a[13],a32=a[14],a33=a[15];
        float b00=a00*a11-a01*a10, b01=a00*a12-a02*a10, b02=a00*a13-a03*a10;
        float b03=a01*a12-a02*a11, b04=a01*a13-a03*a11, b05=a02*a13-a03*a12;
        float b06=a20*a31-a21*a30, b07=a20*a32-a22*a30, b08=a20*a33-a23*a30;
        float b09=a21*a32-a22*a31, b10=a21*a33-a23*a31, b11=a22*a33-a23*a32;
        float det = b00*b11-b01*b10+b02*b09+b03*b08-b04*b07+b05*b06;
        if (Math.abs(det) < 1e-20f) { out.identity(); return out; }
        det = 1f/det;
        float[] r = out.m;
        r[0]=(a11*b11-a12*b10+a13*b09)*det;
        r[1]=(a02*b10-a01*b11-a03*b09)*det;
        r[2]=(a31*b05-a32*b04+a33*b03)*det;
        r[3]=(a22*b04-a21*b05-a23*b03)*det;
        r[4]=(a12*b08-a10*b11-a13*b07)*det;
        r[5]=(a00*b11-a02*b08+a03*b07)*det;
        r[6]=(a32*b02-a30*b05-a33*b01)*det;
        r[7]=(a20*b05-a22*b02+a23*b01)*det;
        r[8]=(a10*b10-a11*b08+a13*b06)*det;
        r[9]=(a01*b08-a00*b10-a03*b06)*det;
        r[10]=(a30*b04-a31*b02+a33*b00)*det;
        r[11]=(a21*b02-a20*b04-a23*b00)*det;
        r[12]=(a11*b07-a10*b09-a12*b06)*det;
        r[13]=(a00*b09-a01*b07+a02*b06)*det;
        r[14]=(a31*b01-a30*b03-a32*b00)*det;
        r[15]=(a20*b03-a21*b01+a22*b00)*det;
        return out;
    }

    /** Writes translation * rotation * scale into {@code out} without temporary matrices. */
    public static Mat4 compose(Vec3 position, Quat rotation, Vec3 scale, Mat4 out){
        float qx=rotation.x,qy=rotation.y,qz=rotation.z,qw=rotation.w;
        float len=(float)Math.sqrt(qx*qx+qy*qy+qz*qz+qw*qw);
        if (len>1e-8f) { qx/=len; qy/=len; qz/=len; qw/=len; }
        else { qx=0; qy=0; qz=0; qw=1; }
        float xx=qx*qx, yy=qy*qy, zz=qz*qz;
        float xy=qx*qy, xz=qx*qz, yz=qy*qz;
        float wx=qw*qx, wy=qw*qy, wz=qw*qz;
        float sx=scale.x, sy=scale.y, sz=scale.z;
        out.m[0]=(1f-2f*(yy+zz))*sx; out.m[1]=2f*(xy+wz)*sx;     out.m[2]=2f*(xz-wy)*sx;     out.m[3]=0f;
        out.m[4]=2f*(xy-wz)*sy;     out.m[5]=(1f-2f*(xx+zz))*sy; out.m[6]=2f*(yz+wx)*sy;     out.m[7]=0f;
        out.m[8]=2f*(xz+wy)*sz;     out.m[9]=2f*(yz-wx)*sz;     out.m[10]=(1f-2f*(xx+yy))*sz;out.m[11]=0f;
        out.m[12]=position.x; out.m[13]=position.y; out.m[14]=position.z; out.m[15]=1f;
        return out;
    }

    public static Mat4 compose(Vec3 position, Quat rotation, Vec3 scale){
        return compose(position, rotation, scale, new Mat4());
    }

    /** Transforms a point (w = 1) into {@code out}. */
    public Vec3 transformPoint(Vec3 v, Vec3 out){
        float x=v.x,y=v.y,z=v.z;
        float w=m[3]*x+m[7]*y+m[11]*z+m[15];
        out.x=(m[0]*x+m[4]*y+m[8]*z+m[12])/w;
        out.y=(m[1]*x+m[5]*y+m[9]*z+m[13])/w;
        out.z=(m[2]*x+m[6]*y+m[10]*z+m[14])/w;
        return out;
    }

    public Vec3 transformPoint(Vec3 v){ return transformPoint(v, new Vec3()); }

    /** Transforms a direction (w = 0) into {@code out}. */
    public Vec3 transformDirection(Vec3 v, Vec3 out){
        float x=v.x,y=v.y,z=v.z;
        out.x=m[0]*x+m[4]*y+m[8]*z;
        out.y=m[1]*x+m[5]*y+m[9]*z;
        out.z=m[2]*x+m[6]*y+m[10]*z;
        return out;
    }

    public Mat4 transpose(){ Mat4 r=new Mat4(); for(int i=0;i<4;i++) for(int j=0;j<4;j++) r.m[j*4+i]=m[i*4+j]; return r; }
    public float[] toArray(){ return m.clone(); }
    public boolean equals(Object o){ if(!(o instanceof Mat4))return false; Mat4 m2=(Mat4)o; for(int i=0;i<16;i++) if (Float.compare(m[i],m2.m[i])!=0) return false; return true; }
    public String toString(){ StringBuilder sb=new StringBuilder("Mat4["); for(float v:m) sb.append(v).append(','); return sb.append(']').toString(); }
}

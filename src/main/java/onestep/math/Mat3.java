package onestep.math;

/** Column-major 3x3 affine transform used by Canvas and UI layout. */
public final class Mat3 {
    public final float[] m = new float[9];
    private static final Mat3 SCRATCH = new Mat3(false);

    public Mat3(){ identity(); }
    private Mat3(boolean unused){ }
    public Mat3(Mat3 o){ System.arraycopy(o.m, 0, m, 0, 9); }
    public Mat3(float m0,float m1,float m2,float m3,float m4,float m5,float m6,float m7,float m8){
        set(m0,m1,m2,m3,m4,m5,m6,m7,m8);
    }

    public Mat3 identity(){ m[0]=1;m[1]=0;m[2]=0; m[3]=0;m[4]=1;m[5]=0; m[6]=0;m[7]=0;m[8]=1; return this; }
    public Mat3 set(Mat3 o){ System.arraycopy(o.m,0,m,0,9); return this; }
    public Mat3 set(float m0,float m1,float m2,float m3,float m4,float m5,float m6,float m7,float m8){
        m[0]=m0;m[1]=m1;m[2]=m2; m[3]=m3;m[4]=m4;m[5]=m5; m[6]=m6;m[7]=m7;m[8]=m8; return this;
    }

    /** Returns this * o (column-vector convention). */
    public Mat3 mul(Mat3 o){ return mul(o, new Mat3()); }
    public Mat3 mul(Mat3 o, Mat3 out){
        float[] a=m,b=o.m,r=out.m;
        r[0]=a[0]*b[0]+a[3]*b[1]+a[6]*b[2]; r[1]=a[1]*b[0]+a[4]*b[1]+a[7]*b[2]; r[2]=a[2]*b[0]+a[5]*b[1]+a[8]*b[2];
        r[3]=a[0]*b[3]+a[3]*b[4]+a[6]*b[5]; r[4]=a[1]*b[3]+a[4]*b[4]+a[7]*b[5]; r[5]=a[2]*b[3]+a[5]*b[4]+a[8]*b[5];
        r[6]=a[0]*b[6]+a[3]*b[7]+a[6]*b[8]; r[7]=a[1]*b[6]+a[4]*b[7]+a[7]*b[8]; r[8]=a[2]*b[6]+a[5]*b[7]+a[8]*b[8];
        return out;
    }
    public Mat3 mulInto(Mat3 o){
        float[] a=m,b=o.m;
        float a0=a[0],a1=a[1],a2=a[2],a3=a[3],a4=a[4],a5=a[5],a6=a[6],a7=a[7],a8=a[8];
        a[0]=a0*b[0]+a3*b[1]+a6*b[2]; a[1]=a1*b[0]+a4*b[1]+a7*b[2]; a[2]=a2*b[0]+a5*b[1]+a8*b[2];
        a[3]=a0*b[3]+a3*b[4]+a6*b[5]; a[4]=a1*b[3]+a4*b[4]+a7*b[5]; a[5]=a2*b[3]+a5*b[4]+a8*b[5];
        a[6]=a0*b[6]+a3*b[7]+a6*b[8]; a[7]=a1*b[6]+a4*b[7]+a7*b[8]; a[8]=a2*b[6]+a5*b[7]+a8*b[8];
        return this;
    }

    public Vec3 mul(Vec3 v){
        return new Vec3(m[0]*v.x+m[3]*v.y+m[6]*v.z, m[1]*v.x+m[4]*v.y+m[7]*v.z, m[2]*v.x+m[5]*v.y+m[8]*v.z);
    }
    public void transform(float x, float y, float[] out){
        out[0]=m[0]*x+m[3]*y+m[6];
        out[1]=m[1]*x+m[4]*y+m[7];
    }
    public float x(float x,float y){ return m[0]*x+m[3]*y+m[6]; }
    public float y(float x,float y){ return m[1]*x+m[4]*y+m[7]; }

    public Mat3 transpose(){ return transpose(new Mat3()); }
    public Mat3 transpose(Mat3 out){
        out.m[0]=m[0];out.m[1]=m[3];out.m[2]=m[6];
        out.m[3]=m[1];out.m[4]=m[4];out.m[5]=m[7];
        out.m[6]=m[2];out.m[7]=m[5];out.m[8]=m[8];
        return out;
    }
    public Mat3 invert(){ return invert(new Mat3()); }
    public Mat3 invert(Mat3 out){
        float a=m[0],b=m[1],c=m[2],d=m[3],e=m[4],f=m[5],g=m[6],h=m[7],i=m[8];
        float A=e*i-f*h, B=-(d*i-f*g), C=d*h-e*g, D=-(b*i-c*h), E=a*i-c*g, F=-(a*h-b*g), G=b*f-c*e, H=-(a*f-c*d), I=a*e-b*d;
        float det=a*A+b*B+c*C;
        if (Math.abs(det)<1e-12f) return out.identity();
        float s=1f/det;
        return out.set(A*s,D*s,G*s, B*s,E*s,H*s, C*s,F*s,I*s);
    }

    public Mat3 translate(float x,float y){ m[6]+=m[0]*x+m[3]*y; m[7]+=m[1]*x+m[4]*y; return this; }
    public Mat3 scale(float sx,float sy){ m[0]*=sx;m[1]*=sx;m[2]*=sx; m[3]*=sy;m[4]*=sy;m[5]*=sy; return this; }
    public Mat3 rotate(float rad){
        float c=(float)Math.cos(rad),s=(float)Math.sin(rad);
        SCRATCH.set(c,s,0,-s,c,0,0,0,1);
        return mulInto(SCRATCH);
    }
    public Mat3 shear(float sx,float sy){
        SCRATCH.set(1,sy,0,sx,1,0,0,0,1);
        return mulInto(SCRATCH);
    }
    public float[] toArray(){ return m.clone(); }
    @Override public String toString(){ return "Mat3["+m[0]+","+m[1]+","+m[2]+","+m[3]+","+m[4]+","+m[5]+","+m[6]+","+m[7]+","+m[8]+"]"; }
}

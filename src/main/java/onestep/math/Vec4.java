package onestep.math;

public final class Vec4 {
    public float x,y,z,w;
    public Vec4(){ this(0,0,0,0); }
    public Vec4(float x,float y,float z,float w){ this.x=x;this.y=y;this.z=z;this.w=w; }
    public Vec4(Vec3 v,float w){ this(v.x,v.y,v.z,w); }
    public Vec4 set(float x,float y,float z,float w){ this.x=x;this.y=y;this.z=z;this.w=w; return this; }
    public Vec4 add(Vec4 o){ return new Vec4(x+o.x,y+o.y,z+o.z,w+o.w); }
    public Vec4 sub(Vec4 o){ return new Vec4(x-o.x,y-o.y,z-o.z,w-o.w); }
    public Vec4 mul(float s){ return new Vec4(x*s,y*s,z*s,w*s); }
    public Vec4 mul(Vec4 o){ return new Vec4(x*o.x,y*o.y,z*o.z,w*o.w); }
    public float dot(Vec4 o){ return x*o.x+y*o.y+z*o.z+w*o.w; }
    public float len(){ return (float)Math.sqrt(x*x+y*y+z*z+w*w); }
    public Vec4 norm(){ float l=len(); if(l==0) return new Vec4(); return new Vec4(x/l,y/l,z/l,w/l); }
    public Vec4 lerp(Vec4 o,float t){ return new Vec4(x+(o.x-x)*t,y+(o.y-y)*t,z+(o.z-z)*t,w+(o.w-w)*t); }
    public Vec3 xyz(){ return new Vec3(x,y,z); }
    public boolean equals(Object o){ if(!(o instanceof Vec4))return false; Vec4 v=(Vec4)o; return Float.compare(x,v.x)==0&&Float.compare(y,v.y)==0&&Float.compare(z,v.z)==0&&Float.compare(w,v.w)==0; }
    public int hashCode(){ return Float.hashCode(x)*31+Float.hashCode(y)*31+Float.hashCode(z)*31+Float.hashCode(w); }
    public String toString(){ return "Vec4("+x+","+y+","+z+","+w+")"; }
}
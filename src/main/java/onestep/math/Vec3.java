package onestep.math;

public final class Vec3 {
    public float x, y, z;
    public Vec3(){ this(0,0,0); }
    public Vec3(float x,float y,float z){ this.x=x;this.y=y;this.z=z; }
    public Vec3(Vec3 o){ this(o.x,o.y,o.z); }
    public Vec3 set(float x,float y,float z){ this.x=x;this.y=y;this.z=z; return this; }
    public Vec3 set(Vec3 o){ return set(o.x,o.y,o.z); }
    public Vec3 add(Vec3 o){ return new Vec3(x+o.x,y+o.y,z+o.z); }
    public Vec3 add(float s){ return new Vec3(x+s,y+s,z+s); }
    public void addInto(Vec3 o, Vec3 out){ out.x=x+o.x; out.y=y+o.y; out.z=z+o.z; }
    public void addInto(Vec3 out){ out.x+=x; out.y+=y; out.z+=z; }
    public Vec3 sub(Vec3 o){ return new Vec3(x-o.x,y-o.y,z-o.z); }
    public Vec3 mul(float s){ return new Vec3(x*s,y*s,z*s); }
    public Vec3 mul(Vec3 o){ return new Vec3(x*o.x,y*o.y,z*o.z); }
    public Vec3 div(float s){ return new Vec3(x/s,y/s,z/s); }
    public Vec3 div(Vec3 o){ return new Vec3(x/o.x,y/o.y,z/o.z); }
    public float dot(Vec3 o){ return x*o.x+y*o.y+z*o.z; }
    public Vec3 cross(Vec3 o){ return new Vec3(y*o.z-z*o.y, z*o.x-x*o.z, x*o.y-y*o.x); }
    public float len(){ return (float)Math.sqrt(x*x+y*y+z*z); }
    public float lenSq(){ return x*x+y*y+z*z; }
    public Vec3 norm(){ float l=len(); if(l==0) return new Vec3(); return new Vec3(x/l,y/l,z/l); }
    public float distance(Vec3 o){ return sub(o).len(); }
    public float distanceSq(Vec3 o){ return sub(o).lenSq(); }
    public Vec3 lerp(Vec3 o,float t){ return new Vec3(x+(o.x-x)*t, y+(o.y-y)*t, z+(o.z-z)*t); }
    public Vec3 abs(){ return new Vec3(Math.abs(x),Math.abs(y),Math.abs(z)); }
    public Vec3 min(Vec3 o){ return new Vec3(Math.min(x,o.x),Math.min(y,o.y),Math.min(z,o.z)); }
    public Vec3 max(Vec3 o){ return new Vec3(Math.max(x,o.x),Math.max(y,o.y),Math.max(z,o.z)); }
    public Vec3 floor(){ return new Vec3((float)Math.floor(x),(float)Math.floor(y),(float)Math.floor(z)); }
    public Vec3 ceil(){ return new Vec3((float)Math.ceil(x),(float)Math.ceil(y),(float)Math.ceil(z)); }
    public Vec3 round(){ return new Vec3(Math.round(x),Math.round(y),Math.round(z)); }
    public float angleTo(Vec3 o){ float d = (dot(o))/(len()*o.len()+Mathf.EPS); return (float)Math.acos(Mathf.clamp(d,-1,1)); }
    public Vec3 project(Vec3 onto){ float s=dot(onto)/onto.lenSq(); return onto.mul(s); }
    public Vec3 reflect(Vec3 n){ return sub(n.mul(2*dot(n))); }
    public Vec3 withX(float v){ return new Vec3(v,y,z); }
    public Vec3 withY(float v){ return new Vec3(x,v,z); }
    public Vec3 withZ(float v){ return new Vec3(x,y,v); }
    public Vec3 rotateX(float a){ float c=(float)Math.cos(a),s=(float)Math.sin(a); return new Vec3(x, y*c - z*s, y*s + z*c); }
    public Vec3 rotateY(float a){ float c=(float)Math.cos(a),s=(float)Math.sin(a); return new Vec3(x*c + z*s, y, -x*s + z*c); }
    public Vec3 rotateZ(float a){ float c=(float)Math.cos(a),s=(float)Math.sin(a); return new Vec3(x*c - y*s, x*s + y*c, z); }
    public float[] toArray(){ return new float[]{x,y,z}; }
    public boolean equals(Object o){ if(!(o instanceof Vec3))return false; Vec3 v=(Vec3)o; return Float.compare(x,v.x)==0 && Float.compare(y,v.y)==0 && Float.compare(z,v.z)==0; }
    public int hashCode(){ return Float.hashCode(x)*31+Float.hashCode(y)*31+Float.hashCode(z); }
    public String toString(){ return "Vec3("+x+","+y+","+z+")"; }
}
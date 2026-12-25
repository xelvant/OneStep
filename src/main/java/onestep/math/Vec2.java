package onestep.math;

public final class Vec2 {
    public float x, y;
    public Vec2(){ this(0,0); }
    public Vec2(float x,float y){ this.x=x;this.y=y; }
    public Vec2(Vec2 o){ this(o.x,o.y); }
    public Vec2 set(float x,float y){ this.x=x;this.y=y; return this; }
    public Vec2 set(Vec2 o){ return set(o.x,o.y); }
    public Vec2 add(Vec2 o){ return new Vec2(x+o.x,y+o.y); }
    public Vec2 sub(Vec2 o){ return new Vec2(x-o.x,y-o.y); }
    public Vec2 mul(float s){ return new Vec2(x*s,y*s); }
    public Vec2 mul(Vec2 o){ return new Vec2(x*o.x,y*o.y); }
    public Vec2 div(float s){ return new Vec2(x/s,y/s); }
    public float dot(Vec2 o){ return x*o.x+y*o.y; }
    public float cross(Vec2 o){ return x*o.y-y*o.x; }
    public float len(){ return (float)Math.sqrt(x*x+y*y); }
    public float lenSq(){ return x*x+y*y; }
    public Vec2 norm(){ float l=len(); if(l==0) return new Vec2(); return new Vec2(x/l,y/l); }
    public float distance(Vec2 o){ return sub(o).len(); }
    public Vec2 lerp(Vec2 o,float t){ return new Vec2(x+(o.x-x)*t, y+(o.y-y)*t); }
    public Vec2 rotate(float a){ float c=(float)Math.cos(a),s=(float)Math.sin(a); return new Vec2(x*c-y*s, x*s+y*c); }
    public Vec2 abs(){ return new Vec2(Math.abs(x),Math.abs(y)); }
    public Vec2 min(Vec2 o){ return new Vec2(Math.min(x,o.x),Math.min(y,o.y)); }
    public Vec2 max(Vec2 o){ return new Vec2(Math.max(x,o.x),Math.max(y,o.y)); }
    public Vec2 floor(){ return new Vec2((float)Math.floor(x),(float)Math.floor(y)); }
    public Vec2 ceil(){ return new Vec2((float)Math.ceil(x),(float)Math.ceil(y)); }
    public Vec2 round(){ return new Vec2(Math.round(x),Math.round(y)); }
    public Vec2 withX(float v){ return new Vec2(v,y); }
    public Vec2 withY(float v){ return new Vec2(x,v); }
    public void addInto(Vec2 o, Vec2 out){ out.x=x+o.x; out.y=y+o.y; }
    public void addInto(Vec2 out){ out.x+=x; out.y+=y; }
    public boolean equals(Object o){ if(!(o instanceof Vec2))return false; Vec2 v=(Vec2)o; return Float.compare(x,v.x)==0 && Float.compare(y,v.y)==0; }
    public int hashCode(){ return Float.hashCode(x)*31+Float.hashCode(y); }
    public String toString(){ return "Vec2("+x+","+y+")"; }
}
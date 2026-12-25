package onestep.math;

public final class Vec2i {
    public int x, y;
    public Vec2i(){ this(0,0); }
    public Vec2i(int x,int y){ this.x=x;this.y=y; }
    public Vec2i add(Vec2i o){ return new Vec2i(x+o.x,y+o.y); }
    public Vec2i sub(Vec2i o){ return new Vec2i(x-o.x,y-o.y); }
    public Vec2i mul(int s){ return new Vec2i(x*s,y*s); }
    public float len(){ return (float)Math.sqrt(x*x+y*y); }
    public boolean equals(Object o){ if(!(o instanceof Vec2i))return false; Vec2i v=(Vec2i)o; return x==v.x && y==v.y; }
    public int hashCode(){ return x*31+y; }
    public String toString(){ return "Vec2i("+x+","+y+")"; }
}
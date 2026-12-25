package onestep.math;

public final class Vec3i {
    public int x, y, z;
    public Vec3i(){ this(0,0,0); }
    public Vec3i(int x,int y,int z){ this.x=x;this.y=y;this.z=z; }
    public Vec3i(Vec3i o){ this(o.x,o.y,o.z); }
    public Vec3i set(int nx,int ny,int nz){ this.x=nx;this.y=ny;this.z=nz; return this; }
    public Vec3i set(Vec3i o){ return set(o.x,o.y,o.z); }
    public Vec3i add(Vec3i o){ return new Vec3i(x+o.x,y+o.y,z+o.z); }
    public Vec3i sub(Vec3i o){ return new Vec3i(x-o.x,y-o.y,z-o.z); }
    public Vec3i mul(int s){ return new Vec3i(x*s,y*s,z*s); }
    public float len(){ return (float)Math.sqrt(x*x+y*y+z*z); }
    public boolean equals(Object o){ if(!(o instanceof Vec3i))return false; Vec3i v=(Vec3i)o; return x==v.x&&y==v.y&&z==v.z; }
    public int hashCode(){ return x*31*31+y*31+z; }
    public String toString(){ return "Vec3i("+x+","+y+","+z+")"; }
}
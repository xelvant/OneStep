package onestep.math;

public final class Aabb {
    public float minX,minY,minZ,maxX,maxY,maxZ;
    public Aabb(){ this(0,0,0,0,0,0); }
    public Aabb(float minX,float minY,float minZ,float maxX,float maxY,float maxZ){ this.minX=minX;this.minY=minY;this.minZ=minZ;this.maxX=maxX;this.maxY=maxY;this.maxZ=maxZ; }
    public Aabb set(float minX,float minY,float minZ,float maxX,float maxY,float maxZ){
        this.minX=minX;this.minY=minY;this.minZ=minZ;this.maxX=maxX;this.maxY=maxY;this.maxZ=maxZ; return this;
    }
    public Aabb set(Aabb o){ return set(o.minX,o.minY,o.minZ,o.maxX,o.maxY,o.maxZ); }
    public static Aabb fromCenterSize(Vec3 c, Vec3 s){ return new Aabb(c.x-s.x/2,c.y-s.y/2,c.z-s.z/2,c.x+s.x/2,c.y+s.y/2,c.z+s.z/2); }
    public Vec3 center(){ return new Vec3((minX+maxX)/2,(minY+maxY)/2,(minZ+maxZ)/2); }
    public Vec3 size(){ return new Vec3(maxX-minX,maxY-minY,maxZ-minZ); }
    public boolean contains(Vec3 p){ return p.x>=minX&&p.x<=maxX && p.y>=minY&&p.y<=maxY && p.z>=minZ&&p.z<=maxZ; }
    public boolean intersects(Aabb o){ return minX<=o.maxX && maxX>=o.minX && minY<=o.maxY && maxY>=o.minY && minZ<=o.maxZ && maxZ>=o.minZ; }
    public Aabb expand(float e){ return new Aabb(minX-e,minY-e,minZ-e,maxX+e,maxY+e,maxZ+e); }
    public static Aabb merge(Aabb a,Aabb b){ return new Aabb(Math.min(a.minX,b.minX),Math.min(a.minY,b.minY),Math.min(a.minZ,b.minZ),Math.max(a.maxX,b.maxX),Math.max(a.maxY,b.maxY),Math.max(a.maxZ,b.maxZ)); }
    public Vec3 closestPoint(Vec3 p){ return new Vec3(Mathf.clamp(p.x,minX,maxX),Mathf.clamp(p.y,minY,maxY),Mathf.clamp(p.z,minZ,maxZ)); }
    public float overlap(Aabb o){ if(!intersects(o)) return 0; float x=Math.min(maxX,o.maxX)-Math.max(minX,o.minX); float y=Math.min(maxY,o.maxY)-Math.max(minY,o.minY); float z=Math.min(maxZ,o.maxZ)-Math.max(minZ,o.minZ); return x*y*z; }
    public boolean sweep(Vec3 motion, Aabb other){ return intersects(other); } // simplified
    public String toString(){ return "Aabb("+minX+","+minY+","+minZ+".."+maxX+","+maxY+","+maxZ+")"; }
}
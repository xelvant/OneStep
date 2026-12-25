package onestep.math;

import java.util.List;
import java.util.Collections;

public final class Random {
    private long seed;
    public Random(long seed){ this.seed=seed; }
    public static Random create(long seed){ return new Random(seed); }
    private long nextSeed(){ seed = (seed*1103515245L+12345L)&0x7fffffffL; return seed; }
    public float next(){ return (nextSeed() & 0x7fffffff) / (float)0x7fffffff; }
    public float range(float a,float b){ return a + (b-a)*next(); }
    public int intRange(int a,int b){ return a + (int)(next()*(b-a+1)); }
    public boolean chance(float p){ return next() < p; }
    public <T> T pick(List<T> list){ if(list.isEmpty()) return null; return list.get(intRange(0,list.size()-1)); }
    public void shuffle(List<?> list){ Collections.shuffle(list, new java.util.Random(seed)); }
    public Vec3 inUnitSphere(){ 
        // simple
        double u=next(), v=next();
        double th=2*Math.PI*u; double ph=Math.acos(2*v-1);
        float r=(float)Math.cbrt(next());
        return new Vec3(r*(float)(Math.sin(ph)*Math.cos(th)), r*(float)(Math.sin(ph)*Math.sin(th)), r*(float)Math.cos(ph));
    }
    public Vec2 inCircle(){ float a=next()*Mathf.TAU; float r=(float)Math.sqrt(next()); return new Vec2(r*(float)Math.cos(a), r*(float)Math.sin(a)); }
    public Vec3 onSphere(){ Vec3 v=inUnitSphere(); return v.norm(); }
    public float gaussian(float mean,float sd){ // box-muller
        double u1=next(), u2=next();
        double r=Math.sqrt(-2*Math.log(Math.max(u1,1e-9)));
        double theta=2*Math.PI*u2;
        return (float)(mean + sd*r*Math.cos(theta));
    }
    public static int hash(int x,int y,int z,long seed){ return (int)(x*73856093L ^ y*19349663L ^ z*83492791L ^ seed); }
    public <T> T weighted(java.util.Map<T,Float> map){ return map.isEmpty()?null:map.keySet().iterator().next(); }
}
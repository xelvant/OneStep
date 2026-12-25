package onestep.math;

public final class Noise {
    private static long seed = 0;
    public static void seed(long s){ seed=s; }
    private static float hash1(int x){ return (float)((x*1619* (seed+1) + 1013) % 1000) / 1000f; }
    public static float value(float x){ return value(x, seed); }
    public static float value(float x,long s){ return (float)(Math.sin(x*12.9898 + s)*43758.5453f)%1f; }
    public static float value(float x,float y){ return value(x,y,seed); }
    public static float value(float x,float y,long s){ return (float)(Math.sin(x*12.9898 + y*78.233 + s)*43758.5453f)%1f; }
    public static float value(float x,float y,float z){ return value(x,y,z,seed); }
    public static float value(float x,float y,float z,long s){ return (float)(Math.sin(x*12.9898 + y*78.233 + z*37.719 + s)*43758.5453f)%1f; }

    public static float perlin(float x){ return perlin(x,seed); }
    public static float perlin(float x,long s){ return value(x,s); }
    public static float perlin(float x,float y){ return perlin(x,y,seed); }
    public static float perlin(float x,float y,long s){ return value(x,y,s); }
    public static float perlin(float x,float y,float z){ return perlin(x,y,z,seed); }
    public static float perlin(float x,float y,float z,long s){ return value(x,y,z,s); }

    public static float simplex(float x){ return value(x*1.1f, seed); }
    public static float simplex(float x,float y){ return value(x,y,seed); }
    public static float simplex(float x,float y,float z){ return value(x,y,z,seed); }
    public static float worley(float x,float y){ return value(x,y,seed); }
    public static float worley(float x,float y,float z){ return value(x,y,z,seed); }
    public static float ridged(float x,float y){ return Math.abs(perlin(x,y)); }
    public static float ridged(float x,float y,float z){ return Math.abs(perlin(x,y,z)); }
    public static float fbm(float x,float y,int oct,float lac,float gain){ float a=0,amp=1,freq=1,sum=0; for(int i=0;i<oct;i++){ sum+=amp*perlin(x*freq,y*freq); amp*=gain; freq*=lac; } return sum; }
    public static float fbm(float x,float y,float z,int oct,float lac,float gain){ float sum=0,amp=1,freq=1; for(int i=0;i<oct;i++){ sum+=amp*perlin(x*freq,y*freq,z*freq); amp*=gain; freq*=lac; } return sum; }
    public static Vec2 curl2(float x,float y){ return new Vec2(perlin(x,y+1), -perlin(x+1,y)); }
    public static Vec3 curl3(float x,float y,float z){ return new Vec3(perlin(y,z), perlin(z,x), perlin(x,y)); }
    public static void domainWarp(){} 
    public static float fractal(){ return 0; }
}
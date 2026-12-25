package onestep.math;

public final class Hash {
    public static int int2(int x,int y){ return (x*73856093) ^ (y*19349663); }
    public static float float3(int x,int y,int z){ return (Hash.int2(Hash.int2(x,y),z) & 0x7fffffff) / (float)0x7fffffff; }
}
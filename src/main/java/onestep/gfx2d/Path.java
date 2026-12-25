package onestep.gfx2d;

import onestep.math.Vec2;

import java.util.Arrays;

/** CPU path. Curves are flattened at submission time; no GPU geometry is generated. */
public final class Path {
    private static final int MOVE=0, LINE=1, QUAD=2, CUBIC=3, ARC=4;
    private int typeCount;
    private int[] types = new int[64];
    private float[] values = new float[64 * 8];
    private int valueCount;
    private float startX, startY, penX, penY;
    private boolean closed;

    private float[] flat = new float[512];
    private int flatCount;

    private Path(){ }

    public static Path create(){ return new Path(); }

    /** Clears this path so it can be reused without allocation. */
    public Path reset(){
        typeCount=0; valueCount=0; flatCount=0; closed=false;
        startX=penX=0f; startY=penY=0f;
        return this;
    }

    public Path moveTo(float x, float y){ ensure(1,2); types[typeCount++]=MOVE; put2(x,y); startX=penX=x; startY=penY=y; return this; }
    public Path lineTo(float x, float y){ ensure(1,2); types[typeCount++]=LINE; put2(x,y); penX=x; penY=y; return this; }
    public Path quadTo(float cx, float cy, float x, float y){
        ensure(1,4); types[typeCount++]=QUAD; put4(cx,cy,x,y); penX=x; penY=y; return this;
    }
    public Path cubicTo(float c1x,float c1y,float c2x,float c2y,float x,float y){
        ensure(1,6); types[typeCount++]=CUBIC; put6(c1x,c1y,c2x,c2y,x,y); penX=x; penY=y; return this;
    }
    /** Simplified arc: quadratic through (x1,y1) toward (x,y). */
    public Path arcTo(float x1,float y1,float x,float y){
        ensure(1,4); types[typeCount++]=ARC; put4(x1,y1,x,y); penX=x; penY=y; return this;
    }
    public Path close(){ closed=true; return this; }
    public boolean isClosed(){ return closed; }

    /** Returns an internal reusable buffer; copy it if you need to retain the data. */
    public float[] flatten(float tolerance){
        flatCount=0;
        ensureFlat(2);
        if (typeCount==0) return flat;
        int vp=0;
        for (int i=0;i<typeCount;i++) {
            int t=types[i];
            if (t==MOVE) {
                ensureFlat(flatCount+2);
                flat[flatCount++]=values[vp]; flat[flatCount++]=values[vp+1]; vp+=2;
            } else if (t==LINE) {
                ensureFlat(flatCount+2);
                flat[flatCount++]=values[vp]; flat[flatCount++]=values[vp+1]; vp+=2;
            } else if (t==QUAD || t==ARC) {
                float x0=flatCount>=2?flat[flatCount-2]:penX, y0=flatCount>=2?flat[flatCount-1]:penY;
                float cx=values[vp],cy=values[vp+1],x=values[vp+2],y=values[vp+3]; vp+=4;
                int steps=Math.max(4, Math.min(48, (int)(12*(1+Math.abs(cx-x)*0.02f+Math.abs(cy-y)*0.02f))));
                ensureFlat(flatCount+steps*2);
                for (int s=1;s<=steps;s++) {
                    float u=s/(float)steps, v=1f-u;
                    flat[flatCount++]=v*v*x0+2f*v*u*cx+u*u*x;
                    flat[flatCount++]=v*v*y0+2f*v*u*cy+u*u*y;
                }
            } else if (t==CUBIC) {
                float x0=flatCount>=2?flat[flatCount-2]:penX, y0=flatCount>=2?flat[flatCount-1]:penY;
                float c1x=values[vp],c1y=values[vp+1],c2x=values[vp+2],c2y=values[vp+3];
                float x=values[vp+4],y=values[vp+5]; vp+=6;
                int steps=Math.max(6, Math.min(64, (int)(18*(1+Math.abs(x-x0)*0.01f+Math.abs(y-y0)*0.01f))));
                ensureFlat(flatCount+steps*2);
                for (int s=1;s<=steps;s++) {
                    float u=s/(float)steps,v=1f-u;
                    float w0=v*v*v,w1=3f*v*v*u,w2=3f*v*u*u,w3=u*u*u;
                    flat[flatCount++]=w0*x0+w1*c1x+w2*c2x+w3*x;
                    flat[flatCount++]=w0*y0+w1*c1y+w2*c2y+w3*y;
                }
            }
        }
        if (closed && flatCount>=2) {
            ensureFlat(flatCount+2);
            flat[flatCount++]=startX; flat[flatCount++]=startY;
        }
        return flat;
    }

    public int flattenedCount(){ return flatCount/2; }
    public float flattenedX(int i){ return flat[i*2]; }
    public float flattenedY(int i){ return flat[i*2+1]; }

    public Vec2 boundsMin(){
        float minX=Float.POSITIVE_INFINITY,minY=Float.POSITIVE_INFINITY;
        for (int i=0;i<flatCount;i+=2){ minX=Math.min(minX,flat[i]); minY=Math.min(minY,flat[i+1]); }
        return new Vec2(Float.isInfinite(minX)?0:minX,Float.isInfinite(minY)?0:minY);
    }
    public Vec2 boundsMax(){
        float maxX=Float.NEGATIVE_INFINITY,maxY=Float.NEGATIVE_INFINITY;
        for (int i=0;i<flatCount;i+=2){ maxX=Math.max(maxX,flat[i]); maxY=Math.max(maxY,flat[i+1]); }
        return new Vec2(Float.isInfinite(maxX)?0:maxX,Float.isInfinite(maxY)?0:maxY);
    }

    private void put2(float a,float b){
        values[valueCount]=a; values[valueCount+1]=b; valueCount+=2;
    }
    private void put4(float a,float b,float c,float d){
        values[valueCount]=a; values[valueCount+1]=b; values[valueCount+2]=c; values[valueCount+3]=d; valueCount+=4;
    }
    private void put6(float a,float b,float c,float d,float e,float f){
        values[valueCount]=a; values[valueCount+1]=b; values[valueCount+2]=c;
        values[valueCount+3]=d; values[valueCount+4]=e; values[valueCount+5]=f; valueCount+=6;
    }
    private void ensure(int cmds, int vals){
        if (typeCount+cmds>types.length) types=Arrays.copyOf(types,types.length*2);
        if (valueCount+vals>values.length) values=Arrays.copyOf(values,values.length*2);
    }
    private void ensureFlat(int needed){
        if (needed<=flat.length) return;
        int cap=Math.max(flat.length*2,needed*2);
        flat=Arrays.copyOf(flat,cap);
    }
}

package onestep.internal.gfx2d;

import onestep.gfx2d.BlendMode;
import onestep.math.Vec3;

import java.util.Arrays;

/** Reusable SoA queue for world-space sprites drawn in the HDR SpritePass. */
public final class SpriteQueue {
    /** Internal billboard mode for a quad supplied as four explicit world-space corners. */
    public static final int EXPLICIT_CORNERS = 5;

    private static final BlendMode[] BLEND_MODES = BlendMode.values();
    private int count;
    private Object[] source = new Object[256];
    private Object[] custom = new Object[256];
    private float[] uv = new float[256 * 4];
    private float[] tr = new float[256 * 10]; // x,y,z,w,h,rot,scaleX,scaleY,pivotX,pivotY
    private int[] color = new int[256];
    private int[] billboard = new int[256];
    private float[] axis = new float[256 * 3];
    /** xyz for corners 0..3: top-left, top-right, bottom-left, bottom-right. */
    private float[] corners = new float[256 * 12];
    private int[] sortLayer = new int[256];
    private float[] sortOffset = new float[256];
    private int[] blend = new int[256];
    private float[] fx = new float[256 * 4]; // cutout, outline, dissolve, hitFlash
    private boolean[] flags = new boolean[256 * 4]; // flipX,flipY,pixelSnap,sdf

    private int[] order = new int[256];

    public void clear(){ count=0; }
    public int size(){ return count; }

    public void add(Object source, float u0,float v0,float u1,float v1,
                    float x,float y,float z,float w,float h,float rot,
                    float sx,float sy,float px,float py,int color,
                    int billboard,float ax,float ay,float az,
                    int sortLayer,float sortOffset,BlendMode blend,
                    float cutout,float outline,float dissolve,float hitFlash,
                    boolean flipX,boolean flipY,boolean pixelSnap,boolean sdf) {
        add(source,u0,v0,u1,v1,x,y,z,w,h,rot,sx,sy,px,py,color,
                billboard,ax,ay,az,sortLayer,sortOffset,blend,cutout,outline,
                dissolve,hitFlash,flipX,flipY,pixelSnap,sdf,null);
    }

    /** Records a sprite together with the custom CanvasShader active at submit time. */
    public void add(Object source, float u0,float v0,float u1,float v1,
                    float x,float y,float z,float w,float h,float rot,
                    float sx,float sy,float px,float py,int color,
                    int billboard,float ax,float ay,float az,
                    int sortLayer,float sortOffset,BlendMode blend,
                    float cutout,float outline,float dissolve,float hitFlash,
                    boolean flipX,boolean flipY,boolean pixelSnap,boolean sdf,
                    Object customShader) {
        grow();
        int n=count++;
        this.source[n]=source;
        this.custom[n]=customShader;
        int ui=n*4; uv[ui]=u0;uv[ui+1]=v0;uv[ui+2]=u1;uv[ui+3]=v1;
        int ti=n*10;
        tr[ti]=x;tr[ti+1]=y;tr[ti+2]=z;tr[ti+3]=w;tr[ti+4]=h;tr[ti+5]=rot;
        tr[ti+6]=sx;tr[ti+7]=sy;tr[ti+8]=px;tr[ti+9]=py;
        this.color[n]=color;
        this.billboard[n]=billboard;
        int ai=n*3; axis[ai]=ax;axis[ai+1]=ay;axis[ai+2]=az;
        this.sortLayer[n]=sortLayer; this.sortOffset[n]=sortOffset;
        this.blend[n]=(blend==null?BlendMode.ALPHA:blend).ordinal();
        int fi=n*4; fx[fi]=cutout;fx[fi+1]=outline;fx[fi+2]=dissolve;fx[fi+3]=hitFlash;
        int o=n*4; flags[o]=flipX;flags[o+1]=flipY;flags[o+2]=pixelSnap;flags[o+3]=sdf;
    }

    /**
     * Records a textured quad whose four corners are already in world space. Used for
     * images stuck to mesh faces; the caller supplies top-left, top-right, bottom-left
     * and bottom-right in that order so the image keeps its normal Canvas orientation.
     */
    public void addFace(Object source, float u0,float v0,float u1,float v1,
                        Vec3 topLeft, Vec3 topRight, Vec3 bottomLeft, Vec3 bottomRight,
                        int color, int sortLayer, float sortOffset, BlendMode blend,
                        Object customShader) {
        grow();
        int n=count++;
        this.source[n]=source;
        this.custom[n]=customShader;
        int ui=n*4; uv[ui]=u0;uv[ui+1]=v0;uv[ui+2]=u1;uv[ui+3]=v1;
        this.color[n]=color;
        this.billboard[n]=EXPLICIT_CORNERS;
        int ci=n*12;
        corners[ci]  =topLeft.x;     corners[ci+1]=topLeft.y;     corners[ci+2]=topLeft.z;
        corners[ci+3]=topRight.x;    corners[ci+4]=topRight.y;    corners[ci+5]=topRight.z;
        corners[ci+6]=bottomLeft.x;  corners[ci+7]=bottomLeft.y;  corners[ci+8]=bottomLeft.z;
        corners[ci+9]=bottomRight.x; corners[ci+10]=bottomRight.y; corners[ci+11]=bottomRight.z;
        this.sortLayer[n]=sortLayer; this.sortOffset[n]=sortOffset;
        this.blend[n]=(blend==null?BlendMode.ALPHA:blend).ordinal();
        int fi=n*4; fx[fi]=0f;fx[fi+1]=0f;fx[fi+2]=0f;fx[fi+3]=0f;
        int o=n*4; flags[o]=false;flags[o+1]=false;flags[o+2]=false;flags[o+3]=false;
    }

    /** Stable sort by sort layer then depth offset; used by flush(). */
    public int[] sorted(){
        for (int i=0;i<count;i++) order[i]=i;
        for (int i=1;i<count;i++){
            int v=order[i], j=i-1;
            while (j>=0 && greater(order[j],v)){ order[j+1]=order[j]; j--; }
            order[j+1]=v;
        }
        return order;
    }
    private boolean greater(int a,int b){
        return sortLayer[a]>sortLayer[b] || (sortLayer[a]==sortLayer[b] && sortOffset[a]>sortOffset[b]);
    }

    public Object source(int i){ return source[i]; }
    /** Custom CanvasShader attached to this sprite, or null for built-in shading. */
    public Object customShader(int i){ return custom[i]; }
    public float u0(int i){ return uv[i*4]; }
    public float v0(int i){ return uv[i*4+1]; }
    public float u1(int i){ return uv[i*4+2]; }
    public float v1(int i){ return uv[i*4+3]; }
    public float x(int i){ return tr[i*10]; }
    public float y(int i){ return tr[i*10+1]; }
    public float z(int i){ return tr[i*10+2]; }
    public float w(int i){ return tr[i*10+3]; }
    public float h(int i){ return tr[i*10+4]; }
    public float rot(int i){ return tr[i*10+5]; }
    public float sx(int i){ return tr[i*10+6]; }
    public float sy(int i){ return tr[i*10+7]; }
    public float px(int i){ return tr[i*10+8]; }
    public float py(int i){ return tr[i*10+9]; }
    public int color(int i){ return color[i]; }
    public int billboard(int i){ return billboard[i]; }
    public float axisX(int i){ return axis[i*3]; }
    public float axisY(int i){ return axis[i*3+1]; }
    public float axisZ(int i){ return axis[i*3+2]; }
    /** Copies the four explicit world-space corners (TL, TR, BL, BR) into {@code out}. */
    public void corners(int i, float[] out){
        int ci=i*12;
        for (int c=0;c<12;c++) out[c]=corners[ci+c];
    }
    public int layer(int i){ return sortLayer[i]; }
    public float sortOffset(int i){ return sortOffset[i]; }
    public BlendMode blend(int i){ return BLEND_MODES[blend[i]]; }
    public float cutout(int i){ return fx[i*4]; }
    public float outline(int i){ return fx[i*4+1]; }
    public float dissolve(int i){ return fx[i*4+2]; }
    public float hitFlash(int i){ return fx[i*4+3]; }
    public boolean flipX(int i){ return flags[i*4]; }
    public boolean flipY(int i){ return flags[i*4+1]; }
    public boolean pixelSnap(int i){ return flags[i*4+2]; }
    public boolean sdf(int i){ return flags[i*4+3]; }

    private void grow(){
        if (count<source.length) return;
        int cap=source.length*2;
        source=Arrays.copyOf(source,cap); custom=Arrays.copyOf(custom,cap);
        uv=Arrays.copyOf(uv,cap*4); tr=Arrays.copyOf(tr,cap*10);
        color=Arrays.copyOf(color,cap); billboard=Arrays.copyOf(billboard,cap);
        axis=Arrays.copyOf(axis,cap*3); corners=Arrays.copyOf(corners,cap*12);
        sortLayer=Arrays.copyOf(sortLayer,cap);
        sortOffset=Arrays.copyOf(sortOffset,cap); blend=Arrays.copyOf(blend,cap);
        fx=Arrays.copyOf(fx,cap*4); flags=Arrays.copyOf(flags,cap*4); order=Arrays.copyOf(order,cap);
    }
}

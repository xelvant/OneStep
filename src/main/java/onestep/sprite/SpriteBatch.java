package onestep.sprite;

import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.gfx2d.BlendMode;
import onestep.gfx2d.CanvasShader;
import onestep.internal.gfx2d.SpriteQueue;
import onestep.math.Color;
import onestep.math.Vec3;

/** Immediate queue in front of the HDR SpritePass. One batch per frame. */
public final class SpriteBatch {
    private static final SpriteQueue QUEUE = new SpriteQueue();
    private static Object camera;
    private static Object material;
    private static Object shader;
    private static CanvasShader shaderView;
    private static BlendMode blend=BlendMode.ALPHA;
    private static String sort="LAYER";
    private static int layer;
    private static boolean active;

    private SpriteBatch(){ }

    public static void begin(Object camera, Object material){
        SpriteBatch.camera=camera;
        SpriteBatch.material=material;
        active=true;
    }
    public static void draw(TextureRegion region,float x,float y,float z,float w,float h,Color color){
        draw(region,x,y,z,w,h,0f,color);
    }
    public static void draw(TextureRegion region,float x,float y,float z,float w,float h,float rot,Color color){
        if (region==null) return;
        add(region,x,y,z,w,h,rot,color,BillboardMode.NONE);
    }
    public static void drawRotated(TextureRegion region,float x,float y,float z,float w,float h,
                                   float rot,float px,float py,Color color){
        if (region==null) return;
        addP(region,x,y,z,w,h,rot,px,py,color,BillboardMode.NONE,0,1,0);
    }
    public static void drawBillboard(TextureRegion region,float x,float y,float z,float w,float h,Color color){
        drawBillboard(region,x,y,z,w,h,BillboardMode.FULL,0,1,0,color);
    }
    public static void drawBillboard(TextureRegion region,float x,float y,float z,float w,float h,
                                     BillboardMode mode,float ax,float ay,float az,Color color){
        if (region==null) return;
        addP(region,x,y,z,w,h,0f,0.5f,0.5f,color,mode==null?BillboardMode.FULL:mode,ax,ay,az);
    }

    /**
     * Draws a sprite onto an explicit world-space quad. Supply the four corners as
     * top-left, top-right, bottom-left and bottom-right when looking at the face from
     * outside; the image is mapped to the quad and depth-tested against solid geometry.
     */
    public static void drawFace(TextureRegion region, Vec3 topLeft, Vec3 topRight,
                                Vec3 bottomLeft, Vec3 bottomRight, Color color){
        if (region==null || topLeft==null || topRight==null || bottomLeft==null || bottomRight==null) return;
        Color c=color==null?Color.WHITE:color;
        int packed=rgba(c.r,c.g,c.b,c.a);
        QUEUE.addFace(region,region.u0,region.v0,region.u1,region.v1,
                topLeft,topRight,bottomLeft,bottomRight,packed,layer,0f,blend,shaderView);
    }

    /** Convenience overload that uses the whole texture for the face image. */
    public static void drawFace(Texture texture, Vec3 topLeft, Vec3 topRight,
                                Vec3 bottomLeft, Vec3 bottomRight, Color color){
        if (texture==null) return;
        drawFace(new TextureRegion(texture),topLeft,topRight,bottomLeft,bottomRight,color);
    }

    public static void draw(Texture texture,float x,float y,float z,float w,float h,Color color){
        if (texture!=null) draw(new TextureRegion(texture),x,y,z,w,h,color);
    }
    public static void end(){ active=false; }
    public static void setBlend(BlendMode mode){ blend=mode==null?BlendMode.ALPHA:mode; }
    public static void setSort(String mode){ sort=mode==null?"LAYER":mode; }
    /**
     * M5 shader hook. Accepts a {@link CanvasShader} or an {@code onestep.shader.Shader};
     * other objects are kept as opaque state and do not affect built-in rendering.
     */
    public static void setShader(Object shader){
        SpriteBatch.shader=shader;
        SpriteBatch.shaderView=CanvasShader.wrap(shader);
    }
    /** The exact object passed to {@link #setShader(Object)}; {@code null} when cleared. */
    public static Object shader(){ return shader; }
    /** Normalized Vulkan-free shader handle used by {@link SpritePass}; may be null. */
    public static CanvasShader shaderView(){ return shaderView; }
    /** Submission happens in the HDR SpritePass hook; this only compacts CPU state. */
    public static void flush(){ }
    public static String stats(){ return "sprites="+QUEUE.size()+" sort="+sort+" blend="+blend; }
    /** Opaque queue token for {@link Sprite#submit(Object)}; internal type stays hidden. */
    public static Object queue(){ return QUEUE; }
    public static Object camera(){ return camera; }
    public static Object material(){ return material; }
    public static boolean active(){ return active; }

    private static void add(TextureRegion r,float x,float y,float z,float w,float h,float rot,
                            Color color,BillboardMode mode){
        addP(r,x,y,z,w,h,rot,0.5f,0.5f,color,mode,0,1,0);
    }
    private static void addP(TextureRegion r,float x,float y,float z,float w,float h,float rot,
                             float px,float py,Color color,BillboardMode mode,
                             float ax,float ay,float az){
        Color c=color==null?Color.WHITE:color;
        int packed=rgba(c.r,c.g,c.b,c.a);
        QUEUE.add(r,r.u0,r.v0,r.u1,r.v1,x,y,z,w,h,rot,1f,1f,px,py,packed,
                mode.ordinal(),ax,ay,az,layer,0f,blend,0,0,0,0,
                r.flipX,r.flipY,false,false,shaderView);
    }
    private static int rgba(float r,float g,float b,float a){
        return (b4(r)<<24)|(b4(g)<<16)|(b4(b)<<8)|b4(a);
    }
    private static int b4(float v){ return Math.max(0,Math.min(255,Math.round(v*255f))); }
}

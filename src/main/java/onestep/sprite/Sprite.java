package onestep.sprite;

import onestep.assets.SpriteSheet;
import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.gfx2d.BlendMode;
import onestep.gfx2d.Canvas;
import onestep.internal.gfx2d.SpriteQueue;
import onestep.math.Color;
import onestep.math.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Textured quad/billboard with CPU-side state, animation hooks and batched submission. */
public final class Sprite {
    private Object source;
    private float x,y,z=0f,w=1f,h=1f;
    private float pivotX=0.5f,pivotY=0.5f,rotation,scale=1f,scaleX=1f,scaleY=1f;
    private final Color tint=new Color(1,1,1,1);
    private boolean flipX,flipY,visible=true,depthTest=true,depthWrite;
    private BillboardMode billboardMode=BillboardMode.NONE;
    private final Vec3 fixedAxis=new Vec3(0,1,0);
    private int sortLayer;
    private float sortOffset;
    private BlendMode blend=BlendMode.ALPHA;
    private float cutout,outline,dissolve,hitFlash;
    private Color outlineColor, hitFlashColor;
    private float uvX,uvY,uvW=1f,uvH=1f;
    private int layer;
    private Object parent, tag, material, normalMap, emissive;
    private boolean lit,castShadows,receiveShadows,shadowBlob,pixelSnap;
    private float shadowSize=1f,parallax=1f,wobbleAmp,wobbleFreq;
    private final Map<String,SpriteAnimation> animations=new HashMap<>();
    private SpriteAnimation current;
    private AnimatedSprite animated;
    private float animationTime,speed=1f;
    private boolean finished;
    private Consumer<String> onFrame,onFinish;
    private int frameIndex;

    private Sprite(Object source){ this.source=source; }

    public static Sprite create(Texture texture){ return new Sprite(texture); }
    public static Sprite create(TextureRegion region){ return new Sprite(region); }
    public static Sprite create(SpriteSheet sheet,int frame){ return new Sprite(sheet==null?null:sheet.frame(frame)); }

    public Sprite position(float x,float y,float z){ this.x=x;this.y=y;this.z=z; return this; }
    public Sprite size(float w,float h){ this.w=w;this.h=h; return this; }
    public Sprite sizeInPixels(float w,float h,float pixelsPerUnit){
        float s=Math.max(0.0001f,pixelsPerUnit); return size(w/s,h/s);
    }
    public Sprite pivot(float px,float py){ pivotX=px;pivotY=py; return this; }
    public Sprite rotation(float rad){ rotation=rad; return this; }
    public Sprite scale(float s){ scale=s; return this; }
    public Sprite scale(float sx,float sy){ scaleX=sx;scaleY=sy; return this; }
    public Sprite tint(Color c){ if (c!=null){ tint.r=c.r;tint.g=c.g;tint.b=c.b;tint.a=c.a; } return this; }
    public Sprite color(Color c){ return tint(c); }
    public Sprite alpha(float a){ tint.a=Math.max(0f,Math.min(1f,a)); return this; }
    public Sprite flipX(boolean b){ flipX=b; return this; }
    public Sprite flipY(boolean b){ flipY=b; return this; }
    public Sprite uv(float x,float y,float w,float h){ uvX=x;uvY=y;uvW=w;uvH=h; return this; }
    public Sprite billboard(BillboardMode mode){ billboardMode=mode==null?BillboardMode.NONE:mode; return this; }
    public Sprite fixedAxis(float x,float y,float z){ fixedAxis.set(x,y,z); return this; }
    public Sprite lit(boolean b){ lit=b; return this; } // M4 hook, not applied by Canvas
    public Sprite shadows(boolean b){ castShadows=b; return this; }
    public Sprite receivesShadows(boolean b){ receiveShadows=b; return this; }
    public Sprite normalMap(Texture t){ normalMap=t; return this; }
    public Sprite emissive(Texture t){ emissive=t; return this; }
    public Sprite material(Object m){ material=m; return this; }
    public Sprite depthTest(boolean b){ depthTest=b; return this; }
    public Sprite depthWrite(boolean b){ depthWrite=b; return this; }
    public Sprite sortLayer(int l){ sortLayer=l; return this; }
    public Sprite sortOffset(float f){ sortOffset=f; return this; }
    public Sprite blend(BlendMode b){ blend=b; return this; }
    public Sprite cutout(float f){ cutout=f; return this; }
    public Sprite frame(int i){ frameIndex=Math.max(0,i); return this; }
    public Sprite animation(String name){
        current=animations.get(name);
        animationTime=0; finished=false;
        return this;
    }
    public Sprite addAnimation(SpriteAnimation a){ if (a!=null) animations.put(a.name,a); return this; }
    public Sprite play(String name){ return animation(name); }
    public Sprite playOnce(String name,Consumer<String> cb){ animation(name); onFinish=cb; return this; }
    public Sprite stop(){ current=null; return this; }
    public Sprite speed(float f){ speed=f; return this; }
    public Sprite onFrame(Consumer<String> cb){ onFrame=cb; return this; }
    public Sprite onFinish(Consumer<String> cb){ onFinish=cb; return this; }
    public Sprite visible(boolean b){ visible=b; return this; }
    public Sprite layer(int n){ layer=n; return this; }
    public Sprite parent(Object e){ parent=e; return this; }
    public Sprite tag(Object t){ tag=t; return this; }
    public Sprite outline(Color c,float width){
        if (c!=null){ outlineColor=c; outline=width; }
        return this;
    }
    public Sprite dissolve(float f){ dissolve=Math.max(0f,Math.min(1f,f)); return this; }
    public Sprite hitFlash(Color c,float duration){
        if (c!=null){ hitFlashColor=c; hitFlash=duration; }
        return this;
    }
    public Sprite wobble(float amp,float freq){ wobbleAmp=amp;wobbleFreq=freq; return this; }
    public Sprite squashStretch(float sx,float sy){ scaleX=sx;scaleY=sy; return this; }
    public Sprite shadowBlob(boolean on,float size){ shadowBlob=on;shadowSize=size; return this; }
    public Sprite pixelSnap(boolean b){ pixelSnap=b; return this; }
    public Sprite parallax(float f){ parallax=f; return this; }

    public void update(float dt){
        if (current==null) return;
        animationTime+=dt*speed;
        float dur=current.duration();
        int count=Math.max(1,current.to()-current.from()+1);
        int f=Math.min(count-1,(int)(animationTime*current.fps()));
        int frame=current.from()+f;
        if (frame!=frameIndex){ frameIndex=frame; if (onFrame!=null) onFrame.accept(current.event(frame)); }
        if (animationTime>=dur){
            if (current.loop()) animationTime%=dur;
            else if (!finished){ finished=true; if (onFinish!=null) onFinish.accept(current.name); }
        }
    }

    /** Draws with the 2D Canvas overlay; world billboarding is handled by SpritePass. */
    public void draw(Canvas c,float dx,float dy){
        if (!visible||c==null) return;
        TextureRegion region=region();
        if (region==null) return;
        c.pushState();
        c.setBlend(blend).setColor(tint).setAlpha(tint.a);
        c.translate(dx,dy).rotate(rotation).scale(scale*scaleX,scale*scaleY);
        c.drawImage(region,-w*pivotX,-h*pivotY,w,h);
        c.popState();
    }

    /** Submits into the HDR sprite queue. The queue token comes from {@link SpriteBatch#queue()}. */
    public void submit(Object queue){
        if (!visible||!(queue instanceof SpriteQueue q)) return;
        float u0=uvX,u1=uvX+uvW,v0=uvY,v1=uvY+uvH;
        q.add(source,u0,v0,u1,v1,x,y,z,w,h,rotation,scale*scaleX,scale*scaleY,pivotX,pivotY,
                pack(),billboardMode.ordinal(),fixedAxis.x,fixedAxis.y,fixedAxis.z,
                layer==0?sortLayer:layer,sortOffset,blend,cutout,outline,dissolve,hitFlash,
                flipX,flipY,pixelSnap,false,SpriteBatch.shaderView());
    }

    private TextureRegion region(){
        if (source instanceof TextureRegion r) return r;
        if (source instanceof Texture t) return new TextureRegion(t);
        return null;
    }

    private int pack(){
        float a=Math.max(0f,Math.min(1f,tint.a));
        if (blend==BlendMode.PREMULTIPLIED){
            return rgba(tint.r*a,tint.g*a,tint.b*a,a);
        }
        return rgba(tint.r,tint.g,tint.b,a);
    }
    private static int rgba(float r,float g,float b,float a){
        return (byte4(r)<<24)|(byte4(g)<<16)|(byte4(b)<<8)|byte4(a);
    }
    private static int byte4(float v){ return Math.max(0,Math.min(255,Math.round(v*255f))); }

    public boolean visible(){ return visible; }
    public float x(){ return x; }
    public float y(){ return y; }
    public float z(){ return z; }
    public float width(){ return w; }
    public float height(){ return h; }
    public int frame(){ return frameIndex; }
    public SpriteAnimation animation(){ return current; }
}

package onestep.gfx2d;

import onestep.assets.Font;
import onestep.assets.SpriteSheet;
import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.core.Input;
import onestep.internal.gfx2d.CanvasEngine;
import onestep.internal.gfx2d.CanvasQueue;
import onestep.internal.gfx2d.Canvas2DBatcher;
import onestep.internal.gfx2d.PathTessellator;
import onestep.assets.TextureOptions;
import onestep.internal.gpu.GpuImage;
import onestep.internal.gpu.TexturePage;
import onestep.math.Color;
import onestep.math.Mat3;
import onestep.math.Vec2;
import onestep.sprite.NineSlice;
import onestep.sprite.Sprite;

import java.util.ArrayList;
import java.util.List;

/**
 * Batched screen-space 2D drawing surface. Commands are recorded on the game thread and
 * submitted to {@link Canvas2DBatcher} by the render-thread hooks. All colors are sRGB;
 * the shaders convert them to linear before blending into the sRGB swapchain.
 */
public final class Canvas {
    public enum Align { LEFT, CENTER, RIGHT }
    public enum Baseline { TOP, MIDDLE, ALPHABETIC, BOTTOM }
    public enum Origin { TOP_LEFT, CENTER, BOTTOM_LEFT }
    public enum Filter { NEAREST, LINEAR }

    private static final int STACK_LIMIT = 32;
    private static final float[] FLAT_UV = {0,0, 1,0, 0,1, 1,1};

    private final CanvasQueue queue;
    private final RenderTexture target;
    private final Mat3 transform = new Mat3();
    private final Mat3 saved = new Mat3();
    private final float[] tp = new float[2];
    private final float[] qxy = new float[8];
    private final float[] quv = new float[8];
    private final int[] qcolor = new int[4];
    private final float[] params = new float[4];
    private final float[] geom = new float[4];
    private final Color paintScratch = new Color();
    private final float[] poly = new float[512];
    private final float[] polyXs = new float[256];
    private final float[] polyYs = new float[256];
    private final float[] triXs = new float[3];
    private final float[] triYs = new float[3];
    private final PathTessellator tessellator = new PathTessellator();
    private final Path scratchPath = Path.create();
    private static final java.util.regex.Pattern RICH_TAG =
            java.util.regex.Pattern.compile("<color:(#[0-9a-fA-F]{6})>|</color>");
    private final java.util.regex.Matcher richMatcher = RICH_TAG.matcher("");
    private static final TextureOptions ATLAS_OPTIONS = new TextureOptions();
    private final State[] states = new State[STACK_LIMIT];
    private int stateDepth;

    private float r=1f, g=1f, b=1f, a=1f;
    private Paint paint;
    private float alpha=1f;
    private BlendMode blend=BlendMode.ALPHA;
    private float strokeWidth=1f;
    private float[] dash;
    private float dashPhase;
    private Font font;
    private float fontSize=16f;
    private Align align=Align.LEFT;
    private Baseline baseline=Baseline.ALPHABETIC;
    private Origin origin=Origin.TOP_LEFT;
    private Filter filter=Filter.LINEAR;
    private boolean antialias=true, pixelPerfect;
    private int layer;
    private Object shader;
    private CanvasShader shaderView;
    private boolean clipEnabled;
    private float clipX0, clipY0, clipX1, clipY1, clipRadius;

    Canvas(CanvasQueue queue){ this(queue, null); }
    Canvas(CanvasQueue queue, RenderTexture target){ this.queue=queue; this.target=target; }

    /** Logical drawing size; the screen canvas is automatically scaled to the window. */
    public int width(){ return target==null?CanvasEngine.width():target.width(); }
    public int height(){ return target==null?CanvasEngine.height():target.height(); }

    /** Internal factory used by the render-thread engine; game code uses {@code frame.canvas()}. */
    public static Canvas screen(){ return new Canvas(CanvasEngine.screenQueue()); }

    public static Canvas of(RenderTexture rt){
        if (rt == null) throw new IllegalArgumentException("render texture is null");
        return rt.canvas();
    }

    /** M2 alias: places drawing on the requested sort layer. True world projection is M4. */
    public static Canvas world(Object camera, int layer){
        Canvas c = CanvasEngine.screenCanvas();
        c.setLayer(layer);
        return c;
    }

    // ------------------------------------------------------------------ state

    public Canvas setColor(float r,float g,float b,float a){
        this.r=r; this.g=g; this.b=b; this.a=a; this.paint=null; return this;
    }
    public Canvas setColor(float r,float g,float b){ return setColor(r,g,b,1f); }
    public Canvas setColor(Color c){
        Color v=c==null?Color.WHITE:c; return setColor(v.r,v.g,v.b,v.a);
    }
    public Canvas setGradient(Gradient gradient){ this.paint=gradient; return this; }
    public Canvas setPaint(Paint p){ this.paint=p; return this; }
    public Canvas setStroke(float width){ this.strokeWidth=Math.max(0.1f,width); return this; }
    public Canvas setStroke(float width, int cap, int join){ return setStroke(width); }
    public Canvas setDash(float[] pattern, float phase){ this.dash=pattern; this.dashPhase=phase; return this; }
    public Canvas setFont(Font f){ this.font=f; return this; }
    public Canvas setFontSize(float px){ this.fontSize=Math.max(1f,px); return this; }
    public Canvas setTextAlign(Align a){ this.align=a==null?Align.LEFT:a; return this; }
    public Canvas setBaseline(Baseline b){ this.baseline=b==null?Baseline.ALPHABETIC:b; return this; }
    public Canvas setBlend(BlendMode m){ this.blend=m==null?BlendMode.ALPHA:m; return this; }
    public Canvas setAlpha(float f){ this.alpha=Math.max(0f,Math.min(1f,f)); return this; }
    public Canvas setAntialias(boolean b){ this.antialias=b; return this; }
    public Canvas setFilter(Filter f){ this.filter=f==null?Filter.LINEAR:f; return this; }
    /**
     * M5 shader hook. Accepts a {@link CanvasShader} or an {@code onestep.shader.Shader};
     * any other object is kept as opaque state so older callers remain source-compatible.
     */
    public Canvas setShader(Object s){
        this.shader=s;
        this.shaderView=CanvasShader.wrap(s);
        return this;
    }
    public Canvas setLayer(int l){ this.layer=l; return this; }
    public int layer(){ return layer; }
    public Font font(){ return font; }
    /** The exact object passed to {@link #setShader(Object)}; {@code null} when cleared. */
    public Object shader(){ return shader; }
    public BlendMode blend(){ return blend; }
    public Color color(){ return new Color(r,g,b,a); }

    public Canvas pushState(){
        if (stateDepth>=STACK_LIMIT) throw new IllegalStateException("Canvas state stack full");
        if (states[stateDepth]==null) states[stateDepth]=new State();
        State s=states[stateDepth++];
        s.r=r; s.g=g; s.b=b; s.a=a; s.paint=paint; s.alpha=alpha; s.blend=blend;
        s.strokeWidth=strokeWidth; s.dash=dash; s.dashPhase=dashPhase; s.font=font;
        s.fontSize=fontSize; s.align=align; s.baseline=baseline; s.origin=origin;
        s.filter=filter; s.antialias=antialias; s.pixelPerfect=pixelPerfect; s.layer=layer;
        s.shader=shader; s.shaderView=shaderView; s.clipEnabled=clipEnabled; s.clipX0=clipX0; s.clipY0=clipY0;
        s.clipX1=clipX1; s.clipY1=clipY1; s.clipRadius=clipRadius; s.transform.set(transform);
        return this;
    }

    public Canvas popState(){
        if (stateDepth==0) throw new IllegalStateException("Canvas state stack empty");
        State s=states[--stateDepth];
        r=s.r; g=s.g; b=s.b; a=s.a; paint=s.paint; alpha=s.alpha; blend=s.blend;
        strokeWidth=s.strokeWidth; dash=s.dash; dashPhase=s.dashPhase; font=s.font;
        fontSize=s.fontSize; align=s.align; baseline=s.baseline; origin=s.origin;
        filter=s.filter; antialias=s.antialias; pixelPerfect=s.pixelPerfect; layer=s.layer;
        shader=s.shader; shaderView=s.shaderView; clipEnabled=s.clipEnabled; clipX0=s.clipX0; clipY0=s.clipY0;
        clipX1=s.clipX1; clipY1=s.clipY1; clipRadius=s.clipRadius; transform.set(s.transform);
        return this;
    }

    public Canvas reset(){
        setColor(Color.WHITE).setPaint(null).setAlpha(1).setBlend(BlendMode.ALPHA)
                .setStroke(1).setDash(null,0).setFontSize(16).setTextAlign(Align.LEFT)
                .setBaseline(Baseline.ALPHABETIC).setBlend(BlendMode.ALPHA)
                .setAntialias(true).setFilter(Filter.LINEAR).setLayer(0);
        origin=Origin.TOP_LEFT; pixelPerfect=false; shader=null; shaderView=null;
        clearClip(); resetTransform(); stateDepth=0;
        return this;
    }

    // -------------------------------------------------------------- transform

    public Canvas translate(float x,float y){ transform.translate(x,y); return this; }
    public Canvas rotate(float rad){ transform.rotate(rad); return this; }
    public Canvas rotate(float rad,float cx,float cy){ translate(cx,cy).rotate(rad).translate(-cx,-cy); return this; }
    public Canvas scale(float sx,float sy){ transform.scale(sx,sy); return this; }
    public Canvas shear(float sx,float sy){ transform.shear(sx,sy); return this; }
    public Canvas setTransform(Mat3 m){ transform.set(m); return this; }
    public Mat3 transform(){ return saved.set(transform); }
    public Canvas resetTransform(){ transform.identity(); return this; }
    public Canvas setPixelPerfect(boolean b){ pixelPerfect=b; return this; }
    public Canvas setOrigin(Origin o){ origin=o==null?Origin.TOP_LEFT:o; return this; }

    // ------------------------------------------------------------------ clip

    public Canvas setClip(float x,float y,float w,float h){
        clipX0=x; clipY0=y; clipX1=x+w; clipY1=y+h; clipRadius=0; clipEnabled=w>0&&h>0; return this;
    }
    public Canvas setClipShape(Path shape){
        if (shape==null) return clearClip();
        onestep.math.Vec2 mn=shape.boundsMin(), mx=shape.boundsMax();
        return setClip(mn.x,mn.y,mx.x-mn.x,mx.y-mn.y);
    }
    public Canvas clearClip(){ clipEnabled=false; clipX0=clipY0=clipX1=clipY1=clipRadius=0; return this; }
    public Canvas intersectClip(float x,float y,float w,float h){
        if (!clipEnabled) return setClip(x,y,w,h);
        float nx0=Math.max(clipX0,x), ny0=Math.max(clipY0,y);
        float nx1=Math.min(clipX1,x+w), ny1=Math.min(clipY1,y+h);
        return setClip(nx0,ny0,nx1-nx0,ny1-ny0);
    }
    /** M2 clip is a scissor/rounded rect; stencil masks are not implemented. */
    public Canvas beginMask(){ return this; }
    public Canvas endMask(){ return this; }
    public Canvas useMask(boolean b){ return this; }

    // ----------------------------------------------------------------- shapes

    public Canvas drawLine(float x1,float y1,float x2,float y2){
        float dx=x2-x1, dy=y2-y1;
        float len=(float)Math.sqrt(dx*dx+dy*dy);
        if (len<=1e-5f) return this;
        float nx=-dy/len*strokeWidth*0.5f, ny=dx/len*strokeWidth*0.5f;
        qxy[0]=x1+nx; qxy[1]=y1+ny;
        qxy[2]=x2+nx; qxy[3]=y2+ny;
        qxy[4]=x1-nx; qxy[5]=y1-ny;
        qxy[6]=x2-nx; qxy[7]=y2-ny;
        System.arraycopy(FLAT_UV,0,quv,0,8);
        params[0]=0; params[1]=0; params[2]=strokeWidth; params[3]=0;
        geom[0]=len; geom[1]=strokeWidth; geom[2]=0; geom[3]=0;
        emit(Canvas2DBatcher.SHADER_SHAPE,null,qxy,quv,params,geom);
        return this;
    }

    public Canvas drawLines(float[] pts){
        if (pts==null) return this;
        for (int i=0;i+3<pts.length;i+=4) drawLine(pts[i],pts[i+1],pts[i+2],pts[i+3]);
        return this;
    }
    public Canvas drawPolyline(float[] xs,float[] ys){
        if (xs==null||ys==null) return this;
        for (int i=0;i+1<Math.min(xs.length,ys.length);i++) drawLine(xs[i],ys[i],xs[i+1],ys[i+1]);
        return this;
    }
    public Canvas drawCurve(float x0,float y0,float cx,float cy,float x1,float y1){
        return draw(scratchPath.reset().moveTo(x0,y0).quadTo(cx,cy,x1,y1));
    }
    public Canvas drawBezier(float x0,float y0,float c1x,float c1y,float c2x,float c2y,float x1,float y1){
        return draw(scratchPath.reset().moveTo(x0,y0).cubicTo(c1x,c1y,c2x,c2y,x1,y1));
    }
    public Canvas drawSpline(float[] pts){
        if (pts==null||pts.length<6) return this;
        Path p=scratchPath.reset().moveTo(pts[0],pts[1]);
        for (int i=2;i+3<pts.length;i+=2){
            float cx=(pts[i-2]+pts[i])*0.5f, cy=(pts[i-1]+pts[i+1])*0.5f;
            p.quadTo(pts[i-2],pts[i-1],cx,cy);
        }
        return draw(p);
    }
    public Canvas drawQuad(float x0,float y0,float x1,float y1,float x2,float y2,float x3,float y3){
        Path p=scratchPath.reset().moveTo(x0,y0).lineTo(x1,y1).lineTo(x2,y2).lineTo(x3,y3).close();
        return draw(p);
    }

    public Canvas drawRect(float x,float y,float w,float h){ return drawRoundRect(x,y,w,h,0); }
    public Canvas fillRect(float x,float y,float w,float h){
        setQuad(x,y,w,h);
        emit(Canvas2DBatcher.SHADER_SOLID,null,qxy,quv,ZERO_PARAMS,ZERO_GEOM);
        return this;
    }
    public Canvas fillRectGradient(float x,float y,float w,float h,Color c1,Color c2,Color c3,Color c4){
        setQuad(x,y,w,h);
        emitColors(Canvas2DBatcher.SHADER_SOLID,null,qxy,quv,ZERO_PARAMS,ZERO_GEOM,
                pack(c1,0,0),pack(c2,1,0),pack(c3,0,1),pack(c4,1,1));
        return this;
    }
    public Canvas drawRoundRect(float x,float y,float w,float h,float radius){
        params[0]=1; params[1]=0; params[2]=strokeWidth; params[3]=radius;
        geom[0]=w; geom[1]=h; geom[2]=0; geom[3]=0;
        emitShape(x,y,w,h);
        return this;
    }
    public Canvas fillRoundRect(float x,float y,float w,float h,float radius){
        params[0]=9; params[1]=0; params[2]=0; params[3]=radius;
        geom[0]=w; geom[1]=h; geom[2]=0; geom[3]=0;
        emitShape(x,y,w,h);
        return this;
    }
    public Canvas drawOval(float x,float y,float w,float h){
        params[0]=2; params[1]=0; params[2]=strokeWidth; params[3]=0;
        geom[0]=w; geom[1]=h; geom[2]=0; geom[3]=0;
        emitShape(x,y,w,h); return this;
    }
    public Canvas fillOval(float x,float y,float w,float h){
        params[0]=8; params[1]=0; params[2]=0; params[3]=0;
        geom[0]=w; geom[1]=h; geom[2]=0; geom[3]=0;
        emitShape(x,y,w,h); return this;
    }
    public Canvas drawCircle(float cx,float cy,float rad){ return drawOval(cx-rad,cy-rad,rad*2,rad*2); }
    public Canvas fillCircle(float cx,float cy,float rad){ return fillOval(cx-rad,cy-rad,rad*2,rad*2); }
    public Canvas drawArc(float x,float y,float w,float h,float start,float extent){
        params[0]=4; params[1]=extent; params[2]=strokeWidth; params[3]=0;
        geom[0]=w; geom[1]=h; geom[2]=0; geom[3]=start;
        emitShape(x,y,w,h); return this;
    }
    public Canvas fillArc(float x,float y,float w,float h,float start,float extent){
        params[0]=6; params[1]=extent; params[2]=strokeWidth; params[3]=0;
        geom[0]=w; geom[1]=h; geom[2]=0; geom[3]=start;
        emitShape(x,y,w,h); return this;
    }
    public Canvas drawPie(float x,float y,float w,float h,float start,float extent){ return fillArc(x,y,w,h,start,extent); }
    public Canvas drawRing(float cx,float cy,float r1,float r2){
        params[0]=5; params[1]=0; params[2]=strokeWidth; params[3]=0;
        geom[0]=r2*2; geom[1]=r2*2; geom[2]=r1; geom[3]=0;
        emitShape(cx-r2,cy-r2,r2*2,r2*2); return this;
    }

    public Canvas drawPolygon(float[] xs,float[] ys){ return polygon(xs,ys,false); }
    public Canvas fillPolygon(float[] xs,float[] ys){ return polygon(xs,ys,true); }
    public Canvas fillPolygonConvex(float[] xs,float[] ys){ return fillPolygon(xs,ys); }
    public Canvas drawTriangle(float x0,float y0,float x1,float y1,float x2,float y2){
        triXs[0]=x0; triXs[1]=x1; triXs[2]=x2;
        triYs[0]=y0; triYs[1]=y1; triYs[2]=y2;
        return drawPolygon(triXs,triYs);
    }
    public Canvas fillTriangle(float x0,float y0,float x1,float y1,float x2,float y2){
        triXs[0]=x0; triXs[1]=x1; triXs[2]=x2;
        triYs[0]=y0; triYs[1]=y1; triYs[2]=y2;
        return fillPolygon(triXs,triYs);
    }
    private Canvas polygon(float[] xs,float[] ys,boolean fill){
        if (xs==null||ys==null) return this;
        int n=Math.min(xs.length,ys.length);
        if (n<3) return this;
        int pcap=Math.min(poly.length/2, n);
        for (int i=0;i<pcap;i++){ tp[0]=xs[i]; tp[1]=ys[i]; applyTransform(tp); poly[i*2]=tp[0]; poly[i*2+1]=tp[1]; }
        if (!fill){
            for (int i=0;i<pcap;i++){
                int j=(i+1)%pcap;
                float dx=poly[j*2]-poly[i*2], dy=poly[j*2+1]-poly[i*2+1];
                float len=(float)Math.sqrt(dx*dx+dy*dy);
                if (len<=1e-5f) continue;
                float nx=-dy/len*strokeWidth*0.5f, ny=dx/len*strokeWidth*0.5f;
                qxy[0]=poly[i*2]+nx; qxy[1]=poly[i*2+1]+ny;
                qxy[2]=poly[j*2]+nx; qxy[3]=poly[j*2+1]+ny;
                qxy[4]=poly[i*2]-nx; qxy[5]=poly[i*2+1]-ny;
                qxy[6]=poly[j*2]-nx; qxy[7]=poly[j*2+1]-ny;
                params[0]=0;params[1]=0;params[2]=strokeWidth;params[3]=0;
                geom[0]=len;geom[1]=strokeWidth;geom[2]=0;geom[3]=0;
                emitDirect(Canvas2DBatcher.SHADER_SHAPE,null,qxy,FLAT_UV,params,geom);
            }
        } else {
            int triCount=tessellator.triangulateReuse(poly,pcap);
            int[] idx=tessellator.indices();
            for (int t=0;t+2<triCount;t+=3){
                int a=idx[t]*2,b=idx[t+1]*2,c=idx[t+2]*2;
                qxy[0]=poly[a]; qxy[1]=poly[a+1];
                qxy[2]=poly[b]; qxy[3]=poly[b+1];
                qxy[4]=poly[c]; qxy[5]=poly[c+1];
                qxy[6]=poly[c]; qxy[7]=poly[c+1]; // degenerate sixth vertex: quads carry triangles
                emitDirect(Canvas2DBatcher.SHADER_SOLID,null,qxy,ZERO_UV6,params,geom);
            }
        }
        return this;
    }

    public Canvas draw(Path path){
        if (path==null) return this;
        float[] pts=path.flatten(0.5f);
        int n=path.flattenedCount();
        for (int i=0;i+1<n;i++) drawLine(pts[i*2],pts[i*2+1],pts[i*2+2],pts[i*2+3]);
        return this;
    }
    public Canvas fill(Path path){
        if (path==null) return this;
        float[] pts=path.flatten(0.5f);
        int n=path.flattenedCount();
        if (n<3) return this;
        int pcap=Math.min(polyXs.length,n);
        for (int i=0;i<pcap;i++){ polyXs[i]=pts[i*2]; polyYs[i]=pts[i*2+1]; }
        return fillPolygon(polyXs,polyYs);
    }

    public Canvas drawGrid(float x,float y,float w,float h,float cell){
        if (cell<=0) return this;
        for (float xx=x;xx<=x+w+0.001f;xx+=cell) drawLine(xx,y,xx,y+h);
        for (float yy=y;yy<=y+h+0.001f;yy+=cell) drawLine(x,yy,x+w,yy);
        return this;
    }
    public Canvas drawPoint(float x,float y,float size){ return fillCircle(x,y,Math.max(0.5f,size*0.5f)); }
    public Canvas drawPoints(float[] pts,float size){
        if (pts==null) return this;
        for (int i=0;i+1<pts.length;i+=2) drawPoint(pts[i],pts[i+1],size);
        return this;
    }
    public Canvas fillRectShadow(float x,float y,float w,float h,float blur,float ox,float oy,Color color){
        pushState().setColor(color).setAlpha(alpha*0.45f);
        params[0]=7;params[1]=0;params[2]=Math.max(1f,strokeWidth);params[3]=0;
        geom[0]=w+blur*2;geom[1]=h+blur*2;geom[2]=0;geom[3]=0;
        emitShape(x-blur+ox,y-blur+oy,w+blur*2,h+blur*2);
        popState(); return this;
    }
    public Canvas drawGlow(float x,float y,float radius,Color color){
        pushState().setColor(color);
        params[0]=7;params[1]=0;params[2]=1;params[3]=0;
        geom[0]=radius*2;geom[1]=radius*2;geom[2]=0;geom[3]=0;
        emitShape(x-radius,y-radius,radius*2,radius*2);
        popState(); return this;
    }
    public Canvas drawBlurRect(float x,float y,float w,float h,float blur,Color color){
        return fillRectShadow(x,y,w,h,blur,0,0,color);
    }

    // ----------------------------------------------------------------- images

    public Canvas drawImage(Texture tex,float x,float y){
        if (tex==null) return this;
        return drawImage(tex,x,y,tex.width(),tex.height());
    }
    public Canvas drawImage(Texture tex,float x,float y,float w,float h){
        if (tex==null) return this;
        setQuad(x,y,w,h);
        emitTextured(tex,0,0,1,1,qxy,quv);
        return this;
    }
    public Canvas drawImage(TextureRegion region,float x,float y){
        if (region==null) return this;
        // Use the region's own pixel size (UV span * texture size), not the full atlas texture size.
        float w = region.texture==null ? 0 : Math.abs(region.u1 - region.u0) * region.texture.width();
        float h = region.texture==null ? 0 : Math.abs(region.v1 - region.v0) * region.texture.height();
        return drawImage(region,x,y,w,h);
    }
    public Canvas drawImage(TextureRegion region,float x,float y,float w,float h){
        if (region==null) return this;
        float u0=region.u0,v0=region.v0,u1=region.u1,v1=region.v1;
        if (region.flipX){ float t=u0;u0=u1;u1=t; }
        if (region.flipY){ float t=v0;v0=v1;v1=t; }
        setQuad(x,y,w,h);
        emitTextured(region.texture,u0,v0,u1,v1,qxy,quv);
        return this;
    }
    public Canvas drawImageRegion(Texture tex,float sx,float sy,float sw,float sh,float dx,float dy,float dw,float dh){
        if (tex==null) return this;
        float iw=1f/Math.max(1,tex.width()), ih=1f/Math.max(1,tex.height());
        setQuad(dx,dy,dw,dh);
        emitTextured(tex,sx*iw,sy*ih,(sx+sw)*iw,(sy+sh)*ih,qxy,quv);
        return this;
    }
    public Canvas drawImageRegion(TextureRegion region,float sx,float sy,float sw,float sh,float dx,float dy,float dw,float dh){
        if (region==null||region.texture==null) return this;
        return drawImageRegion(region.texture,sx,sy,sw,sh,dx,dy,dw,dh);
    }
    /** Draws the whole image as large as possible while keeping its aspect ratio inside the box. */
    public Canvas drawImageFit(Texture tex,float x,float y,float w,float h){
        if (tex==null||w<=0f||h<=0f) return this;
        float tw=Math.max(1f,tex.width()), th=Math.max(1f,tex.height());
        float scale=Math.min(w/tw,h/th);
        float dw=tw*scale, dh=th*scale;
        return drawImage(tex,x+(w-dw)*0.5f,y+(h-dh)*0.5f,dw,dh);
    }
    public Canvas drawImageFit(TextureRegion region,float x,float y,float w,float h){
        if (region==null||region.texture==null||w<=0f||h<=0f) return this;
        float tw=Math.abs(region.u1-region.u0)*region.texture.width();
        float th=Math.abs(region.v1-region.v0)*region.texture.height();
        if (tw<=0f||th<=0f) return this;
        float scale=Math.min(w/tw,h/th);
        float dw=tw*scale, dh=th*scale;
        return drawImage(region,x+(w-dw)*0.5f,y+(h-dh)*0.5f,dw,dh);
    }
    /** Fills the box while keeping aspect ratio, cropping the overflowing source edges. */
    public Canvas drawImageCover(Texture tex,float x,float y,float w,float h){
        if (tex==null||w<=0f||h<=0f) return this;
        float tw=Math.max(1f,tex.width()), th=Math.max(1f,tex.height());
        float scale=Math.max(w/tw,h/th);
        float sw=w/scale, sh=h/scale;
        return drawImageRegion(tex,(tw-sw)*0.5f,(th-sh)*0.5f,sw,sh,x,y,w,h);
    }
    public Canvas drawImageCover(TextureRegion region,float x,float y,float w,float h){
        if (region==null||region.texture==null||w<=0f||h<=0f) return this;
        float tw=Math.abs(region.u1-region.u0)*region.texture.width();
        float th=Math.abs(region.v1-region.v0)*region.texture.height();
        if (tw<=0f||th<=0f) return this;
        float scale=Math.max(w/tw,h/th);
        float sw=w/scale, sh=h/scale;
        return drawImageRegion(region,(tw-sw)*0.5f,(th-sh)*0.5f,sw,sh,x,y,w,h);
    }
    /** Explicit alias for the existing sized draw; useful next to fit/cover. */
    public Canvas drawImageStretch(Texture tex,float x,float y,float w,float h){
        return drawImage(tex,x,y,w,h);
    }
    public Canvas drawImageStretch(TextureRegion region,float x,float y,float w,float h){
        if (region==null) return this;
        return drawImage(region,x,y,w,h);
    }
    public Canvas drawImageRotated(Texture tex,float x,float y,float rad,float ox,float oy){
        return drawImageRotated(tex,x,y,tex.width(),tex.height(),rad,ox,oy);
    }
    public Canvas drawImageRotated(TextureRegion region,float x,float y,float rad,float ox,float oy){
        if (region==null||region.texture==null) return this;
        float w=Math.abs(region.u1-region.u0)*region.texture.width();
        float h=Math.abs(region.v1-region.v0)*region.texture.height();
        return drawImageRotated(region,x,y,w,h,rad,ox,oy);
    }
    public Canvas drawImageRotated(Texture tex,float x,float y,float w,float h,float rad,float ox,float oy){
        if (tex==null) return this;
        float c=(float)Math.cos(rad),s=(float)Math.sin(rad);
        float x0=-ox, y0=-oy, x1=w-ox, y1=h-oy;
        qxy[0]=x+x0*c-y0*s; qxy[1]=y+x0*s+y0*c;
        qxy[2]=x+x1*c-y0*s; qxy[3]=y+x1*s+y0*c;
        qxy[4]=x+x0*c-y1*s; qxy[5]=y+x0*s+y1*c;
        qxy[6]=x+x1*c-y1*s; qxy[7]=y+x1*s+y1*c;
        System.arraycopy(FLAT_UV,0,quv,0,8);
        emitTextured(tex,0,0,1,1,qxy,quv);
        return this;
    }
    public Canvas drawImageRotated(TextureRegion region,float x,float y,float w,float h,float rad,float ox,float oy){
        if (region==null||region.texture==null) return this;
        return drawImageRotated(region.texture,x,y,w,h,rad,ox,oy);
    }
    public Canvas drawImageTinted(Texture tex,float x,float y,Color tint){
        pushState().setColor(tint);
        drawImage(tex,x,y);
        popState(); return this;
    }
    public Canvas drawImageTinted(TextureRegion region,float x,float y,Color tint){
        if (region==null) return this;
        pushState().setColor(tint);
        drawImage(region,x,y);
        popState(); return this;
    }
    public Canvas drawImageFlipped(Texture tex,float x,float y,boolean flipX,boolean flipY){
        if (tex==null) return this;
        setQuad(x,y,tex.width(),tex.height());
        emitTextured(tex,flipX?1:0,flipY?1:0,flipX?0:1,flipY?0:1,qxy,quv);
        return this;
    }
    public Canvas drawImageFlipped(TextureRegion region,float x,float y,boolean flipX,boolean flipY){
        if (region==null||region.texture==null) return this;
        float w=Math.abs(region.u1-region.u0)*region.texture.width();
        float h=Math.abs(region.v1-region.v0)*region.texture.height();
        setQuad(x,y,w,h);
        float u0=region.u0,v0=region.v0,u1=region.u1,v1=region.v1;
        if (flipX){ float t=u0;u0=u1;u1=t; }
        if (flipY){ float t=v0;v0=v1;v1=t; }
        emitTextured(region.texture,u0,v0,u1,v1,qxy,quv);
        return this;
    }
    public Canvas drawImageTiled(Texture tex,float x,float y,float w,float h,float scale){
        if (tex==null||scale<=0) return this;
        float tw=tex.width()*scale, th=tex.height()*scale;
        for (float py=y;py<y+h;py+=th) for (float px=x;px<x+w;px+=tw)
            drawImage(tex,px,py,Math.min(tw,x+w-px),Math.min(th,y+h-py));
        return this;
    }
    public Canvas drawImageTiled(TextureRegion region,float x,float y,float w,float h,float scale){
        if (region==null||region.texture==null||scale<=0) return this;
        float tw=Math.abs(region.u1-region.u0)*region.texture.width()*scale;
        float th=Math.abs(region.v1-region.v0)*region.texture.height()*scale;
        for (float py=y;py<y+h;py+=th) for (float px=x;px<x+w;px+=tw)
            drawImage(region,px,py,Math.min(tw,x+w-px),Math.min(th,y+h-py));
        return this;
    }
    /** Diagnostic only: draws a managed atlas page. No Vulkan object is exposed. */
    public Canvas drawAtlasPage(int pageIndex,float x,float y,float w,float h){
        if (!onestep.internal.gpu.FrameGpu.isInitialized()) return this;
        java.util.List<TexturePage> pages=onestep.internal.gpu.FrameGpu.textures().pages();
        if (pageIndex<0||pageIndex>=pages.size()) return this;
        TexturePage page=pages.get(pageIndex);
        TextureOptions opts=ATLAS_OPTIONS;
        setQuad(x,y,w,h);
        queue.addWithSampler(Canvas2DBatcher.SHADER_TEXTURED,blend,layer,page.image(),
                Canvas2DBatcher.samplerKey(opts.filter,opts.wrap,opts.anisotropy,opts.mipmaps),
                qxy,quv,qcolorFromCurrent(),ZERO_PARAMS,ZERO_GEOM,
                clipX0,clipY0,clipX1,clipY1,clipRadius,clipEnabled,shaderView);
        return this;
    }

    private int[] qcolorFromCurrent(){
        int c=packCurrent(); qcolor[0]=c;qcolor[1]=c;qcolor[2]=c;qcolor[3]=c; return qcolor;
    }

    public Canvas drawNineSlice(NineSlice nine,float x,float y,float w,float h){
        if (nine!=null) nine.draw(this,x,y,w,h);
        return this;
    }
    public Canvas drawSprite(Sprite sprite,float x,float y){
        if (sprite!=null) sprite.draw(this,x,y);
        return this;
    }
    public Canvas drawFrame(SpriteSheet sheet,int frame,float x,float y){
        if (sheet==null) return this;
        TextureRegion r=sheet.frame(frame);
        return drawImage(r,x,y,sheet.frameWidth(),sheet.frameHeight());
    }
    public Canvas drawRenderTexture(RenderTexture rt,float x,float y){
        return rt==null?this:drawRenderTexture(rt,x,y,rt.width(),rt.height());
    }
    public Canvas drawRenderTexture(RenderTexture rt,float x,float y,float w,float h){
        if (rt==null||!rt.ready()) return this;
        GpuImage img=rt.colorImage();
        setQuad(x,y,w,h);
        emitDirect(Canvas2DBatcher.SHADER_TEXTURED,img,qxy,quv,ZERO_PARAMS,ZERO_GEOM);
        return this;
    }

    // ------------------------------------------------------------------- text

    public Canvas drawString(String text,float x,float y){
        if (font==null||text==null||text.isEmpty()) return this;
        float scale=fontSize/font.size;
        float width=font.measure(text)*scale;
        float pen=x;
        if (align==Align.CENTER) pen-=width*0.5f;
        else if (align==Align.RIGHT) pen-=width;
        float baselineY=y;
        if (baseline==Baseline.TOP) baselineY+=font.ascent()*scale;
        else if (baseline==Baseline.MIDDLE) baselineY+=(font.ascent()-font.descent())*0.5f*scale;
        else if (baseline==Baseline.BOTTOM) baselineY+=font.lineHeight()*scale;
        float start=pen;
        char prev=0;
        float s=font.isSdf()?0.08f:0f;
        for (int i=0;i<text.length();i++){
            char ch=text.charAt(i);
            if (ch=='\n'){ pen=start; baselineY+=font.lineHeight()*scale; prev=0; continue; }
            Font.Glyph glyph=font.glyph(ch);
            if (glyph==null||glyph.image==null) continue;
            if (prev!=0) pen+=font.kerning(prev,ch)*scale;
            float gw=(glyph.x1-glyph.x0)*scale, gh=(glyph.y1-glyph.y0)*scale;
            if (gw>0&&gh>0){
                float[] xy={pen+glyph.x0*scale,baselineY+glyph.y0*scale,
                        pen+glyph.x1*scale,baselineY+glyph.y0*scale,
                        pen+glyph.x0*scale,baselineY+glyph.y1*scale,
                        pen+glyph.x1*scale,baselineY+glyph.y1*scale};
                params[0]=font.isSdf()?s:0; params[1]=0; params[2]=0; params[3]=0;
                int c=packCurrent();
                emitGlyph(font.isSdf()?Canvas2DBatcher.SHADER_SDF:Canvas2DBatcher.SHADER_TEXTURED,
                        glyph.image,glyph.u0,glyph.v0,glyph.u1,glyph.v1,xy,c);
            }
            pen+=glyph.xadvance*scale; prev=ch;
        }
        return this;
    }
    public Canvas drawStringCentered(String text,float x,float y){ return setTextAlign(Align.CENTER).drawString(text,x,y); }
    public Canvas drawStringRight(String text,float x,float y){ return setTextAlign(Align.RIGHT).drawString(text,x,y); }
    public Canvas drawStringOutlined(String text,float x,float y,Color outline,float thick){
        pushState().setColor(outline);
        drawString(text,x-thick,y); drawString(text,x+thick,y);
        drawString(text,x,y-thick); drawString(text,x,y+thick);
        popState(); return drawString(text,x,y);
    }
    public Canvas drawStringShadow(String text,float x,float y,Color shadow,float dx,float dy){
        pushState().setColor(shadow); drawString(text,x+dx,y+dy); popState();
        return drawString(text,x,y);
    }
    public Canvas drawStringWrapped(String text,float x,float y,float maxWidth){
        if (font==null||text==null) return this;
        float scale=fontSize/font.size;
        float line=font.lineHeight()*scale;
        float py=y, px=x;
        for (String word : text.split(" ")) {
            float w=font.measure(word)*scale;
            if (px>x && px+w>x+maxWidth){ px=x; py+=line; }
            drawString(word,px,py); px+=w+font.measure(" ")*scale;
        }
        return this;
    }
    /** Basic tag stripping: only {@code <color:#rrggbb>} and {@code </color>} are recognized. */
    public Canvas drawStringRich(String markup,float x,float y){
        if (markup==null) return this;
        pushState();
        Color savedColor=color();
        java.util.regex.Matcher m=richMatcher.reset(markup);
        int last=0; float pen=x;
        while (m.find()){
            if (m.start()>last) { drawString(markup.substring(last,m.start()),pen,y); pen+=measureString(markup.substring(last,m.start())).x; }
            if (m.group(1)!=null) setColor(Color.hex(m.group(1)));
            else setColor(savedColor);
            last=m.end();
        }
        if (last<markup.length()) drawString(markup.substring(last),pen,y);
        popState(); return this;
    }
    public Canvas drawTextBox(String text,float x,float y,float w,float h,Align hAlign,Baseline vAlign){
        pushState().setTextAlign(hAlign);
        float ty=y;
        float th=font==null?fontSize:font.lineHeight()*fontSize/font.size;
        if (vAlign==Baseline.MIDDLE) ty+=(h-th)*0.5f;
        else if (vAlign==Baseline.BOTTOM) ty+=h-th;
        drawStringWrapped(text,x,ty,w);
        popState();
        return this;
    }
    public Vec2 measureString(String text){
        if (font==null||text==null) return new Vec2(0,0);
        float scale=fontSize/font.size;
        float w=0,h=0;
        for (String line : text.split("\n",-1)){ w=Math.max(w,font.measure(line)*scale); h+=font.lineHeight()*scale; }
        return new Vec2(w,h);
    }
    public Vec2 measureWrapped(String text,float maxWidth){
        if (font==null||text==null) return new Vec2();
        float scale=fontSize/font.size, line=font.lineHeight()*scale;
        float width=0; int lines=1, px=0;
        for (String word:text.split(" ")){
            float w=font.measure(word)*scale;
            if (px>0&&px+w>maxWidth){ lines++; px=0; }
            else { px+=w+font.measure(" ")*scale; width=Math.max(width,px); }
        }
        return new Vec2(Math.min(width,maxWidth),lines*line);
    }
    public Vec2 fitText(String text,float maxWidth,float maxHeight){
        Vec2 m=measureString(text);
        float s=Math.min(maxWidth/Math.max(1f,m.x),maxHeight/Math.max(1f,m.y));
        return new Vec2(Math.min(1f,s)*fontSize,Math.min(1f,s));
    }

    // ----------------------------------------------------------------- emit

    private static final float[] ZERO_PARAMS={0,0,0,0};
    private static final float[] ZERO_GEOM={0,0,0,0};
    private static final float[] ZERO_UV6={0,0,1,0,0,1};

    private void setQuad(float x,float y,float w,float h){
        qxy[0]=x; qxy[1]=y;
        qxy[2]=x+w; qxy[3]=y;
        qxy[4]=x; qxy[5]=y+h;
        qxy[6]=x+w; qxy[7]=y+h;
        System.arraycopy(FLAT_UV,0,quv,0,8);
    }

    private void emitShape(float x,float y,float w,float h){
        setQuad(x,y,w,h);
        emit(Canvas2DBatcher.SHADER_SHAPE,null,qxy,quv,params,geom);
    }

    private void emit(int shader,Object src,float[] xy,float[] uv,float[] p,float[] g){
        emitColors(shader,src,xy,uv,p,g,
                packAt(uv[0],uv[1]), packAt(uv[2],uv[3]),
                packAt(uv[4],uv[5]), packAt(uv[6],uv[7]));
    }

    private void emitColors(int shader,Object src,float[] xy,float[] uv,float[] p,float[] g,
                            int c0,int c1,int c2,int c3){
        for (int i=0;i<4;i++){ tp[0]=xy[i*2]; tp[1]=xy[i*2+1]; applyTransform(tp); qxy[i*2]=tp[0]; qxy[i*2+1]=tp[1]; }
        System.arraycopy(uv,0,quv,0,8);
        qcolor[0]=c0; qcolor[1]=c1; qcolor[2]=c2; qcolor[3]=c3;
        queue.add(shader,blend,layer,src,0,0,1,1,qxy,quv,qcolor,p,g,
                clipX0,clipY0,clipX1,clipY1,clipRadius,clipEnabled,shaderView);
    }

    private void emitDirect(int shader,Object src,float[] xy,float[] uv,float[] p,float[] g){
        System.arraycopy(xy,0,qxy,0,Math.min(xy.length,8));
        System.arraycopy(uv,0,quv,0,Math.min(uv.length,8));
        int c=packCurrent(); qcolor[0]=c;qcolor[1]=c;qcolor[2]=c;qcolor[3]=c;
        queue.add(shader,blend,layer,src,0,0,1,1,qxy,quv,qcolor,p,g,
                clipX0,clipY0,clipX1,clipY1,clipRadius,clipEnabled,shaderView);
    }

    private void emitTextured(Object src,float u0,float v0,float u1,float v1,float[] xy,float[] uv){
        ZERO_PARAMS[0]=0; ZERO_PARAMS[1]=0; ZERO_PARAMS[2]=0; ZERO_PARAMS[3]=0;
        for (int i=0;i<4;i++){ tp[0]=xy[i*2]; tp[1]=xy[i*2+1]; applyTransform(tp); qxy[i*2]=tp[0]; qxy[i*2+1]=tp[1]; }
        System.arraycopy(uv,0,quv,0,8);
        int c=packCurrent(); qcolor[0]=c;qcolor[1]=c;qcolor[2]=c;qcolor[3]=c;
        queue.add(Canvas2DBatcher.SHADER_TEXTURED,blend,layer,src,u0,v0,u1,v1,qxy,quv,qcolor,
                ZERO_PARAMS,ZERO_GEOM,clipX0,clipY0,clipX1,clipY1,clipRadius,clipEnabled,shaderView);
    }

    private void emitGlyph(int shader,Object src,float u0,float v0,float u1,float v1,float[] xy,int color){
        for (int i=0;i<4;i++){ tp[0]=xy[i*2]; tp[1]=xy[i*2+1]; applyTransform(tp); qxy[i*2]=tp[0]; qxy[i*2+1]=tp[1]; }
        System.arraycopy(FLAT_UV,0,quv,0,8);
        qcolor[0]=color;qcolor[1]=color;qcolor[2]=color;qcolor[3]=color;
        queue.add(shader,blend,layer,src,u0,v0,u1,v1,qxy,quv,qcolor,params,ZERO_GEOM,
                clipX0,clipY0,clipX1,clipY1,clipRadius,clipEnabled,shaderView);
    }

    private void applyTransform(float[] p){
        float x=p[0],y=p[1];
        if (origin==Origin.CENTER){ x+=viewWidth()*0.5f; y+=viewHeight()*0.5f; }
        else if (origin==Origin.BOTTOM_LEFT){ y+=viewHeight(); }
        transform.transform(x,y,p);
        if (pixelPerfect){ p[0]=Math.round(p[0]); p[1]=Math.round(p[1]); }
    }
    private float viewWidth(){ return target==null?CanvasEngine.width():target.width(); }
    private float viewHeight(){ return target==null?CanvasEngine.height():target.height(); }

    private int packCurrent(){ return packAt(0.5f,0.5f); }
    private int packAt(float u,float v){
        if (paint==null) return pack(r,g,b,a*alpha);
        paint.sampleInto(u,v,paintScratch);
        return pack(paintScratch.r,paintScratch.g,paintScratch.b,paintScratch.a*alpha);
    }
    private int pack(Color c,float u,float v){
        if (c==null) return packCurrent();
        return pack(c.r,c.g,c.b,c.a*alpha);
    }
    private int pack(float rr,float gg,float bb,float aa){
        aa=Math.max(0f,Math.min(1f,aa));
        if (blend==BlendMode.PREMULTIPLIED){ rr*=aa; gg*=aa; bb*=aa; }
        int R=Math.max(0,Math.min(255,Math.round(rr*255f)));
        int G=Math.max(0,Math.min(255,Math.round(gg*255f)));
        int B=Math.max(0,Math.min(255,Math.round(bb*255f)));
        int A=Math.max(0,Math.min(255,Math.round(aa*255f)));
        return (R<<24)|(G<<16)|(B<<8)|A;
    }

    private static final class State {
        float r,g,b,a,alpha,strokeWidth,dashPhase,fontSize,clipX0,clipY0,clipX1,clipY1,clipRadius;
        Paint paint; BlendMode blend; float[] dash; Font font; Align align; Baseline baseline;
        Origin origin; Filter filter; boolean antialias,pixelPerfect,clipEnabled; int layer; Object shader;
        CanvasShader shaderView;
        final Mat3 transform=new Mat3();
    }
}

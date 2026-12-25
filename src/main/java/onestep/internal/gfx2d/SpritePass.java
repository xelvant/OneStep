package onestep.internal.gfx2d;

import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.internal.gpu.FrameGpu;
import onestep.internal.gpu.GpuImage;
import onestep.internal.gpu.TextureBinding;
import onestep.math.Vec3;
import org.joml.Matrix4f;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;
import onestep.internal.gpu.GpuAllocator;
import onestep.internal.gpu.SamplerCache;
import onestep.internal.gpu.StagingRing;

/** HDR SpritePass: projects queued billboards to screen space and batches them. */
public final class SpritePass {
    private final SpriteQueue queue;
    private final Canvas2DBatcher batcher;
    private final Matrix4f viewProj = new Matrix4f();
    private final Matrix4f inverseView = new Matrix4f();
    private final Vec3 cameraPosition = new Vec3();
    private final Vec3 cameraRight = new Vec3(1,0,0);
    private final Vec3 cameraUp = new Vec3(0,1,0);
    private final Vec3 right = new Vec3();
    private final Vec3 up = new Vec3();
    private final Vec3 rotatedRight = new Vec3();
    private final Vec3 rotatedUp = new Vec3();
    private final float[] corners = new float[12];
    private final float[] projected = new float[16];
    private final float[] depths = new float[4];
    private final float[] clipW = new float[4];
    private final float[] xy = new float[8];
    private final float[] uv = new float[8];
    private final int[] colors = new int[4];
    private final float[] params = new float[4];
    private final float[] geom = new float[4];
    private int width=1, height=1;

    public SpritePass(SpriteQueue queue, VkDevice device, VkPhysicalDevice physicalDevice,
                      GpuAllocator allocator, StagingRing staging, SamplerCache samplers,
                      long hdrRenderPass) {
        this.queue=queue;
        this.batcher=new Canvas2DBatcher(device, physicalDevice, allocator, staging, samplers,
                hdrRenderPass, true);
    }

    public SpriteQueue queue(){ return queue; }
    public Canvas2DBatcher batcher(){ return batcher; }

    public void setCamera(Matrix4f view, Matrix4f proj, Vec3 right, Vec3 up, int w, int h) {
        viewProj.set(proj).mul(view);
        inverseView.set(view).invert();
        cameraPosition.set(inverseView.m30(), inverseView.m31(), inverseView.m32());
        cameraRight.set(right); cameraUp.set(up);
        width=Math.max(1,w); height=Math.max(1,h);
    }

    public void prepare(VkCommandBuffer cmd) {
        batcher.begin(width,height);
        int[] order=queue.sorted();
        for (int k=0;k<queue.size();k++){
            int i=order[k];
            TextureBinding binding=resolveBinding(queue.source(i));
            if (binding==null||binding.image()==null) continue;
            GpuImage image=binding.image();
            float u0=queue.u0(i),v0=queue.v0(i),u1=queue.u1(i),v1=queue.v1(i);
            u0=binding.u0()+u0*(binding.u1()-binding.u0());
            u1=binding.u0()+u1*(binding.u1()-binding.u0());
            v0=binding.v0()+v0*(binding.v1()-binding.v0());
            v1=binding.v0()+v1*(binding.v1()-binding.v0());
            if (queue.flipX(i)){ float t=u0;u0=u1;u1=t; }
            if (queue.flipY(i)){ float t=v0;v0=v1;v1=t; }
            buildCorners(i);
            if (queue.billboard(i)==SpriteQueue.EXPLICIT_CORNERS && !explicitFaceVisible()) continue;
            boolean visible=false;
            for (int c=0;c<4;c++){
                project(corners[c*3],corners[c*3+1],corners[c*3+2],c);
                if (projected[c*3+3]<=0f) { visible=false; break; }
                depths[c]=projected[c*3+2];
                visible=true;
            }
            if (!visible) continue;
            for (int c=0;c<4;c++){
                xy[c*2]=projected[c*3]; xy[c*2+1]=projected[c*3+1];
            }
            if (queue.pixelSnap(i)) for (int c=0;c<4;c++){ xy[c*2]=Math.round(xy[c*2]); xy[c*2+1]=Math.round(xy[c*2+1]); }
            writeUv(uv, u0, v0, u1, v1);
            int tint=queue.color(i);
            colors[0]=tint;colors[1]=tint;colors[2]=tint;colors[3]=tint;
            params[0]=queue.sdf(i)?0.08f:0f;
            params[1]=0f;
            params[2]=queue.cutout(i);
            params[3]=0f;
            geom[0]=Math.abs(xy[2]-xy[0]); geom[1]=Math.abs(xy[5]-xy[1]); geom[2]=0;geom[3]=0;
            // Honor the texture's filter/wrap/mipmap options (NEAREST for pixelArt()).
            long samplerKey = CanvasQueue.samplerKey(queue.source(i));
            batcher.addQuadDepth(queue.sdf(i)?Canvas2DBatcher.SHADER_SDF:Canvas2DBatcher.SHADER_TEXTURED,
                    queue.blend(i), queue.layer(i), image, samplerKey, xy,uv,colors,params,geom,
                    0,0,width,height,0,false,depths[0],depths,clipW,queue.customShader(i));
        }
        batcher.prepare(cmd);
        queue.clear();
    }

    public void record(VkCommandBuffer cmd){ batcher.draw(cmd); }

    /**
     * Rejects explicit face quads whose outside is turned away from the eye. The sample
     * corners are top-left, top-right, bottom-left and bottom-right as seen from outside,
     * so {@code (bottomLeft - topLeft) x (topRight - topLeft)} is the outward normal.
     * Testing against the camera position instead of a fixed view direction keeps
     * grazing faces behind the eye from leaking through the faces in front of them.
     */
    private boolean explicitFaceVisible(){
        float rx=corners[3]-corners[0], ry=corners[4]-corners[1], rz=corners[5]-corners[2];
        float dx=corners[6]-corners[0], dy=corners[7]-corners[1], dz=corners[8]-corners[2];
        // down x right = outward normal for the documented corner order.
        float nx=dy*rz-dz*ry, ny=dz*rx-dx*rz, nz=dx*ry-dy*rx;
        if (nx*nx+ny*ny+nz*nz <= 1e-12f) return false;
        float vx=cameraPosition.x-corners[0];
        float vy=cameraPosition.y-corners[1];
        float vz=cameraPosition.z-corners[2];
        return nx*vx+ny*vy+nz*vz > 0f;
    }

    private void buildCorners(int i){
        int mode=queue.billboard(i);
        if (mode==SpriteQueue.EXPLICIT_CORNERS){
            queue.corners(i, corners);
            return;
        }
        right.set(1,0,0); up.set(0,1,0);
        if (mode==0){ right.set(cameraRight); up.set(cameraUp); }
        else if (mode==1){
            right.set(cameraRight.x,0,cameraRight.z);
            if (right.lenSq()<1e-6f) right.set(1,0,0);
            right.norm(); up.set(0,1,0);
        } else if (mode==2){ right.set(1,0,0); up.set(0,0,1); }
        else if (mode==4){
            up.set(queue.axisX(i),queue.axisY(i),queue.axisZ(i));
            if (up.lenSq()<1e-6f) up.set(0,1,0);
            up.norm();
            right.set(up.z,0,-up.x);
            if (right.lenSq()<1e-6f) right.set(1,0,0);
            right.norm();
        }
        float rot=queue.rot(i);
        if (rot!=0f){
            float c=(float)Math.cos(rot),s=(float)Math.sin(rot);
            rotatedRight.set(right.x*c-up.x*s,right.y*c-up.y*s,right.z*c-up.z*s);
            rotatedUp.set(right.x*s+up.x*c,right.y*s+up.y*c,right.z*s+up.z*c);
            right.set(rotatedRight); up.set(rotatedUp);
        }
        float ox=(queue.px(i)-0.5f)*queue.w(i), oy=(queue.py(i)-0.5f)*queue.h(i);
        float px=queue.x(i),py=queue.y(i),pz=queue.z(i);
        for (int c=0;c<4;c++){
            // Canonical Canvas order: top-left, top-right, bottom-left, bottom-right.
            float sx=(c==0||c==2)?-0.5f:0.5f;
            float sy=(c<2)?0.5f:-0.5f;
            float lx=(sx*queue.w(i)-ox)*queue.sx(i);
            float ly=(sy*queue.h(i)-oy)*queue.sy(i);
            corners[c*3]  =px+right.x*lx+up.x*ly;
            corners[c*3+1]=py+right.y*lx+up.y*ly;
            corners[c*3+2]=pz+right.z*lx+up.z*ly;
        }
    }

    private void project(float x,float y,float z,int c){
        double cx=viewProj.m00()*x+viewProj.m10()*y+viewProj.m20()*z+viewProj.m30();
        double cy=viewProj.m01()*x+viewProj.m11()*y+viewProj.m21()*z+viewProj.m31();
        double cz=viewProj.m02()*x+viewProj.m12()*y+viewProj.m22()*z+viewProj.m32();
        double cw=viewProj.m03()*x+viewProj.m13()*y+viewProj.m23()*z+viewProj.m33();
        float w=(float)cw;
        projected[c*3+3]=w;
        clipW[c]=w;
        if (w<=1e-5f) return;
        float nx=(float)(cx/w), ny=(float)(cy/w), nz=(float)(cz/w);
        projected[c*3]=(nx*0.5f+0.5f)*width;
        projected[c*3+1]=screenY(ny, height);
        projected[c*3+2]=nz;
    }

    /** Maps already-Y-flipped projection NDC to Canvas screen space, where Y is top-down. */
    static float screenY(float ndcY, float height){ return (ndcY * 0.5f + 0.5f) * height; }

    /** Corners are top-left, top-right, bottom-left, bottom-right; v0 is the texture top. */
    static void writeUv(float[] uv, float u0, float v0, float u1, float v1){
        uv[0]=u0; uv[1]=v0;
        uv[2]=u1; uv[3]=v0;
        uv[4]=u0; uv[5]=v1;
        uv[6]=u1; uv[7]=v1;
    }

    private static TextureBinding resolveBinding(Object src){
        if (src instanceof GpuImage) return null;
        Texture t=src instanceof TextureRegion r ? r.texture : (src instanceof Texture tx?tx:null);
        if (t==null||!FrameGpu.isInitialized()) return null;
        return FrameGpu.textures().binding(t);
    }

    public void destroy(){ batcher.destroy(); }
}

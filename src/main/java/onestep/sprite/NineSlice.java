package onestep.sprite;

import onestep.assets.Texture;
import onestep.gfx2d.Canvas;

/** Nine-patch image; borders stay fixed while the center stretches. */
public final class NineSlice {
    private final Texture texture;
    private final float l,r,t,b;

    private NineSlice(Texture texture,float l,float r,float t,float b){
        this.texture=texture; this.l=l;this.r=r;this.t=t;this.b=b;
    }

    public static NineSlice create(Texture tex,float left,float right,float top,float bottom){
        return new NineSlice(tex,left,right,top,bottom);
    }

    public void draw(Canvas canvas,float x,float y,float w,float h){
        if (canvas==null||texture==null) return;
        float iw=texture.width(), ih=texture.height();
        float cx0=l/iw,cx1=1f-r/iw,cy0=t/ih,cy1=1f-b/ih;
        float[] xs={x,x+l,x+w-r,x+w};
        float[] ys={y,y+t,y+h-b,y+h};
        float[] u={0,cx0,cx1,1};
        float[] v={0,cy0,cy1,1};
        for (int row=0;row<3;row++) for (int col=0;col<3;col++){
            float dx=xs[col],dy=ys[row],dw=xs[col+1]-xs[col],dh=ys[row+1]-ys[row];
            if (dw<=0||dh<=0) continue;
            float du0=u[col],du1=u[col+1],dv0=v[row],dv1=v[row+1];
            canvas.drawImageRegion(texture,du0*iw,dv0*ih,(du1-du0)*iw,(dv1-dv0)*ih,dx,dy,dw,dh);
        }
    }
}

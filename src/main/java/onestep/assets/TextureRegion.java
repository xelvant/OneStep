package onestep.assets;

public class TextureRegion {
    public final Texture texture;
    public float u0,v0,u1,v1;
    public boolean flipX, flipY;
    public TextureRegion(Texture t){ this(t,0,0,t.width(),t.height()); }
    public TextureRegion(Texture t,int x,int y,int w,int h){
        texture=t;
        if (t.width()>0 && t.height()>0){ u0=x/(float)t.width(); v0=y/(float)t.height(); u1=(x+w)/(float)t.width(); v1=(y+h)/(float)t.height(); }
        else { u0=0;v0=0;u1=1;v1=1; }
    }
    public TextureRegion flipX(){ flipX=!flipX; return this; }
    public TextureRegion flipY(){ flipY=!flipY; return this; }
    public TextureRegion sub(int x,int y,int w,int h){ return new TextureRegion(texture, x,y,w,h); }
    public Texture getTexture(){ return texture; }
}

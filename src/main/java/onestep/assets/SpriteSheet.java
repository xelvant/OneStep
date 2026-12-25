package onestep.assets;

public class SpriteSheet {
    private final Texture texture;
    private final int tileW, tileH;
    private final int cols, rows;
    public SpriteSheet(Texture t, int tw, int th){
        texture=t; tileW=tw; tileH=th;
        cols = t.width()/Math.max(1,tw);
        rows = t.height()/Math.max(1,th);
    }
    public Texture texture(){ return texture; }
    public int frameWidth(){ return tileW; }
    public int frameHeight(){ return tileH; }
    public int frameCount(){ return cols*rows; }
    public TextureRegion frame(int i){
        int c = i % Math.max(1,cols);
        int r = i / Math.max(1,cols);
        return frame(c,r);
    }
    public TextureRegion frame(int col,int row){
        return texture.region(col*tileW, row*tileH, tileW, tileH);
    }
    public void grid(int c,int r){}
    public Object animation(String name){ return null; }
}
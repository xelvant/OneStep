package onestep.math;

public final class Rect {
    public int x,y,w,h;
    public Rect(){ this(0,0,0,0); }
    public Rect(int x,int y,int w,int h){ this.x=x;this.y=y;this.w=w;this.h=h; }
    public boolean contains(int px,int py){ return px>=x && py>=y && px<x+w && py<y+h; }
    public Rect union(Rect o){ int x1=Math.min(x,o.x), y1=Math.min(y,o.y); int x2=Math.max(x+w,o.x+o.w), y2=Math.max(y+h,o.y+o.h); return new Rect(x1,y1,x2-x1,y2-y1); }
}
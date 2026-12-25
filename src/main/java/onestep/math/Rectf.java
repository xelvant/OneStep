package onestep.math;

public final class Rectf {
    public float x,y,w,h;
    public Rectf(){ this(0,0,0,0); }
    public Rectf(float x,float y,float w,float h){ this.x=x;this.y=y;this.w=w;this.h=h; }
    public boolean contains(float px,float py){ return px>=x && py>=y && px<x+w && py<y+h; }
}
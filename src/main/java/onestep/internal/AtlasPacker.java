package onestep.internal;

import java.util.*;

public class AtlasPacker {
    public static class Rect { public int x,y,w,h; public Rect(int w,int h){this.w=w;this.h=h;} }
    public static class Packed { public final Rect r; public final int padding; public Packed(Rect r,int p){this.r=r;this.padding=p;} }

    private final int width, height, padding;
    private int cursorX=0, cursorY=0, rowHeight=0;

    public AtlasPacker(int w,int h,int padding){ this.width=w; this.height=h; this.padding=padding; }

    public synchronized Packed pack(int w,int h){
        int pw = w + padding*2;
        int ph = h + padding*2;
        if (cursorX + pw > width){ cursorX=0; cursorY += rowHeight; rowHeight=0; }
        if (cursorY + ph > height) return null;
        Rect r = new Rect(pw, ph);
        r.x = cursorX + padding;
        r.y = cursorY + padding;
        cursorX += pw;
        rowHeight = Math.max(rowHeight, ph);
        return new Packed(r, padding);
    }
    public int width(){ return width; }
    public int height(){ return height; }
    public int padding(){ return padding; }
}
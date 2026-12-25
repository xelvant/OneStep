package onestep.math;

public final class Color {
    public float r,g,b,a;
    public Color(){ this(0,0,0,1); }
    public Color(float r,float g,float b){ this(r,g,b,1); }
    public Color(float r,float g,float b,float a){ this.r=r;this.g=g;this.b=b;this.a=a; }
    public Color set(float nr,float ng,float nb,float na){ r=nr;g=ng;b=nb;a=na; return this; }
    public Color set(Color o){ return set(o.r,o.g,o.b,o.a); }
    public static Color rgb(float r,float g,float b){ return new Color(r,g,b,1); }
    public static Color rgba(float r,float g,float b,float a){ return new Color(r,g,b,a); }
    public static Color hex(String h){
        String s=h.replace("#","");
        int v=Integer.parseInt(s,16);
        if (s.length()<=6) return new Color(((v>>16)&255)/255f, ((v>>8)&255)/255f, (v&255)/255f,1);
        return new Color(((v>>24)&255)/255f,((v>>16)&255)/255f,((v>>8)&255)/255f,(v&255)/255f);
    }
    public static Color hsv(float h,float s,float v){
        // simple
        float c=v*s; float x=c*(1-Math.abs((h/60f)%2-1)); float m=v-c;
        float r=0,g=0,b=0;
        if (h<60){r=c;g=x;}
        else if (h<120){r=x;g=c;}
        else if (h<180){g=c;b=x;}
        else if (h<240){g=x;b=c;}
        else if (h<300){r=x;b=c;}
        else {r=c;b=x;}
        return new Color(r+m,g+m,b+m,1);
    }
    public Color lerp(Color o,float t){ return new Color(Mathf.lerp(r,o.r,t),Mathf.lerp(g,o.g,t),Mathf.lerp(b,o.b,t),Mathf.lerp(a,o.a,t)); }
    public Color mul(float s){ return new Color(r*s,g*s,b*s,a*s); }
    public Color mul(Color o){ return new Color(r*o.r,g*o.g,b*o.b,a*o.a); }
    public Color withAlpha(float a){ return new Color(r,g,b,a); }
    public Color toLinear(){ return new Color((float)Math.pow(r,2.2f),(float)Math.pow(g,2.2f),(float)Math.pow(b,2.2f),a); }
    public Color toSrgb(){ return new Color((float)Math.pow(r,1/2.2f),(float)Math.pow(g,1/2.2f),(float)Math.pow(b,1/2.2f),a); }
    public Color premultiply(){ return new Color(r*a,g*a,b*a,a); }
    public static final Color WHITE = new Color(1,1,1,1);
    public static final Color BLACK = new Color(0,0,0,1);
    public static final Color RED = new Color(1,0,0,1);
    public static final Color GREEN = new Color(0,1,0,1);
    public static final Color BLUE = new Color(0,0,1,1);
    public static final Color PINK = new Color(1,0,1,1);
    public static class Palette {
        public static Palette load(String path){ return new Palette(); }
        public Color sample(float t){ return Color.WHITE; }
    }
    public boolean equals(Object o){ if(!(o instanceof Color))return false; Color c=(Color)o; return Float.compare(r,c.r)==0&&Float.compare(g,c.g)==0&&Float.compare(b,c.b)==0&&Float.compare(a,c.a)==0; }
    public int hashCode(){ return Float.hashCode(r)*31+Float.hashCode(g)*31+Float.hashCode(b)*31+Float.hashCode(a); }
    public String toString(){ return "Color("+r+","+g+","+b+","+a+")"; }
}
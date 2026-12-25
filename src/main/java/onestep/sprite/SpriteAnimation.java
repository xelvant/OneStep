package onestep.sprite;

import onestep.assets.SpriteSheet;

import java.util.HashMap;
import java.util.Map;

/** Frame range and playback rules. No texture work happens here. */
public final class SpriteAnimation {
    public final String name;
    private int from, to;
    private float fps = 12f;
    private boolean loop = true, pingPong;
    private final Map<Integer,String> events = new HashMap<>();

    private SpriteAnimation(String name){ this.name=name; this.to=name==null?0:name.length(); }

    public static SpriteAnimation create(String name){ return new SpriteAnimation(name); }

    public static SpriteAnimation fromSheet(SpriteSheet sheet, String tagName){
        SpriteAnimation a=create(tagName);
        if (sheet!=null) a.frames(0,Math.max(0,sheet.frameCount()-1));
        return a;
    }

    public SpriteAnimation frames(int from,int to){ this.from=from; this.to=Math.max(from,to); return this; }
    public SpriteAnimation fps(float n){ this.fps=Math.max(0.001f,n); return this; }
    public SpriteAnimation loop(boolean b){ this.loop=b; return this; }
    public SpriteAnimation pingPong(boolean b){ this.pingPong=b; return this; }
    public SpriteAnimation events(int frame,String name){ events.put(frame,name); return this; }

    public int from(){ return from; }
    public int to(){ return to; }
    public float fps(){ return fps; }
    public boolean loop(){ return loop; }
    public boolean pingPong(){ return pingPong; }
    public String event(int frame){ return events.get(frame); }
    public float duration(){ return (to-from+1)/fps; }
}

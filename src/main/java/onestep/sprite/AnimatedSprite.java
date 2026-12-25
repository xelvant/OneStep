package onestep.sprite;

import onestep.assets.SpriteSheet;

import java.util.HashMap;
import java.util.Map;

/** Small state machine around {@link SpriteAnimation}. */
public final class AnimatedSprite {
    private final SpriteSheet sheet;
    private final Map<String,SpriteAnimation> animations = new HashMap<>();
    private final Map<String,String[]> transitions = new HashMap<>();
    private String state;
    private float time;
    private boolean finished;
    private Runnable onFinish;

    private AnimatedSprite(SpriteSheet sheet){ this.sheet=sheet; }

    public static AnimatedSprite create(SpriteSheet sheet){ return new AnimatedSprite(sheet); }

    public AnimatedSprite add(SpriteAnimation a){
        if (a!=null) animations.put(a.name,a);
        return this;
    }
    public AnimatedSprite state(String name){
        if (!name.equals(state)){ state=name; time=0; finished=false; }
        return this;
    }
    public AnimatedSprite transition(String from,String to,java.util.function.BooleanSupplier condition){
        transitions.put(from,new String[]{to});
        pending.put(from,condition);
        return this;
    }
    private final Map<String,java.util.function.BooleanSupplier> pending = new HashMap<>();

    public AnimatedSprite update(float dt){
        if (state==null) return this;
        SpriteAnimation a=animations.get(state);
        if (a==null) return this;
        java.util.function.BooleanSupplier cond=pending.get(state);
        if (cond!=null && cond.getAsBoolean()){
            String[] t=transitions.get(state);
            if (t!=null){ state=t[0]; time=0; finished=false; a=animations.get(state); if (a==null) return this; }
        }
        time+=dt;
        float dur=a.duration();
        if (time>=dur){
            if (a.loop()) time%=dur;
            else { time=dur; if (!finished){ finished=true; if (onFinish!=null) onFinish.run(); } }
        }
        return this;
    }

    public AnimatedSprite onFinish(Runnable cb){ onFinish=cb; return this; }
    public int frame(){
        SpriteAnimation a=state==null?null:animations.get(state);
        if (a==null||sheet==null) return 0;
        int count=Math.max(1,a.to()-a.from()+1);
        int f=(int)(time*a.fps())%count;
        if (a.pingPong() && (int)(time*a.fps())/count%2==1) f=count-1-f;
        return Math.min(sheet.frameCount()-1,a.from()+f);
    }
    public String state(){ return state; }
    public boolean finished(){ return finished; }
}

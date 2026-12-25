package onestep.util;

import java.util.*;
import onestep.core.Time;

public class Scheduler {
    public static class Task { public Runnable cb; public float remaining; public float interval; public boolean repeat; public boolean cancelled; }
    private static final List<Task> tasks = new ArrayList<>();
    public static void clear(){ tasks.clear(); }
    public static Task after(float sec, Runnable cb){ Task t=new Task(); t.cb=cb; t.remaining=sec; t.repeat=false; tasks.add(t); return t; }
    public static Task every(float sec, Runnable cb){ Task t=new Task(); t.cb=cb; t.remaining=sec; t.interval=sec; t.repeat=true; tasks.add(t); return t; }
    public static void cooldown(float sec, Runnable cb){ after(sec, cb); }
    public static void cancel(Task t){ t.cancelled=true; }
    public static void update(float dt){
        Iterator<Task> it = tasks.iterator();
        while (it.hasNext()){
            Task t = it.next();
            if (t.cancelled){ it.remove(); continue; }
            t.remaining -= dt;
            while (t.remaining <= 0 && !t.cancelled){
                try { t.cb.run(); } catch (Throwable e){ onestep.core.Log.error("scheduler", e); }
                if (t.repeat){ t.remaining += (t.interval>0?t.interval:0.001f); }
                else { t.remaining = Float.POSITIVE_INFINITY; it.remove(); break; }
                if (!t.repeat) break;
            }
        }
    }
}
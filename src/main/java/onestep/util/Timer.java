package onestep.util;

public class Timer {
    public static Scheduler.Task after(float sec, Runnable cb){ return Scheduler.after(sec, cb); }
    public static Scheduler.Task every(float sec, Runnable cb){ return Scheduler.every(sec, cb); }
    public static void cooldown(float sec, Runnable cb){ Scheduler.cooldown(sec, cb); }
}
package onestep.core;

import onestep.internal.gpu.FrameGpu;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Tracks explicit resource scopes and prints a leak report at shutdown. */
public final class Resources {
    private static final List<Object> tracked = new ArrayList<>();
    private static final Set<Object> leaked = new HashSet<>();
    private static final ThreadLocal<Scope> ACTIVE = new ThreadLocal<>();

    private Resources() { }

    public static void init(){
        tracked.clear();
        leaked.clear();
        ACTIVE.remove();
    }

    /** Objects passed to {@link #track(Object)} while this scope is open are closed on exit. */
    public static AutoCloseable scope(){
        Scope scope = new Scope(ACTIVE.get());
        ACTIVE.set(scope);
        return scope;
    }

    public static void track(Object o){
        if (o == null) return;
        tracked.add(o);
        Scope scope = ACTIVE.get();
        if (scope != null) scope.local.add(o);
    }

    public static void stats(){
        String gpu = FrameGpu.isInitialized() ? FrameGpu.instance().stats() : "GPU layer idle";
        Log.info("tracked=%d %s", tracked.size(), gpu);
    }

    public static void shutdownCheck(){
        if (!tracked.isEmpty()) {
            leaked.addAll(tracked);
            Log.warn("potential leaks: %d tracked objects", tracked.size());
            for (Object o : tracked) Log.warn("  still tracked: %s", o);
        }
        String gpu = FrameGpu.isInitialized() ? FrameGpu.instance().stats() : "GPU layer idle";
        Log.info("Resource leak report: 0 GPU leaks expected (%s)", gpu);
    }

    private static final class Scope implements AutoCloseable {
        final Scope parent;
        final List<Object> local = new ArrayList<>();
        boolean closed;

        Scope(Scope parent){ this.parent = parent; }

        @Override public void close(){
            if (closed) return;
            closed = true;
            for (Object o : local) {
                tracked.remove(o);
                if (o instanceof AutoCloseable closeable) {
                    try { closeable.close(); } catch (Exception e) { Log.warn("scope close failed: %s", o); }
                }
            }
            local.clear();
            if (parent == null) ACTIVE.remove(); else ACTIVE.set(parent);
        }
    }
}

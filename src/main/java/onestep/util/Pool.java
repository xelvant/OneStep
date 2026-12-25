package onestep.util;

import java.util.*;
import java.util.function.Supplier;
import java.util.function.Consumer;

public class Pool<T> {
    private final Supplier<T> factory;
    private final Consumer<T> reset;
    private final int max;
    private final Deque<T> free = new ArrayDeque<>();
    private int created = 0;
    public Pool(Supplier<T> factory, Consumer<T> reset, int max){ this.factory=factory; this.reset=reset; this.max=max; }
    public static <T> Pool<T> of(Supplier<T> f, Consumer<T> r, int max){ return new Pool<>(f,r,max); }
    public T acquire(){ if (!free.isEmpty()) return free.pop(); created++; return factory.get(); }
    public void release(T obj){ if (reset!=null) reset.accept(obj); if (free.size() < max) free.push(obj); }
    public void prewarm(int n){ for (int i=0;i<n;i++) free.push(factory.get()); }
}
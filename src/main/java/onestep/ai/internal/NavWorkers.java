package onestep.ai.internal;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/** Shared daemon workers for nav baking and path searches. */
public final class NavWorkers {
    private static final AtomicInteger ID = new AtomicInteger();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(
            Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())),
            (ThreadFactory) r -> {
                Thread t = new Thread(r, "onestep-nav-" + ID.incrementAndGet());
                t.setDaemon(true);
                return t;
            });

    private NavWorkers() { }

    public static ExecutorService pool() { return POOL; }
}

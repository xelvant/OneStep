package onestep.internal.gpu;

import java.util.ArrayDeque;
import java.util.function.ToLongFunction;

/**
 * FIFO of uploads that do not fit in the current frame's staging budget. Kept free of
 * Vulkan types so the queueing policy can be tested headlessly. Oversized items are
 * handled by StagingRing with a dedicated one-off buffer; they are never dropped.
 */
public final class FrameBudgetQueue<T> implements Iterable<T> {
    private final ArrayDeque<T> items = new ArrayDeque<>();
    private final ToLongFunction<T> sizeOf;
    private long bytes;

    public FrameBudgetQueue(ToLongFunction<T> sizeOf){ this.sizeOf = sizeOf; }

    public void add(T item){
        if (item == null) return;
        bytes += sizeOf.applyAsLong(item);
        items.add(item);
    }

    public T peek(){ return items.peek(); }
    public T poll(){
        T item = items.poll();
        if (item != null) bytes -= sizeOf.applyAsLong(item);
        return item;
    }
    public boolean isEmpty(){ return items.isEmpty(); }
    public int size(){ return items.size(); }
    public long bytes(){ return bytes; }
    public void clear(){ items.clear(); bytes = 0; }

    @Override public java.util.Iterator<T> iterator(){ return items.iterator(); }

    /** True if the head can be uploaded within {@code remaining} bytes. */
    public boolean headFits(long remaining){
        return !items.isEmpty() && sizeOf.applyAsLong(items.peek()) <= remaining;
    }
}

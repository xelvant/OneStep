package onestep.util;

import java.util.*;
import java.util.function.Consumer;

public class EventBus {
    private static final Map<Class<?>, List<Consumer<Object>>> listeners = new HashMap<>();
    public static <T> void on(Class<T> type, Consumer<T> cb){
        listeners.computeIfAbsent(type, k->new ArrayList<>()).add((Consumer<Object>) (Object) cb);
    }
    public static void once(Class<?> type, Consumer<Object> cb){
        List<Consumer<Object>> l = new ArrayList<>();
        Consumer<Object>[] wrapper = new Consumer[1];
        wrapper[0] = (e) -> { cb.accept(e); off(type, wrapper[0]); };
        onRaw(type, wrapper[0]);
    }
    private static void onRaw(Class<?> type, Consumer<Object> cb){
        listeners.computeIfAbsent(type, k->new ArrayList<>()).add(cb);
    }
    /** True when at least one listener is registered for the exact event class. */
    public static boolean hasListeners(Class<?> type){
        List<Consumer<Object>> ls = listeners.get(type);
        return ls != null && !ls.isEmpty();
    }
    public static void emit(Object event){
        List<Consumer<Object>> ls = listeners.get(event.getClass());
        if (ls != null) for (Consumer<Object> c : new ArrayList<>(ls)) c.accept(event);
    }
    public static void off(Class<?> type, Consumer<?> cb){
        List<Consumer<Object>> ls = listeners.get(type);
        if (ls != null) ls.remove(cb);
    }
}
package onestep.core;
public class Pool<T> extends onestep.util.Pool<T> {
    public Pool(java.util.function.Supplier<T> f, java.util.function.Consumer<T> r, int max){ super(f,r,max); }
    public static <T> Pool<T> of(java.util.function.Supplier<T> f, java.util.function.Consumer<T> r, int max){ return new Pool<>(f,r,max); }
}
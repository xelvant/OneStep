package onestep.gfx;

import onestep.math.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** Named entity factories. Prefabs are shared by value across scenes. */
public final class Prefab {
    private static final Map<String, Prefab> REGISTRY = new HashMap<>();

    private final String name;
    private final Function<Vec3, Entity> factory;

    private Prefab(String name, Function<Vec3, Entity> factory) {
        this.name = name;
        this.factory = factory;
    }

    public static Prefab define(String name, Function<Vec3, Entity> factory) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(factory, "factory");
        Prefab prefab = new Prefab(name, factory);
        REGISTRY.put(name, prefab);
        return prefab;
    }

    public static Entity spawn(String name, Vec3 position) {
        Prefab prefab = REGISTRY.get(name);
        if (prefab == null) throw new IllegalArgumentException("Unknown prefab: " + name);
        return prefab.spawn(position);
    }

    public static Prefab find(String name) { return REGISTRY.get(name); }
    public static void clear() { REGISTRY.clear(); }

    public String name() { return name; }

    public Entity spawn(Vec3 position) {
        Entity entity = factory.apply(position == null ? new Vec3() : position);
        if (entity == null) throw new IllegalStateException("Prefab " + name + " returned null");
        entity.prefab(name);
        return entity;
    }
}

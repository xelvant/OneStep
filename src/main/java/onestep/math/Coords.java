package onestep.math;

/** Converts between game space and engine space. The engine is already Y-up, right-handed, -Z forward;
 *  the projection Y flip is not part of world space, so this is currently identity. Single conversion point. */
public final class Coords {
    private Coords(){}
    public static Vec3 gameToEngine(Vec3 v){ return new Vec3(v); }
    public static Vec3 engineToGame(Vec3 v){ return new Vec3(v); }
    public static Vec3i gameToEngine(Vec3i v){ return new Vec3i(v); }
    public static Vec3i engineToGame(Vec3i v){ return new Vec3i(v); }
}
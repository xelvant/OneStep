package game.ecs;

/** Controls update cost, not appearance. A model can be instantiated as either kind. */
public enum EntityKind {
    /** Updated every frame via its updater callback. */
    LIVE,
    /** Never updated per-frame; only changes when explicitly moved/removed. */
    DEAD
}

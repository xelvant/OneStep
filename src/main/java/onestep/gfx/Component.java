package onestep.gfx;

/**
 * Marker interface for components stored on an {@link Entity}.
 *
 * <p>Components are plain data plus optional lifecycle methods. They are discovered by
 * {@link Entity#get(Class)} using their concrete class, so a component type must be a
 * final class or otherwise stable runtime type.</p>
 */
public interface Component {
    /** Called once after the component is attached. */
    default void onAttach(Entity entity) { }
    /** Called once before the component is removed or its entity is destroyed. */
    default void onDetach(Entity entity) { }
    /** Optional per-frame update; never called after the entity is destroyed. */
    default void update(Entity entity, float dt) { }
    /** Optional fixed-step update. */
    default void fixedUpdate(Entity entity, float dt) { }
}

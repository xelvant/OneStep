package game.ecs;

import java.util.ArrayList;
import java.util.List;

/** A loaded asset (e.g. a BlockBench model). One Model can back many Entities. */
public final class Model {
    public final String id;
    public final AABB localBounds = new AABB();
    public final List<ModelPart> parts = new ArrayList<>();
    /** Texture file paths indexed by BlockBench texture variable (#0 -> index 0). */
    public final List<String> textures = new ArrayList<>();

    public Model(String id) {
        this.id = id;
    }

    public int textureCount() {
        return textures.size();
    }

    public void recomputeBounds() {
        localBounds.setEmpty();
        for (ModelPart p : parts) {
            if (p.bounds != null) localBounds.union(p.bounds);
        }
    }
}

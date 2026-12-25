package onestep.sprite;

import java.util.ArrayList;
import java.util.List;

/** Logical group for bulk visibility/layer changes. */
public final class SpriteGroup {
    private final List<Sprite> sprites = new ArrayList<>();
    private int layer;

    private SpriteGroup(){ }

    public static SpriteGroup create(Sprite... sprites){
        SpriteGroup g=new SpriteGroup();
        if (sprites!=null) for (Sprite s:sprites) if (s!=null) g.sprites.add(s);
        return g;
    }
    public SpriteGroup add(Sprite sprite){ if (sprite!=null) sprites.add(sprite); return this; }
    public SpriteGroup setLayer(int n){ layer=n; for (Sprite s:sprites) s.layer(n); return this; }
    public SpriteGroup hideAll(){ for (Sprite s:sprites) s.visible(false); return this; }
    public SpriteGroup showAll(){ for (Sprite s:sprites) s.visible(true); return this; }
    public int size(){ return sprites.size(); }
    public int layer(){ return layer; }
}

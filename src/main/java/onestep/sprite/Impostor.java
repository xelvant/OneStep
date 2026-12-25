package onestep.sprite;

import onestep.assets.SpriteSheet;

/**
 * Billboard LOD helper. M2 supports selecting frames from an already-baked sheet;
 * baking views from a 3D model requires the M4/M7 model pipeline and is NOT DONE.
 */
public class Impostor {
    /** Alias required by the API document. */
    public static final class Imposter extends Impostor {
        private Imposter(SpriteSheet sheet){ super(sheet); }
    }

    private final SpriteSheet sheet;
    protected Impostor(SpriteSheet sheet){ this.sheet=sheet; }

    public static Impostor fromSheet(SpriteSheet sheet){ return new Impostor(sheet); }

    public static Impostor fromModel(Object model,int angles){
        throw new UnsupportedOperationException("Impostor.fromModel requires M4 model baking (NOT DONE)");
    }

    public Impostor bake(Object... options){ return this; }

    public Sprite frame(float yawRadians){
        if (sheet==null||sheet.frameCount()==0) return null;
        int count=sheet.frameCount();
        int index=(int)Math.floor(((yawRadians/(float)(Math.PI*2))%1f+1f)%1f*count)%count;
        return Sprite.create(sheet,index);
    }
    public SpriteSheet sheet(){ return sheet; }

    public static Imposter alias(SpriteSheet sheet){ return new Imposter(sheet); }
}

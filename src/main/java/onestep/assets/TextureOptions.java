package onestep.assets;

public class TextureOptions {
    public enum Filter { NEAREST, LINEAR }
    public enum Wrap { REPEAT, CLAMP, MIRROR }
    // Default to pixel-art friendly sampling: crisp on resize/scale without needing
    // TextureOptions.pixelArt() on every load. Use .filter(Filter.LINEAR) / .mipmaps(true)
    // (or a dedicated preset) for smooth textures.
    public Filter filter = Filter.NEAREST;
    public Wrap wrap = Wrap.REPEAT;
    public boolean srgb = true;
    public boolean mipmaps = false;
    public float anisotropy = 1f;
    public boolean pixelArt = true;
    /**
     * Always allocate a dedicated image, even for textures small enough for a shared
     * atlas page. Imported model maps set this so every map in a material uses the
     * same canonical 0..1 UVs (the shared atlas packs different maps at different rects).
     */
    public boolean dedicated = false;

    public static TextureOptions pixelArt(){ TextureOptions t=new TextureOptions(); t.pixelArt=true; t.filter=Filter.NEAREST; t.mipmaps=false; return t; }
    public TextureOptions pixelArt(boolean b){
        pixelArt=b;
        if (b){ filter=Filter.NEAREST; mipmaps=false; }
        return this;
    }
    public TextureOptions filter(Filter f){ filter=f; return this; }
    public TextureOptions wrap(Wrap w){ wrap=w; return this; }
    public TextureOptions srgb(boolean b){ srgb=b; return this; }
    public TextureOptions mipmaps(boolean b){ mipmaps=b; return this; }
    public TextureOptions anisotropy(float f){ anisotropy=f; return this; }
    public TextureOptions dedicated(boolean b){ dedicated=b; return this; }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof TextureOptions t)) return false;
        return filter == t.filter && wrap == t.wrap && srgb == t.srgb && mipmaps == t.mipmaps
                && pixelArt == t.pixelArt && dedicated == t.dedicated
                && Float.compare(anisotropy, t.anisotropy) == 0;
    }

    @Override public int hashCode() {
        int result = filter.hashCode();
        result = 31 * result + wrap.hashCode();
        result = 31 * result + Boolean.hashCode(srgb);
        result = 31 * result + Boolean.hashCode(mipmaps);
        result = 31 * result + Float.hashCode(anisotropy);
        result = 31 * result + Boolean.hashCode(pixelArt);
        result = 31 * result + Boolean.hashCode(dedicated);
        return result;
    }
}
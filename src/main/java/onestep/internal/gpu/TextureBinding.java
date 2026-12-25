package onestep.internal.gpu;

/** Stable GPU location of a texture. Exposed to the batcher/overlay (never to game code). */
public final class TextureBinding {
    public final TexturePage page;
    public final GpuImage image;
    public final int x, y, width, height;
    public final float u0, v0, u1, v1;
    public final int mipLevel;

    public TextureBinding(TexturePage page, GpuImage image, int x, int y,
                          int width, int height, float u0, float v0, float u1, float v1,
                          int mipLevel) {
        this.page = page;
        this.image = image;
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.u0 = u0;
        this.v0 = v0;
        this.u1 = u1;
        this.v1 = v1;
        this.mipLevel = mipLevel;
    }

    // Record-style accessors keep callers readable (the fields are also public).
    public TexturePage page(){ return page; }
    public GpuImage image(){ return image; }
    public int x(){ return x; }
    public int y(){ return y; }
    public int width(){ return width; }
    public int height(){ return height; }
    public float u0(){ return u0; }
    public float v0(){ return v0; }
    public float u1(){ return u1; }
    public float v1(){ return v1; }
    public int mipLevel(){ return mipLevel; }

    /** Same GPU slot/page, new image dimensions (used by hot reload). */
    public TextureBinding withSize(int newWidth, int newHeight, float u0, float v0, float u1, float v1,
                                   int newMipLevel) {
        return new TextureBinding(page, image, x, y, newWidth, newHeight,
                u0, v0, u1, v1, newMipLevel);
    }

    @Override public String toString() {
        return "TextureBinding{page=" + (page == null ? -1 : page.index())
                + ", image=" + image + ", rect=" + x + ',' + y + ' ' + width + 'x' + height + '}';
    }
}

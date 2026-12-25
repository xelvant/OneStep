package onestep.internal.gpu;

import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.VK10.*;

/** One RGBA8 atlas page, or a dedicated image for textures larger than 256 px. */
public final class TexturePage {
    private final TextureManager manager;
    private final int index;
    private final boolean dedicated;
    private final int size;
    private final GpuImage image;
    private int cursorX, cursorY, rowHeight;
    private int slots;
    /** Reusable texture rectangles (padding stored implicitly) from hot-reload growth. */
    private final List<int[]> freeSlots = new ArrayList<>();

    TexturePage(TextureManager manager, int index, boolean dedicated, int width, int height, int requestedMips) {
        this.manager = manager;
        this.index = index;
        this.dedicated = dedicated;
        this.size = Math.max(width, height);
        this.cursorX = dedicated ? 0 : AtlasMath.PADDING;
        this.cursorY = dedicated ? 0 : AtlasMath.PADDING;
        int mips = dedicated ? requestedMips : AtlasMath.ATLAS_MIP_LEVELS;
        this.image = GpuImage.create(manager.device(), manager.physicalDevice(), manager.allocator(),
                width, height, VK_FORMAT_R8G8B8A8_SRGB,
                VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
                mips, dedicated ? "dedicated-texture-" + index : "atlas-page-" + index);
    }

    /** Shelf allocator with padding. Returns null when the page is full. */
    public TextureBinding allocate(int width, int height, int requestedMips) {
        if (dedicated) {
            if (slots != 0 || width > image.width || height > image.height) return null;
            slots++;
            float[] uv = AtlasMath.safeUv(0, 0, width, height, image.width, image.height, 0);
            return new TextureBinding(this, image, 0, 0, width, height,
                    uv[0], uv[1], uv[2], uv[3], 0);
        }
        if (width > AtlasMath.ATLAS_THRESHOLD || height > AtlasMath.ATLAS_THRESHOLD) return null;

        // First reuse a slot released by a larger hot reload.
        for (int i = 0; i < freeSlots.size(); i++) {
            int[] slot = freeSlots.get(i);
            if (width <= slot[2] && height <= slot[3]) {
                freeSlots.remove(i);
                return bind(slot[0], slot[1], width, height, requestedMips);
            }
        }

        if (!AtlasMath.fitsPage(AtlasMath.PADDING, AtlasMath.PADDING, width, height,
                image.width, image.height)) return null;

        int x = cursorX, y = cursorY;
        if (!AtlasMath.fitsPage(x, y, width, height, image.width, image.height)) {
            x = AtlasMath.PADDING;
            y += rowHeight;
            cursorX = x;
            cursorY = y;
            rowHeight = 0;
        }
        if (!AtlasMath.fitsPage(x, y, width, height, image.width, image.height)) return null;
        cursorX = x + width + 2 * AtlasMath.PADDING;
        rowHeight = Math.max(rowHeight, height + 2 * AtlasMath.PADDING);
        return bind(x, y, width, height, requestedMips);
    }

    private TextureBinding bind(int x, int y, int width, int height, int requestedMips) {
        slots++;
        float[] uv = AtlasMath.safeUv(x, y, width, height, image.width, image.height, 0);
        int mips = Math.min(requestedMips, image.mipLevels);
        return new TextureBinding(this, image, x, y, width, height, uv[0], uv[1], uv[2], uv[3], mips);
    }

    /** Returns a slot to the free list when a reload needs a larger rectangle. */
    public void release(TextureBinding b) {
        if (b == null || b.page() != this) return;
        if (dedicated) {
            slots = 0;
            return;
        }
        slots = Math.max(0, slots - 1);
        freeSlots.add(new int[]{b.x(), b.y(), b.width(), b.height()});
    }

    public GpuImage image() { return image; }
    public int index() { return index; }
    public boolean isDedicated() { return dedicated; }
    public int size() { return size; }
    public int slots() { return slots; }
    public int freeSlots() { return freeSlots.size(); }
    public int padding() { return AtlasMath.PADDING; }

    void destroy() { image.destroy(); }

    @Override public String toString() {
        return "TexturePage{" + (dedicated ? "dedicated" : "atlas") + '#' + index
                + ", " + image.width + 'x' + image.height + ", slots=" + slots + '}';
    }
}

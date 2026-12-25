package onestep.assets;

import onestep.core.GameException;
import onestep.core.Log;
import onestep.internal.gpu.FrameGpu;
import onestep.internal.gpu.TextureBinding;
import onestep.io.IoLimits;
import onestep.io.Image;
import onestep.io.ImageIO2;

import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A CPU-side image plus its stable GPU binding. Pixels are copied into a managed heap
 * buffer, so callers can free decoder memory immediately. Changing the pixels marks the
 * texture dirty; the render thread uploads it into the same atlas slot/page on the next
 * frame, which is what makes hot reload stable for every {@link TextureRegion} and handle.
 */
public class Texture {
    private static final AtomicInteger NEXT_HANDLE = new AtomicInteger(1);

    private final String path;
    private final int handle = NEXT_HANDLE.getAndIncrement();
    private final TextureOptions options;
    private volatile int width, height;
    private volatile String format = "RGBA8";
    private volatile ByteBuffer pixels;
    private volatile boolean loaded;
    private volatile TextureBinding binding;

    /** Incremented on every pixel replacement so a stale background decode can back off. */
    private final AtomicInteger revision = new AtomicInteger();
    /** Streaming lifecycle owned by {@link TextureStreamer}; {@code STATE_NONE} for normal textures. */
    private final AtomicInteger streamState = new AtomicInteger(TextureStreamer.STATE_NONE);
    private volatile String streamSourcePath;
    private volatile String streamFailure;
    private volatile int streamInitialMax;
    private volatile int streamTargetMax;
    private volatile int streamSourceWidth;
    private volatile int streamSourceHeight;
    private volatile float streamDistance = TextureStreamer.DEFAULT_UPGRADE_DISTANCE;
    private volatile CompletableFuture<Texture> streamReady;

    public Texture(String path, TextureOptions opts){
        this.path = path;
        this.options = opts == null ? new TextureOptions() : opts;
    }

    public static Texture createSolid(onestep.math.Color c){
        Texture t = new Texture("solid", new TextureOptions());
        onestep.math.Color color = c == null ? onestep.math.Color.WHITE : c;
        ByteBuffer px = ByteBuffer.allocate(4);
        px.put((byte) Math.round(color.r * 255f))
          .put((byte) Math.round(color.g * 255f))
          .put((byte) Math.round(color.b * 255f))
          .put((byte) Math.round(color.a * 255f)).flip();
        t.setPixels(1, 1, px);
        return t;
    }

    public static Texture createDynamic(int w, int h){
        return Assets.fromPixels(w, h, ByteBuffer.allocate(Math.max(4, w * h * 4)));
    }

    public static Texture createGradient(){
        int size = 64;
        ByteBuffer px = ByteBuffer.allocate(size * size * 4);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                px.put((byte) (x * 255 / (size - 1)))
                  .put((byte) (y * 255 / (size - 1)))
                  .put((byte) 255).put((byte) 255);
            }
        }
        px.flip();
        return Assets.fromPixels(size, size, px);
    }

    public String path(){ return path; }
    public int width(){ return width; }
    public int height(){ return height; }
    public String format(){ return format; }
    public TextureOptions options(){ return options; }
    public boolean loaded(){ return loaded; }
    public ByteBuffer pixels(){ return pixels == null ? null : pixels.duplicate(); }

    /** Stable for the lifetime of this object, across atlas growth and hot reload. */
    public int handle(){ return handle; }
    public TextureBinding binding(){ return binding; }

    /** Called by TextureManager only. Never call from game code. */
    public void setBinding(TextureBinding binding){ this.binding = binding; }

    // ------------------------------------------------------------------ streaming API

    /** True when this texture was created by {@link Assets#streamTexture(String)}. */
    public boolean streaming(){ return streamState.get() != TextureStreamer.STATE_NONE; }

    /** One of {@link TextureStreamer}'s {@code STATE_*} values. */
    public int streamState(){ return streamState.get(); }

    /** Source path used for the initial decode and the optional full-resolution upgrade. */
    public String streamSourcePath(){ return streamSourcePath; }
    public int streamSourceWidth(){ return streamSourceWidth; }
    public int streamSourceHeight(){ return streamSourceHeight; }

    /** Largest dimension this texture is allowed to reach (source size capped at 2048). */
    public int streamTargetMax(){ return streamTargetMax; }

    /** Non-null when the last decode/upgrade failed; the low-resolution pixels stay usable. */
    public String streamFailure(){ return streamFailure; }

    /** Completes once the initial (capped) decode has been applied. */
    public CompletableFuture<Texture> streamReady(){
        CompletableFuture<Texture> ready = streamReady;
        return ready != null ? ready : CompletableFuture.completedFuture(this);
    }

    /**
     * Distance in world units below which {@link #streamUpgrade()} may fetch the larger
     * level. The default is {@link TextureStreamer#DEFAULT_UPGRADE_DISTANCE}.
     */
    public float streamDistance(){ return streamDistance; }
    public Texture streamDistance(float meters){
        streamDistance = Math.max(0f, meters);
        return this;
    }

    /** True when a larger upload is still possible and the camera is close enough. */
    public boolean shouldStreamUpgrade(float distance){
        return TextureStreamer.shouldUpgrade(this, distance);
    }

    /** Requests the full (2048-capped) level on a worker; GPU upload happens next frame. */
    public CompletableFuture<Texture> streamUpgrade(){
        return TextureStreamer.upgrade(this);
    }

    int revision(){ return revision.get(); }
    int streamInitialMax(){ return streamInitialMax; }
    boolean compareAndSetStreamState(int expect, int update){
        return streamState.compareAndSet(expect, update);
    }

    /** Called by {@link TextureStreamer} before its worker starts the initial decode. */
    void beginStream(String path, int initialMax, int targetMax, CompletableFuture<Texture> ready){
        streamSourcePath = path;
        streamInitialMax = Math.max(1, initialMax);
        streamTargetMax = Math.max(1, targetMax);
        streamReady = ready;
        streamFailure = null;
        streamState.set(TextureStreamer.STATE_LOADING);
    }

    /** Called by {@link TextureStreamer} after a decode, before the state is made ready. */
    void applyStreamed(int w, int h, ByteBuffer px, int sourceW, int sourceH){
        // The streamer owns this heap buffer; take it without another full-image copy.
        width = w;
        height = h;
        pixels = px;
        loaded = true;
        streamSourceWidth = sourceW;
        streamSourceHeight = sourceH;
        int sourceMax = Math.max(sourceW, sourceH);
        if (sourceMax > 0) streamTargetMax = Math.min(streamTargetMax, sourceMax);
        revision.incrementAndGet();
        markDirty();
    }

    void finishStream(int state, String failure){
        if (failure != null) streamFailure = failure;
        streamState.set(state);
    }

    /** Copies pixels into safe heap storage and schedules a GPU upload. */
    public void setPixels(int w, int h, ByteBuffer px){
        if (w <= 0 || h <= 0 || px == null) {
            width = w; height = h; pixels = null; loaded = false;
            revision.incrementAndGet();
            return;
        }
        int bytes = px.remaining();
        ByteBuffer copy = ByteBuffer.allocate(bytes);
        copy.put(px.duplicate());
        copy.flip();
        width = w; height = h; pixels = copy; loaded = true;
        revision.incrementAndGet();
        markDirty();
    }

    public void markLoaded(int w, int h){ width = w; height = h; loaded = true; }

    public void markDirty(){
        FrameGpu owner = FrameGpu.instance();
        if (owner != null) owner.markTextureDirty(this);
    }

    public enum Filter { NEAREST, LINEAR }
    public enum Wrap { REPEAT, CLAMP, MIRROR }
    public TextureRegion region(int x,int y,int w,int h){ return new TextureRegion(this,x,y,w,h); }

    /**
     * Splits the full image into a {@code columns x rows} grid, returned row-major
     * (left to right, then top to bottom). Cell edges are computed from the real
     * image size, so a non-divisible image still produces regions that cover every
     * pixel without gaps.
     */
    public TextureRegion[] split(int columns, int rows){
        TextureRegion[][] grid = splitGrid(columns, rows);
        TextureRegion[] flat = new TextureRegion[columns * rows];
        for (int r = 0; r < rows; r++) {
            System.arraycopy(grid[r], 0, flat, r * columns, columns);
        }
        return flat;
    }

    /** Two-dimensional form of {@link #split(int, int)}: indexed {@code [row][column]}. */
    public TextureRegion[][] splitGrid(int columns, int rows){
        requireGrid(columns, rows, width, height);
        int[] xs = cellEdges(width, columns);
        int[] ys = cellEdges(height, rows);
        TextureRegion[][] out = new TextureRegion[rows][columns];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < columns; c++) {
                out[r][c] = new TextureRegion(this, xs[c], ys[r],
                        xs[c + 1] - xs[c], ys[r + 1] - ys[r]);
            }
        }
        return out;
    }

    /**
     * Splits into fixed-size tiles starting at the image origin, returned row-major.
     * Unlike {@link #split(int, int)}, incomplete right/bottom remainders are ignored,
     * which is the usual behaviour for sprite sheets.
     */
    public TextureRegion[] splitTiles(int tileWidth, int tileHeight){
        TextureRegion[][] grid = splitTilesGrid(tileWidth, tileHeight);
        int cols = grid.length == 0 ? 0 : grid[0].length;
        TextureRegion[] flat = new TextureRegion[grid.length * cols];
        for (int r = 0; r < grid.length; r++) {
            System.arraycopy(grid[r], 0, flat, r * cols, cols);
        }
        return flat;
    }

    /** Two-dimensional form of {@link #splitTiles(int, int)}: indexed {@code [row][column]}. */
    public TextureRegion[][] splitTilesGrid(int tileWidth, int tileHeight){
        requireTiles(tileWidth, tileHeight, width, height);
        int cols = width / tileWidth, rows = height / tileHeight;
        TextureRegion[][] out = new TextureRegion[rows][cols];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                out[r][c] = new TextureRegion(this, c * tileWidth, r * tileHeight,
                        tileWidth, tileHeight);
            }
        }
        return out;
    }

    private static void requireGrid(int columns, int rows, int w, int h){
        if (w <= 0 || h <= 0) throw new IllegalArgumentException("Texture.split: image is not loaded");
        if (columns < 1 || columns > w || rows < 1 || rows > h) {
            throw new IllegalArgumentException("Texture.split: columns must be 1.." + w
                    + " and rows 1.." + h + " (got " + columns + "x" + rows + ")");
        }
    }

    private static void requireTiles(int tileWidth, int tileHeight, int w, int h){
        if (w <= 0 || h <= 0) throw new IllegalArgumentException("Texture.splitTiles: image is not loaded");
        if (tileWidth < 1 || tileWidth > w || tileHeight < 1 || tileHeight > h) {
            throw new IllegalArgumentException("Texture.splitTiles: tile must be 1x1.." + w + "x" + h
                    + " (got " + tileWidth + "x" + tileHeight + ")");
        }
    }

    /** Near-equal cell boundaries that cover {@code length} exactly. */
    private static int[] cellEdges(int length, int count){
        int[] edges = new int[count + 1];
        for (int i = 0; i <= count; i++) edges[i] = (int)(((long) i * length) / count);
        edges[count] = length;
        return edges;
    }

    public void setFilter(Filter f){ setFilter(TextureOptions.Filter.valueOf(f.name())); }
    public void setFilter(TextureOptions.Filter f){ if (options!=null) options.filter=f; markDirty(); }
    public void setWrap(Wrap w){ setWrap(TextureOptions.Wrap.valueOf(w.name())); }
    public void setWrap(TextureOptions.Wrap w){ if (options!=null) options.wrap=w; markDirty(); }
    public void generateMipmaps(){ if (options != null) options.mipmaps = true; markDirty(); }
    public void writePixels(ByteBuffer b){
        ByteBuffer target = pixels;
        if (target == null || b == null) return;
        if (b.remaining() > target.capacity()) {
            Log.warn("Texture.writePixels: %d bytes into %d byte texture", b.remaining(), target.capacity());
            return;
        }
        ByteBuffer src = b.duplicate();
        target.clear();
        target.put(src);
        target.flip();
        markDirty();
    }

    public void update(int x,int y,int w,int h, ByteBuffer data){
        ByteBuffer target = pixels;
        if (target == null || data == null) return;
        ByteBuffer srcData = data.duplicate();
        srcData.rewind();
        int minX = Math.max(0, x), minY = Math.max(0, y);
        int maxX = Math.min(width, x + w), maxY = Math.min(height, y + h);
        for (int row = minY; row < maxY; row++) {
            int srcRow = (row - minY) * w + (minX - x);
            int dstBase = (row * width + minX) * 4;
            for (int col = minX; col < maxX; col++) {
                int src = (srcRow + (col - minX)) * 4;
                if (src + 3 >= srcData.limit()) break;
                target.put(dstBase, srcData.get(src));
                target.put(dstBase + 1, srcData.get(src + 1));
                target.put(dstBase + 2, srcData.get(src + 2));
                target.put(dstBase + 3, srcData.get(src + 3));
                dstBase += 4;
            }
        }
        markDirty();
    }

    /** Blocking fenced GPU readback; falls back to the CPU copy before the first upload. */
    public ByteBuffer readPixels(){
        FrameGpu owner = FrameGpu.instance();
        if (owner != null && binding != null) return owner.readPixelsBlocking(this);
        return pixels();
    }

    /** Async fenced GPU readback, completed once the submitting frame's fence is waited on. */
    public CompletableFuture<ByteBuffer> readPixelsAsync(){
        FrameGpu owner = FrameGpu.instance();
        if (owner == null || binding == null) {
            return CompletableFuture.completedFuture(pixels());
        }
        return owner.readPixelsAsync(this);
    }

    @Override public String toString(){ return "Texture{" + path + ", " + width + 'x' + height + ", handle=" + handle + '}'; }

    // ------------------------------------------------------------------ export (additive M7 API)
    // These methods only read pixels; the existing upload logic above is unchanged.

    /** Saves using the path extension (png, jpg/jpeg, bmp, tga, hdr). */
    public void save(Path path){
        if (path == null) throw new GameException("texture.save: null path");
        ImageIO2.save(toImage(), path);
    }

    /** Saves using the path extension (png, jpg/jpeg, bmp, tga, hdr). */
    public void save(String path){
        if (path == null) throw new GameException("texture.save: null path");
        save(Path.of(path));
    }

    public void saveAsPng(Path path){ saveWithFormat(path, "png", 0f); }
    public void saveAsPng(String path){ saveAsPng(Path.of(path)); }

    /** Writes JPEG with the default quality 0.9. */
    public void saveAsJpg(Path path){ saveAsJpg(path, 0.9f); }
    public void saveAsJpg(String path){ saveAsJpg(path == null ? null : Path.of(path)); }

    /** JPEG quality is clamped to 0..1 by ImageIO2. */
    public void saveAsJpg(Path path, float quality){ saveWithFormat(path, "jpg", quality); }
    public void saveAsJpg(String path, float quality){ saveAsJpg(Path.of(path), quality); }

    /** Writes a Radiance RGBE (.hdr) image; linear light is derived from the sRGB pixels. */
    public void saveAsHdr(Path path){ saveWithFormat(path, "hdr", 0f); }
    public void saveAsHdr(String path){ saveAsHdr(Path.of(path)); }

    /** KTX2 compression requires a GPU encoder and is NOT DONE in this build. */
    public void saveAsKtx2(Path path){
        throw new GameException((path == null ? "texture" : path)
                + ": saveAsKtx2 NOT DONE (no KTX2/basis encoder in this build)");
    }

    /** KTX2 compression requires a GPU encoder and is NOT DONE in this build. */
    public void saveAsKtx2(String path){ saveAsKtx2(path == null ? null : Path.of(path)); }

    /** KTX2 decompression requires a GPU transcoder and is NOT DONE in this build. */
    public static Texture fromKtx2(Path path){
        throw new GameException((path == null ? "texture" : path)
                + ": fromKtx2 NOT DONE (no KTX2/basis transcoder in this build)");
    }

    /** KTX2 decompression requires a GPU transcoder and is NOT DONE in this build. */
    public static Texture fromKtx2(String path){ return fromKtx2(path == null ? null : Path.of(path)); }

    /** Loads an uncompressed 24/32-bit DDS; block-compressed BCn formats are NOT DONE. */
    public static Texture fromDds(Path path){
        if (path == null) throw new GameException("texture.fromDds: null path");
        String source = path.toString();
        try (java.io.InputStream in = Files.newInputStream(path)) {
            return fromDds(ImageIO2.readAllBounded(in, source), source);
        } catch (GameException e) {
            throw e;
        } catch (java.io.IOException e) {
            throw new GameException(source + ": cannot read DDS file", e);
        }
    }

    /** Loads an uncompressed 24/32-bit DDS; block-compressed BCn formats are NOT DONE. */
    public static Texture fromDds(String path){
        if (path == null) throw new GameException("texture.fromDds: null path");
        return fromDds(Path.of(path));
    }

    private void saveWithFormat(Path path, String format, float quality){
        if (path == null) throw new GameException("texture.save: null path");
        Image image = toImage();
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            try (OutputStream out = Files.newOutputStream(path)) {
                if ("jpg".equals(format)) ImageIO2.saveJpg(image, out, quality);
                else ImageIO2.save(image, out, format);
            }
        } catch (GameException e) {
            throw e;
        } catch (java.io.IOException e) {
            throw new GameException(path + ": cannot write " + format + " image", e);
        }
    }

    /** Blocking CPU readback, converted from GPU bottom-up rows to top-down RGBA. */
    private Image toImage(){
        int w = width(), h = height();
        if (!loaded() || w <= 0 || h <= 0) {
            throw new GameException((path == null ? "texture" : path) + ": no pixels to save");
        }
        IoLimits.checkDimension(w, h, path == null ? "texture" : path);
        long expected = (long) w * h * 4L;
        IoLimits.checkBytes(expected, path == null ? "texture" : path);
        boolean flipY = binding != null; // GPU readback rows are bottom-up; CPU pixels are top-down.
        ByteBuffer readback = readPixels();
        if (readback == null) {
            throw new GameException((path == null ? "texture" : path) + ": pixel readback returned null");
        }
        if (readback.remaining() < expected) {
            throw new GameException((path == null ? "texture" : path) + ": short pixel readback "
                    + readback.remaining() + "/" + expected);
        }
        byte[] bytes = new byte[(int) expected];
        readback.duplicate().get(bytes);
        return Image.fromRgba(w, h, bytes, flipY, path == null ? "texture" : path);
    }

    private static Texture fromDds(byte[] bytes, String source){
        if (bytes.length < 128) throw new GameException(source + ": truncated DDS header");
        if (bytes[0] != 'D' || bytes[1] != 'D' || bytes[2] != 'S' || bytes[3] == 0) {
            throw new GameException(source + ": not a DDS file (bad magic)");
        }
        onestep.io.ByteReader r = onestep.io.ByteReader.of(bytes, source);
        if (r.readInt() != 0x20534444) throw new GameException(source + ": invalid DDS magic");
        if (r.readInt() != 124) throw new GameException(source + ": invalid DDS header size");
        int flags = r.readInt();
        int h = r.readInt(), w = r.readInt();
        int pitch = r.readInt();
        r.skip(52); // depth, mipMapCount and reserved[11] up to the pixel format at 76
        IoLimits.checkDimension(w, h, source);
        long needed = (long) w * h * 4L;
        IoLimits.checkBytes(needed, source);
        if ((flags & 0x1000) == 0) throw new GameException(source + ": DDS has no pixel format");
        if (r.readInt() != 32) throw new GameException(source + ": invalid DDS pixel format size");
        int pfFlags = r.readInt();
        byte[] fourCC = r.readBytes(4);
        String compression = new String(fourCC, StandardCharsets.US_ASCII).trim();
        if ((pfFlags & 0x4) != 0) {
            throw new GameException(source + ": DDS compression " + compression + " (BCn) is NOT DONE");
        }
        if ((pfFlags & 0x40) == 0) throw new GameException(source + ": unsupported DDS pixel format flags " + pfFlags);
        int bitCount = r.readInt();
        if (bitCount != 24 && bitCount != 32) {
            throw new GameException(source + ": unsupported DDS bit count " + bitCount);
        }
        int rMask = r.readInt(), gMask = r.readInt(), bMask = r.readInt(), aMask = r.readInt();
        if (rMask == 0 || gMask == 0 || bMask == 0) throw new GameException(source + ": invalid DDS channel masks");
        int pixelBytes = bitCount / 8;
        int stride = pitch > 0 ? pitch : w * pixelBytes;
        if (stride < w * pixelBytes) throw new GameException(source + ": invalid DDS pitch " + stride);
        long required = 128L + (long) (h - 1) * stride + (long) w * pixelBytes;
        if (required > bytes.length) {
            throw new GameException(source + ": truncated DDS pixel data " + bytes.length + "/" + required);
        }
        byte[] rgba = new byte[(int) needed];
        for (int y = 0; y < h; y++) {
            int row = 128 + y * stride;
            for (int x = 0; x < w; x++) {
                int p = row + x * pixelBytes;
                int value = (bytes[p] & 255) | ((bytes[p + 1] & 255) << 8)
                        | ((bytes[p + 2] & 255) << 16);
                if (pixelBytes == 4) value |= (bytes[p + 3] & 255) << 24;
                int o = (y * w + x) * 4;
                rgba[o] = (byte) maskChannel(rMask, value, source);
                rgba[o + 1] = (byte) maskChannel(gMask, value, source);
                rgba[o + 2] = (byte) maskChannel(bMask, value, source);
                rgba[o + 3] = (byte) (aMask == 0 ? 255 : maskChannel(aMask, value, source));
            }
        }
        Texture texture = new Texture(source, new TextureOptions());
        texture.setPixels(w, h, ByteBuffer.wrap(rgba));
        return texture;
    }

    private static int maskChannel(int mask, int value, String source){
        if (mask == 0) return 255;
        int bits = Integer.bitCount(mask);
        if (bits <= 0 || bits > 8) throw new GameException(source + ": invalid DDS channel mask " + mask);
        int max = (1 << bits) - 1;
        return ((value & mask) >>> Integer.numberOfTrailingZeros(mask)) * 255 / max;
    }
}

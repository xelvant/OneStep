package onestep.assets;

import onestep.audio.Audio;
import onestep.audio.AudioIO;
import onestep.audio.Music;
import onestep.audio.Sound;
import onestep.core.Game;
import onestep.core.Log;
import core.Loader;
import onestep.internal.audio.Mp3Decoder;
import onestep.internal.audio.OggDecoder;
import onestep.internal.audio.Pcm;
import onestep.internal.audio.WavDecoder;
import onestep.internal.gpu.FrameGpu;
import onestep.io.IO;
import onestep.io.IoPaths;
import onestep.io.Zip;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.function.BiFunction;
import java.util.function.Consumer;

public final class Assets {
    private static volatile String root = "src/main/resources";
    private static final Map<String, Texture> cache = new ConcurrentHashMap<>();
    private static final Map<String, Sound> soundCache = new ConcurrentHashMap<>();
    private static final Map<String, Music> musicCache = new ConcurrentHashMap<>();
    private static final List<Texture> tracked = new CopyOnWriteArrayList<>();
    private static volatile boolean hotReload = false;
    private static volatile Thread watcher;
    /** Last mounted entry wins, matching mod-override semantics. */
    private static final List<Mount> mounts = new CopyOnWriteArrayList<>();

    private record Mount(Path folder, Map<String, byte[]> zip, String label) {
        byte[] read(String relative) {
            if (folder != null) {
                try {
                    Path file = IoPaths.resolveUnder(folder, relative, label);
                    return java.nio.file.Files.isRegularFile(file) ? java.nio.file.Files.readAllBytes(file) : null;
                } catch (Exception e) {
                    return null;
                }
            }
            byte[] bytes = zip == null ? null : zip.get(relative);
            return bytes == null ? null : bytes.clone();
        }
        boolean has(String relative) {
            if (folder != null) {
                try {
                    Path file = IoPaths.resolveUnder(folder, relative, label);
                    return java.nio.file.Files.isRegularFile(file);
                } catch (Exception e) {
                    return false;
                }
            }
            return zip != null && zip.containsKey(relative);
        }
    }

    public static void init(ConfigHolder c){ if (c!=null && c.assetRoot!=null) root=c.assetRoot; }
    public static class ConfigHolder { public String assetRoot; }

    public static void root(String path){ if (path != null) root = path; }
    public static String root(){ return root; }

    /**
     * Resolves a user-facing asset path against {@link #root()} when necessary.
     * Direct classpath/file paths keep working, so existing games are unaffected.
     */
    public static String resolve(String path) {
        if (path == null || path.isBlank()) return path;
        try { if (Path.of(path).isAbsolute()) return path; } catch (Exception ignored) { }
        if (existsDirect(path)) return path;
        if (root == null || root.isBlank()) return path;

        String base = root.replace('\\', '/');
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        String relative = path.startsWith("/") ? path.substring(1) : path;

        String fileCandidate = base + "/" + relative;
        if (existsDirect(fileCandidate)) return fileCandidate;

        // "resources/test_only" and "src/main/resources/test_only" both mean the
        // classpath folder "test_only" when running from the project root.
        int marker = base.lastIndexOf("resources/");
        if (marker >= 0) {
            String suffix = base.substring(marker + "resources/".length());
            String classpathCandidate = suffix.isEmpty() ? relative : suffix + "/" + relative;
            if (existsDirect(classpathCandidate)) return classpathCandidate;
        } else if (base.equals("resources")) {
            if (existsDirect(relative)) return relative;
        }

        // A bare "resources/..." root is relative to src/main in this project.
        if (!base.startsWith("src/main/")) {
            String sourceCandidate = "src/main/" + base + "/" + relative;
            if (existsDirect(sourceCandidate)) return sourceCandidate;
        }
        return path;
    }

    private static boolean existsDirect(String path) {
        try {
            return Assets.class.getClassLoader().getResource(path) != null
                    || Files.exists(Path.of(path));
        } catch (Exception e) {
            return false;
        }
    }

    /** Re-queues textures created before the GPU layer existed (M1c initialization hook). */
    public static void markAllDirty(){
        for (Texture t : tracked) t.markDirty();
        for (Texture t : cache.values()) t.markDirty();
    }

    // ------------------------------------------------------------------ audio assets

    /**
     * Returns a usable Sound immediately. Bytes are read and decoded on a worker; the
     * returned handle is updated in place. A missing or corrupt file yields the single
     * built-in placeholder beep and a warning. Never throws and never fails silently.
     */
    public static Sound sound(String path) {
        if (path == null || path.isBlank()) return Audio.placeholderBeep();
        Sound cached = soundCache.get(path);
        if (cached != null) return cached;
        Sound initial = Sound.fromPcm(path, Audio.placeholderBeep().pcm.samples.clone(), 1, 22050)
                .subtitle("Loading audio: " + path);
        Sound previous = soundCache.putIfAbsent(path, initial);
        if (previous != null) return previous;
        readAudioAsync(path).thenAccept(bytes -> {
            try {
                Pcm decoded = isOgg(bytes) ? OggDecoder.decode(bytes, path)
                        : Mp3Decoder.isMp3(bytes) ? Mp3Decoder.decode(bytes, path)
                        : WavDecoder.decode(bytes, path);
                Audio.engine().replaceSoundPcm(initial, decoded);
                initial.subtitle("");
            } catch (Throwable t) {
                Log.warn("missing/failed sound %s -> placeholder beep: %s", path, t.getMessage());
                initial.subtitle("Missing audio: " + path);
            }
        });
        return initial;
    }

    /**
     * Loads a music asset now and returns a handle that plays the real track on first play().
     * Missing or corrupt files yield the placeholder beep and a warning, like textures do.
     */
    public static Music music(String path) {
        if (path == null || path.isBlank()) return Music.fromBytes("empty", placeholderWavBytes());
        Music cached = musicCache.get(path);
        if (cached != null) return cached;
        Music loaded = Music.fromBytes(path, readMusicBytes(path));
        Music previous = musicCache.putIfAbsent(path, loaded);
        return previous == null ? loaded : previous;
    }

    /** Returns playable Music immediately; the real bytes arrive on a worker. */
    public static Music musicAsync(String path) {
        if (path == null || path.isBlank()) return Music.fromBytes("empty", placeholderWavBytes());
        Music cached = musicCache.get(path);
        if (cached != null) return cached;
        Music initial = Music.fromBytes(path, placeholderWavBytes());
        Music previous = musicCache.putIfAbsent(path, initial);
        if (previous != null) return previous;
        readAudioAsync(path).thenAccept(bytes -> {
            if (!validMusicBytes(bytes)) {
                Log.warn("missing/failed music %s -> placeholder beep: invalid audio data", path);
                return;
            }
            Audio.engine().provideMusicBytes(initial, bytes);
        });
        return initial;
    }

    private static byte[] readMusicBytes(String path) {
        try {
            byte[] bytes = readAudioBytes(path);
            if (validMusicBytes(bytes)) return bytes;
            Log.warn("missing/failed music %s -> placeholder beep: invalid audio data", path);
        } catch (Throwable t) {
            Log.warn("missing/failed music %s -> placeholder beep: %s", path, t.getMessage());
        }
        return placeholderWavBytes();
    }

    private static boolean validMusicBytes(byte[] bytes) {
        return bytes != null && bytes.length >= 4
                && (isOgg(bytes) || Mp3Decoder.isMp3(bytes) || (bytes[0] == 'R' && bytes[1] == 'I'));
    }

    public static void clearAudioCache() {
        for (Sound sound : soundCache.values()) Audio.engine().releaseSoundBuffers(sound);
        soundCache.clear();
        musicCache.clear();
    }

    private static boolean isOgg(byte[] bytes) {
        return bytes != null && bytes.length >= 4 && bytes[0] == 'O' && bytes[1] == 'g' && bytes[2] == 'g';
    }

    private static byte[] placeholderWavBytes() {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            AudioIO.writeWav(Audio.placeholderBeep(), out);
            return out.toByteArray();
        } catch (Throwable t) {
            return new byte[0];
        }
    }

    private static java.util.concurrent.CompletableFuture<byte[]> readAudioAsync(String path) {
        return java.util.concurrent.CompletableFuture.supplyAsync(() -> readAudioBytes(path))
                .exceptionally(t -> {
                    Log.warn("missing/failed audio asset %s: %s", path, t.getMessage());
                    return new byte[0];
                });
    }

    private static byte[] readAudioBytes(String path) {
        byte[] mounted = mountedBytes(path);
        if (mounted != null) return mounted;
        String resolved = resolve(path);
        try {
            if (resolved != null) return java.nio.file.Files.readAllBytes(java.nio.file.Path.of(resolved));
        } catch (Throwable ignored) { }
        try (java.io.InputStream in = Assets.class.getClassLoader().getResourceAsStream(resolved == null ? path : resolved)) {
            if (in != null) return in.readAllBytes();
        } catch (Throwable ignored) { }
        throw new IllegalStateException("audio asset not found: " + path);
    }

    public static Texture texture(String path){ return texture(path, new TextureOptions()); }

    /** Built-in plain translucent glass tile with subtle coverage variation. */
    public static Texture glass(){
        return texture("textures/glass.png", new TextureOptions()
                .wrap(TextureOptions.Wrap.CLAMP).anisotropy(4f));
    }

    /**
     * Built-in frosted-glass tile. RG carries a fine refraction normal, B the frost
     * blur weight and A the coverage variation; the Draw3D glass shader turns it into
     * a real light-reactive, screen-space refractive surface.
     */
    public static Texture frostedGlass(){
        TextureOptions opts = new TextureOptions()
                .wrap(TextureOptions.Wrap.CLAMP)
                .anisotropy(4f);
        return texture("textures/frosted_glass.png", opts);
    }

    public static Texture texture(String path, TextureOptions opts){
        if (path == null) return placeholder();
        String key = path + "|" + (opts == null ? 0 : opts.hashCode());
        Texture cached = cache.get(key);
        if (cached != null) return cached;
        Texture t = loadTextureSync(path, opts);
        Texture previous = cache.putIfAbsent(key, t);
        if (previous != null) return previous;
        tracked.add(t);
        return t;
    }

    /**
     * Starts a streamed load and returns a usable handle immediately. The initial decode is
     * capped at 1024 px and runs on the texture-streaming worker, so callers (including the
     * render thread) never pay for file IO or image decoding. Use
     * {@link Texture#streamReady()} to observe the first level, and
     * {@link Texture#shouldStreamUpgrade(float)} / {@link Texture#streamUpgrade()} for the
     * 2048-capped upgrade.
     */
    public static Texture streamTexture(String path){
        return streamTexture(path, new TextureOptions());
    }

    public static Texture streamTexture(String path, TextureOptions opts){
        if (path == null) return placeholder();
        TextureOptions options = opts == null ? new TextureOptions() : opts;
        String key = "stream|" + path + "|" + options.hashCode();
        Texture cached = cache.get(key);
        if (cached != null) return cached;
        Texture t = new Texture(path, options);
        Texture previous = cache.putIfAbsent(key, t);
        if (previous != null) return previous;
        tracked.add(t);
        TextureStreamer.begin(t, path, TextureStreamer.INITIAL_UPLOAD_MAX,
                TextureStreamer.STREAM_UPLOAD_MAX);
        return t;
    }

    /** Future form of {@link #streamTexture(String)}; completes when the first level is in. */
    public static CompletableFuture<Texture> streamTextureAsync(String path){
        return streamTexture(path).streamReady();
    }

    public static CompletableFuture<Texture> streamTextureAsync(String path, TextureOptions opts){
        return streamTexture(path, opts).streamReady();
    }

    private static Texture loadTextureSync(String path, TextureOptions opts){
        Texture t = new Texture(path, opts);
        try {
            byte[] mounted = mountedBytes(path);
            Loader.ImageData img = mounted != null ? Loader.loadImage(mounted) : Loader.loadImage(resolve(path));
            t.setPixels(img.width, img.height, img.pixels);
            Loader.freeImage(img);
        } catch (Throwable e){
            Log.warn("missing/failed texture %s -> placeholder", path);
            return placeholder();
        }
        return t;
    }

    public static Texture placeholder(Object type){ return placeholder(); }

    public static Texture placeholder(){
        Texture t = new Texture("placeholder", new TextureOptions());
        installPlaceholderPixels(t);
        return t;
    }

    /** Installs the missing-texture checkerboard into an existing handle (streaming failures). */
    static void installPlaceholderPixels(Texture t){
        if (t == null) return;
        int w=8,h=8;
        ByteBuffer b = ByteBuffer.allocate(w*h*4);
        for (int y=0;y<h;y++) for (int x=0;x<w;x++){
            boolean pink = ((x/2)+(y/2))%2==0;
            b.put((byte)(pink?255:64)).put((byte)(pink?0:64)).put((byte)(pink?255:64)).put((byte)255);
        }
        b.flip();
        t.setPixels(w,h,b);
    }

    public static Texture placeholder(String type){ return placeholder(); }

    public static SpriteSheet spriteSheet(String path, int tw, int th){ return new SpriteSheet(texture(path), tw, th); }
    public static SpriteSheet spriteSheetFromJson(String path){ return spriteSheet(path, 16,16); }

    public static Font font(String path, float size){ return new Font(path, size); }
    public static Font sdfFont(String path){ return Font.sdf(path, 16f); }

    public static String json(String path){ return text(path); }

    public static String text(String path){
        byte[] mounted = mountedBytes(path);
        if (mounted != null) return new String(mounted, java.nio.charset.StandardCharsets.UTF_8);
        try { return Files.readString(Path.of(resolve(path))); }
        catch (Exception e){ Log.warn("missing text %s", path); return ""; }
    }

    public static byte[] bytes(String path){
        byte[] mounted = mountedBytes(path);
        if (mounted != null) return mounted;
        String resolved = resolve(path);
        // resolve() prefers classpath assets; read them as a stream instead of
        // treating the classpath-style name as a filesystem path.
        try (java.io.InputStream in = Assets.class.getClassLoader().getResourceAsStream(resolved)) {
            if (in != null) return in.readAllBytes();
        } catch (Exception ignored) { }
        try { return Files.readAllBytes(Path.of(resolved)); }
        catch (Exception e){ Log.warn("missing bytes %s", path); return new byte[0]; }
    }

    public static boolean exists(String path){
        return mountedExists(path) || existsDirect(resolve(path));
    }

    public static void unload(Texture t){
        if (t == null) return;
        cache.values().remove(t);
        tracked.remove(t);
        if (FrameGpu.isInitialized()) FrameGpu.textures().release(t);
    }

    public static void unloadAll(){
        for (Texture t : tracked) if (FrameGpu.isInitialized()) FrameGpu.textures().release(t);
        cache.clear();
        tracked.clear();
    }

    /** Re-decodes on the calling thread and reuses the existing GPU slot/page. */
    public static void reload(Texture t){
        if (t == null || t.path() == null) return;
        try {
            byte[] mounted = mountedBytes(t.path());
            Loader.ImageData img = mounted != null ? Loader.loadImage(mounted) : Loader.loadImage(resolve(t.path()));
            t.setPixels(img.width, img.height, img.pixels);
            Loader.freeImage(img);
            Log.info("reloaded %s", t.path());
        } catch (Throwable e) {
            Log.warn("reload failed %s", t.path());
        }
    }

    /** Worker-thread decode for R/hot reload; render-thread upload happens on the next frame. */
    public static Future<Texture> reloadAsync(Texture t){
        if (t == null) return java.util.concurrent.CompletableFuture.completedFuture(null);
        return Game.current().runAsync(() -> {
            reload(t);
            return t;
        });
    }

    public static void hotReload(boolean b){
        hotReload = b;
        if (b && (watcher == null || !watcher.isAlive())) {
            watcher = new Thread(() -> {
                Map<String,Long> last = new ConcurrentHashMap<>();
                while (hotReload) {
                    for (Texture t : new ArrayList<>(tracked)) {
                        try {
                            Path p = Path.of(resolve(t.path()));
                            if (Files.exists(p)) {
                                long m = Files.getLastModifiedTime(p).toMillis();
                                Long prev = last.get(t.path());
                                if (prev != null && prev != m) reload(t);
                                last.put(t.path(), m);
                            }
                        } catch (Exception ignored) { }
                    }
                    try { Thread.sleep(500); } catch (InterruptedException e) { break; }
                }
            }, "asset-watcher");
            watcher.setDaemon(true);
            watcher.start();
        }
    }

    public static long memoryUsage(){
        long cpu = 0;
        for (Texture t : tracked) cpu += (long) t.width() * t.height() * 4L;
        return cpu;
    }

    public static void preload(List<String> paths, Consumer<Float> progress){
        int total = paths.size();
        int done = 0;
        for (String p : paths){ texture(p); done++; if (progress!=null) progress.accept(done/(float)Math.max(1,total)); }
    }

    /** Decodes on a worker thread; the render thread uploads on the next frame. */
    public static Future<Texture> loadAsync(String path){
        return Game.current().runAsync(() -> texture(path));
    }

    /**
     * Mounts a folder or ZIP asset pack. Later mounts override earlier ones. Paths inside
     * packs are checked with {@link IoPaths#safeRelative(String, String)}.
     */
    public static void mount(Object zipOrFolder) {
        if (zipOrFolder == null) return;
        try {
            if (zipOrFolder instanceof Map<?, ?> map) {
                Map<String, byte[]> entries = new ConcurrentHashMap<>();
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    entries.put(IoPaths.safeRelative(String.valueOf(e.getKey()), "memory pack"),
                            ((byte[]) e.getValue()).clone());
                }
                mounts.add(new Mount(null, entries, "memory pack"));
                return;
            }
            Path path = zipOrFolder instanceof Path p ? p : Path.of(String.valueOf(zipOrFolder));
            String lower = path.toString().toLowerCase(java.util.Locale.ROOT);
            if (lower.endsWith(".zip") || lower.endsWith(".pack") || !java.nio.file.Files.isDirectory(path)) {
                mounts.add(new Mount(null, Zip.read(path), path.toString().replace('\\', '/')));
            } else {
                mounts.add(new Mount(path.toAbsolutePath().normalize(), null, path.toString().replace('\\', '/')));
            }
        } catch (Exception e) {
            throw new onestep.core.GameException("mount " + zipOrFolder + ": " + e.getMessage(), e);
        }
    }

    /** Removes the most recently added matching mount, or all mounts when {@code null}. */
    public static void unmount(Object zipOrFolder) {
        if (zipOrFolder == null) { mounts.clear(); return; }
        String label = String.valueOf(zipOrFolder).replace('\\', '/');
        for (int i = mounts.size() - 1; i >= 0; i--) {
            Mount m = mounts.get(i);
            String current = m.folder != null ? m.folder.toString().replace('\\', '/') : m.label;
            if (current.endsWith(label)) { mounts.remove(i); return; }
        }
    }

    private static String mountKey(String path) {
        if (path == null) return null;
        try { return IoPaths.safeRelative(path.replace('\\', '/'), "asset"); }
        catch (RuntimeException e) { return null; }
    }

    private static byte[] mountedBytes(String path) {
        String key = mountKey(path);
        if (key == null) return null;
        for (int i = mounts.size() - 1; i >= 0; i--) {
            byte[] bytes = mounts.get(i).read(key);
            if (bytes != null) return bytes;
        }
        return null;
    }

    private static boolean mountedExists(String path) {
        String key = mountKey(path);
        if (key == null) return false;
        for (int i = mounts.size() - 1; i >= 0; i--) if (mounts.get(i).has(key)) return true;
        return false;
    }


    /** Generic IO-registry dispatch used by games and AssetPack mounts. */
    public static <T> T load(String path, Class<T> type) {
        if (type == Texture.class) return type.cast(texture(path));
        byte[] mounted = mountedBytes(path);
        if (mounted != null) return IO.load(mounted, path, type);
        return IO.load(resolve(path), type);
    }

    /** Worker-thread counterpart of {@link #load(String, Class)}; callbacks use IO.onMain. */
    public static <T> CompletableFuture<T> loadAsync(String path, Class<T> type) {
        if (type == Texture.class) {
            return CompletableFuture.supplyAsync(() -> type.cast(texture(path)), IO.workerPool());
        }
        byte[] mounted = mountedBytes(path);
        return mounted == null
                ? IO.loadAsync(Path.of(resolve(path)), type)
                : IO.loadAsync(mounted, path, type);
    }

    public static Texture generateTexture(int w, int h, BiFunction<Integer,Integer,onestep.math.Color> fn){
        if (w <= 0 || h <= 0 || fn == null) return placeholder();
        ByteBuffer px = ByteBuffer.allocate(w * h * 4);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                onestep.math.Color c = fn.apply(x, y);
                if (c == null) c = onestep.math.Color.rgb(1f, 0f, 1f);
                px.put((byte) Math.round(c.r * 255f))
                  .put((byte) Math.round(c.g * 255f))
                  .put((byte) Math.round(c.b * 255f))
                  .put((byte) Math.round(c.a * 255f));
            }
        }
        px.flip();
        return fromPixels(w, h, px);
    }

    public static Texture fromPixels(int w,int h, ByteBuffer buf){
        Texture t = new Texture("pixels", new TextureOptions());
        t.setPixels(w, h, buf);
        return t;
    }

    /** Accepts raw PNG/JPEG bytes or a BufferedImage. */
    public static Texture fromImage(Object img){
        if (img instanceof byte[] bytes && bytes.length > 0) {
            try {
                Loader.ImageData decoded = Loader.loadImage(bytes);
                Texture t = new Texture("memory-image", new TextureOptions());
                t.setPixels(decoded.width, decoded.height, decoded.pixels);
                Loader.freeImage(decoded);
                return t;
            } catch (Throwable e) {
                Log.warn("failed to decode in-memory image -> placeholder");
                return placeholder();
            }
        }
        if (img instanceof java.awt.image.BufferedImage image) {
            int w = image.getWidth(), h = image.getHeight();
            ByteBuffer px = ByteBuffer.allocate(w * h * 4);
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                int argb = image.getRGB(x, y);
                px.put((byte) ((argb >> 16) & 0xFF))
                  .put((byte) ((argb >> 8) & 0xFF))
                  .put((byte) (argb & 0xFF))
                  .put((byte) ((argb >> 24) & 0xFF));
            }
            px.flip();
            return fromPixels(w, h, px);
        }
        Log.warn("unsupported image source %s -> placeholder", img == null ? "null" : img.getClass().getName());
        return placeholder();
    }
}

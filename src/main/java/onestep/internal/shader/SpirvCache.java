package onestep.internal.shader;

import onestep.core.GameException;
import onestep.shader.ShaderCompiler;
import onestep.shader.ShaderCompilerException;
import onestep.shader.ShaderKind;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Content-addressed SPIR-V cache. Keys cover the generated GLSL, every
 * recursively included file, the compiler identity and the compile options, so
 * an include edit invalidates all dependent shaders without a timestamp race.
 */
public final class SpirvCache {

    public static final String COMPILE_OPTIONS = "--target-env=vulkan1.0";
    private static final Pattern INCLUDE =
            Pattern.compile("^\\s*#\\s*include\\s*[<\"]([^>\"]+)[>\"]");
    private static final int MIN_SPIRV_BYTES = 20;

    private final Path directory;
    private final Path sourceRoot;
    private final AtomicInteger hits = new AtomicInteger();
    private final AtomicInteger misses = new AtomicInteger();
    private final AtomicInteger invalidated = new AtomicInteger();
    private final AtomicInteger writes = new AtomicInteger();

    public SpirvCache() { this(defaultDirectory(), defaultSourceRoot()); }

    public SpirvCache(Path directory) { this(directory, defaultSourceRoot()); }

    public SpirvCache(Path directory, Path sourceRoot) {
        this.directory = directory.toAbsolutePath().normalize();
        this.sourceRoot = sourceRoot == null
                ? defaultSourceRoot()
                : sourceRoot.toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.directory);
        } catch (IOException e) {
            throw new GameException("Cannot create shader cache directory: " + this.directory, e);
        }
    }

    public static Path defaultDirectory() {
        Path build = Path.of("build", "m5", "shader-cache").toAbsolutePath().normalize();
        try {
            Files.createDirectories(build);
            if (Files.isWritable(build)) return build;
        } catch (Throwable ignored) { }
        Path fallback = Path.of(System.getProperty("user.home"), ".onestep", "m5", "shader-cache")
                .toAbsolutePath().normalize();
        try {
            Files.createDirectories(fallback);
            return fallback;
        } catch (IOException e) {
            throw new GameException("Cannot create fallback shader cache directory: " + fallback, e);
        }
    }

    private static Path defaultSourceRoot() {
        return Path.of("shaders_src").toAbsolutePath().normalize();
    }

    public Path directory() { return directory; }

    public byte[] getOrCompile(String glsl, ShaderKind kind, String name,
                               Supplier<ShaderCompiler.Result> compiler) {
        ShaderCompiler active = ShaderCompiler.active();
        return getOrCompile(glsl, kind, name, active.name(), active.version(), compiler);
    }

    public byte[] getOrCompile(String glsl, ShaderKind kind, String name,
                               String compilerName, String compilerVersion,
                               Supplier<ShaderCompiler.Result> compiler) {
        return compileDetailed(glsl, kind, name, compilerName, compilerVersion, compiler).spirv();
    }

    /** Compile with hit/identity metadata, used by Shader.compileFromBuilder. */
    public Detailed compileDetailed(String glsl, ShaderKind kind, String name,
                                    String compilerName, String compilerVersion,
                                    Supplier<ShaderCompiler.Result> compiler) {
        String key = keyFor(glsl, kind, compilerName, compilerVersion);
        long start = System.nanoTime();
        byte[] cached = load(key, compilerName, compilerVersion);
        if (cached != null) {
            hits.incrementAndGet();
            return new Detailed(cached, true, key, System.nanoTime() - start);
        }
        ShaderCompiler.Result result = compiler.get();
        if (result == null || !ShaderCompiler.Result.hasSpirvMagic(result.spirv())) {
            java.util.List<onestep.shader.Diagnostic> diagnostics = result == null
                    ? java.util.List.of() : result.diagnostics();
            StringBuilder message = new StringBuilder("Shader compile failed: ").append(name);
            for (onestep.shader.Diagnostic diagnostic : diagnostics) {
                message.append(System.lineSeparator()).append("  ").append(diagnostic);
            }
            throw new ShaderCompilerException(message.toString(), diagnostics);
        }
        byte[] spirv = result.spirv();
        store(key, compilerName, compilerVersion, spirv);
        misses.incrementAndGet();
        return new Detailed(spirv, false, key, System.nanoTime() - start);
    }

    /** Immutable result of a cache lookup/compile. */
    public static final class Detailed {
        private final byte[] spirv;
        private final boolean cacheHit;
        private final String sourceHash;
        private final long nanos;

        Detailed(byte[] spirv, boolean cacheHit, String sourceHash, long nanos) {
            this.spirv = spirv.clone();
            this.cacheHit = cacheHit;
            this.sourceHash = sourceHash;
            this.nanos = nanos;
        }

        public byte[] spirv() { return spirv.clone(); }
        public boolean cacheHit() { return cacheHit; }
        public String sourceHash() { return sourceHash; }
        public long nanos() { return nanos; }
    }

    /** SHA-256 over GLSL + recursive includes + compiler identity + options. */
    public String keyFor(String glsl, ShaderKind kind, String compilerName, String compilerVersion) {
        return keyFor(glsl, kind, compilerName, compilerVersion, sourceRoot);
    }

    public String keyFor(String glsl, ShaderKind kind, String compilerName,
                         String compilerVersion, Path alternateSourceRoot) {
        MessageDigest digest = sha256();
        feed(digest, "onestep-m5-spirv\n");
        feed(digest, compilerName == null ? "unknown" : compilerName);
        feed(digest, compilerVersion == null ? "unknown" : compilerVersion);
        feed(digest, COMPILE_OPTIONS);
        feed(digest, kind == null ? "UNKNOWN" : kind.name());
        feed(digest, glsl == null ? "" : glsl);
        Path root = alternateSourceRoot == null
                ? sourceRoot
                : alternateSourceRoot.toAbsolutePath().normalize();
        hashIncludes(digest, glsl == null ? "" : glsl, root, new HashSet<>(), 0);
        return hex(digest.digest());
    }

    private void hashIncludes(MessageDigest digest, String source, Path root,
                              Set<Path> seen, int depth) {
        if (depth > 64) return;
        String[] lines = source.split("\\R", -1);
        for (String line : lines) {
            Matcher m = INCLUDE.matcher(line);
            if (!m.find()) continue;
            String name = m.group(1).replace('\\', '/');
            feed(digest, "#include:" + name + "\n");
            Path resolved = resolveInclude(name, root);
            if (resolved == null || !Files.isRegularFile(resolved)) {
                feed(digest, "missing-include\n");
                continue;
            }
            Path canonical = resolved.toAbsolutePath().normalize();
            if (!seen.add(canonical)) {
                feed(digest, "include-cycle\n");
                continue;
            }
            try {
                byte[] content = Files.readAllBytes(canonical);
                feed(digest, content);
                hashIncludes(digest, new String(content, StandardCharsets.UTF_8), root, seen, depth + 1);
            } catch (IOException e) {
                feed(digest, "unreadable-include\n");
            }
        }
    }

    private static Path resolveInclude(String name, Path root) {
        try {
            Path direct = Path.of(name);
            if (direct.isAbsolute()) return direct;
            Path candidate = root.resolve(name).normalize();
            if (Files.isRegularFile(candidate)) return candidate;
            candidate = root.resolve("include").resolve(name).normalize();
            if (Files.isRegularFile(candidate)) return candidate;
            Path legacy = Path.of("shaders_src", "include").toAbsolutePath().normalize().resolve(name);
            if (Files.isRegularFile(legacy)) return legacy;
            return null;
        } catch (Throwable e) {
            return null;
        }
    }

    private byte[] load(String key, String compilerName, String compilerVersion) {
        Path spv = directory.resolve(key + ".spv");
        Path meta = directory.resolve(key + ".meta");
        if (!Files.isRegularFile(spv) || !Files.isRegularFile(meta)) return null;
        try {
            byte[] bytes = Files.readAllBytes(spv);
            if (!validSpirv(bytes)) throw new IOException("bad SPIR-V header");
            String metadata = Files.readString(meta, StandardCharsets.UTF_8);
            if (!metadata.contains("sourceHash=" + key)) throw new IOException("hash mismatch");
            String expected = "compiler=" + compilerName + " " + compilerVersion;
            if (!metadata.contains(expected.trim())) throw new IOException("compiler mismatch");
            if (!metadata.contains("timestamp=")) throw new IOException("missing timestamp");
            return bytes;
        } catch (Throwable ignored) {
            invalidated.incrementAndGet();
            deleteQuietly(spv);
            deleteQuietly(meta);
            return null;
        }
    }

    private void store(String key, String compilerName, String compilerVersion, byte[] spirv) {
        Path spv = directory.resolve(key + ".spv");
        Path meta = directory.resolve(key + ".meta");
        try {
            writeAtomic(spv, spirv);
            String metadata = "sourceHash=" + key + "\n"
                    + "compiler=" + compilerName + " " + compilerVersion + "\n"
                    + "timestamp=" + Instant.now().toString() + "\n";
            writeAtomic(meta, metadata.getBytes(StandardCharsets.UTF_8));
            writes.incrementAndGet();
        } catch (IOException e) {
            deleteQuietly(spv);
            deleteQuietly(meta);
        }
    }

    private static void writeAtomic(Path target, byte[] bytes) throws IOException {
        Path temp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.write(temp, bytes);
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static boolean validSpirv(byte[] bytes) {
        return bytes.length >= MIN_SPIRV_BYTES && ShaderCompiler.Result.hasSpirvMagic(bytes);
    }

    public String stats() {
        return "SpirvCache: dir=" + directory + " hits=" + hits.get()
                + " misses=" + misses.get() + " invalidated=" + invalidated.get()
                + " writes=" + writes.get();
    }

    public void clear() {
        try (java.util.stream.Stream<Path> files = Files.list(directory)) {
            files.filter(p -> p.getFileName().toString().endsWith(".spv")
                            || p.getFileName().toString().endsWith(".meta"))
                    .forEach(SpirvCache::deleteQuietly);
        } catch (Throwable ignored) { }
    }

    private static void deleteQuietly(Path path) {
        try { Files.deleteIfExists(path); }
        catch (Throwable ignored) { }
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new GameException("SHA-256 unavailable", e); }
    }

    private static void feed(MessageDigest digest, String value) {
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) '\n');
    }

    private static void feed(MessageDigest digest, byte[] value) {
        digest.update(value);
        digest.update((byte) '\n');
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(String.format("%02x", b & 0xFF));
        return out.toString();
    }
}

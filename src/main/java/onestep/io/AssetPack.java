package onestep.io;

import onestep.assets.Assets;
import onestep.core.GameException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Content packs are ordinary ZIP archives with a strict {@code manifest.json} listing every file,
 * its uncompressed size, SHA-256 and per-file compression flag. Nothing is bundled: a pack is
 * built from a caller-supplied directory only.
 *
 * <p>{@link #open(Path)} verifies every entry (path safety via {@link IoPaths}, size, hash,
 * compression flag, no undeclared files) and then calls {@code Assets.mount(...)}. Mount order is
 * most-recent-first; {@code Assets.mount} may currently be a no-op supplied by another subsystem,
 * so the ordered descriptor is always passed and is also available from {@link #mounted()}.</p>
 */
public final class AssetPack {
    public static final int FORMAT_VERSION = 1;
    private static final String MANIFEST = "manifest.json";
    private static final String SIGNATURE = "META-INF/onestep.sig";
    private static final CopyOnWriteArrayList<AssetPack> MOUNTED = new CopyOnWriteArrayList<>();

    /** One verified file in a pack. */
    public record Entry(String path, long size, String sha256, boolean compressed) { }

    /** Manifest payload written into the archive. */
    public record Manifest(int formatVersion, List<Entry> files) { }

    /** Descriptor handed to {@code Assets.mount(Object)}; paths are in mount-priority order. */
    public record Mount(Path archive, List<String> order, List<Entry> entries) { }

    /** Path lists comparing two packs. */
    public record Diff(List<String> added, List<String> removed, List<String> changed) { }

    private final Path path;
    private final Manifest manifest;
    private final List<Entry> entries;

    private AssetPack(Path path, Manifest manifest) {
        this.path = path.toAbsolutePath().normalize();
        this.manifest = manifest;
        List<Entry> sorted = new ArrayList<>(manifest.files());
        sorted.sort(Comparator.comparing(Entry::path));
        this.entries = Collections.unmodifiableList(sorted);
    }

    public Path path() { return path; }
    public List<Entry> entries() { return entries; }
    public Manifest manifest() { return manifest; }
    public String name() { return path.getFileName().toString(); }
    public static List<AssetPack> mounted() { return List.copyOf(MOUNTED); }

    public static void registerIO() {
        IO.registerLoader("pack", (in, name) -> {
            byte[] bytes = Json.readBounded(in, name);
            Path temp = Files.createTempFile("onestep-pack-", ".pack");
            Data.writeAtomic(temp, bytes);
            return open(temp, false);
        });
        IO.registerExporter("pack", (value, out, name) -> {
            Path source = value instanceof AssetPack pack ? pack.path()
                    : value instanceof Path p ? p : null;
            if (source == null) throw new GameException(name + ": pack exporter expects an AssetPack or Path");
            byte[] bytes = Data.readFile(source, "pack");
            out.write(bytes);
        });
    }

    // ------------------------------------------------------------------ build / open

    /** Builds a pack from every regular file under {@code dir}. */
    public static AssetPack build(Path dir, Path out) {
        if (dir == null || out == null) throw new GameException("AssetPack: null path");
        String archive = String.valueOf(out);
        Path root;
        try {
            if (!Files.isDirectory(dir)) throw new GameException(archive + ": source is not a directory: " + dir);
            root = dir.toRealPath();
            Files.createDirectories(out.toAbsolutePath().getParent());
        } catch (IOException e) {
            throw new GameException(archive + ": cannot prepare asset pack", e);
        }
        Path output = out.toAbsolutePath().normalize();
        List<Pending> pending = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                if (file.startsWith(output)) continue;
                String relative = IoPaths.safeRelative(root.relativize(file).toString().replace('\\', '/'), archive);
                if (Files.isSymbolicLink(file) && !file.toRealPath().startsWith(root)) {
                    throw new GameException(archive + ": symbolic link escapes root: " + relative);
                }
                byte[] bytes = Data.readFile(file, "pack entry " + relative);
                pending.add(new Pending(relative, bytes, compressByDefault(relative)));
                if (pending.size() > IoLimits.maxArchiveEntries) {
                    throw new GameException(archive + ": too many files (limit " + IoLimits.maxArchiveEntries + ")");
                }
            }
        } catch (IOException e) {
            throw new GameException(archive + ": cannot enumerate source directory", e);
        }
        pending.sort(Comparator.comparing(p -> p.path));

        List<Entry> entries = new ArrayList<>(pending.size());
        for (Pending p : pending) {
            entries.add(new Entry(p.path, p.bytes.length, sha256(p.bytes, archive + "!" + p.path), p.compressed));
        }
        Manifest manifest = new Manifest(FORMAT_VERSION, entries);
        byte[] manifestBytes = Json.write(Json.fromObject(manifest)).getBytes(StandardCharsets.UTF_8);

        Path temp = siblingTemp(output);
        try {
            writeArchive(temp, manifestBytes, pending, archive);
            move(temp, output, archive);
        } catch (IOException e) {
            deleteQuietly(temp);
            throw new GameException(archive + ": cannot write asset pack", e);
        }
        return open(output, false);
    }

    /** Verifies a pack and mounts it. */
    public static AssetPack open(Path path) { return open(path, true); }

    /** Verifies a pack; {@code mount=false} is used by build and by tools/tests. */
    public static AssetPack open(Path path, boolean mount) {
        if (path == null) throw new GameException("AssetPack: null path");
        String archive = String.valueOf(path);
        byte[] bytes = Data.readFile(path, "asset pack");
        Set<String> names = new HashSet<>();
        Manifest manifest;
        byte[] manifestBytes;
        byte[] signatureBytes = null;
        try (ZipFile zip = new ZipFile(path.toFile(), StandardCharsets.UTF_8)) {
            List<? extends ZipEntry> all = Collections.list(zip.entries());
            if (all.size() > IoLimits.maxArchiveEntries) {
                throw new GameException(archive + ": too many entries (limit " + IoLimits.maxArchiveEntries + ")");
            }
            for (ZipEntry e : all) {
                if (!names.add(e.getName())) throw new GameException(archive + ": duplicate entry " + e.getName());
                if (e.getName().indexOf('\0') >= 0) throw new GameException(archive + ": NUL in entry name");
            }
            ZipEntry manifestEntry = zip.getEntry(MANIFEST);
            if (manifestEntry == null) throw new GameException(archive + ": missing " + MANIFEST);
            manifestBytes = readZip(zip, manifestEntry, IoLimits.maxDecodedBytes, archive + "!" + MANIFEST);
            Object parsed = Json.parse(manifestBytes, archive + "!" + MANIFEST);
            manifest = Json.toObject(parsed, Manifest.class, archive + "!" + MANIFEST);
            if (manifest.formatVersion() != FORMAT_VERSION) {
                throw new GameException(archive + "!" + MANIFEST + ": unsupported format version "
                        + manifest.formatVersion());
            }
            ZipEntry sigEntry = zip.getEntry(SIGNATURE);
            if (sigEntry != null) {
                signatureBytes = readZip(zip, sigEntry, 4096, archive + "!" + SIGNATURE);
            }

            Set<String> declared = new LinkedHashSet<>();
            long total = 0;
            for (Entry entry : manifest.files()) {
                String safe = IoPaths.safeRelative(entry.path(), archive);
                if (!declared.add(safe)) {
                    throw new GameException(archive + "!" + MANIFEST + ": duplicate file " + safe);
                }
                ZipEntry fileEntry = zip.getEntry(safe);
                if (fileEntry == null || fileEntry.isDirectory()) {
                    throw new GameException(archive + ": manifest file missing from archive: " + safe);
                }
                boolean stored = fileEntry.getMethod() == ZipEntry.STORED;
                if (stored == entry.compressed()) {
                    throw new GameException(archive + "!" + safe + ": compression flag does not match archive entry");
                }
                if (entry.size() < 0) throw new GameException(archive + "!" + MANIFEST + ": negative size for " + safe);
                total = Math.addExact(total, entry.size());
                if (total > IoLimits.maxDecodedBytes) {
                    throw new GameException(archive + ": unpacked size exceeds limit " + IoLimits.maxDecodedBytes);
                }
                byte[] content = readZip(zip, fileEntry, entry.size(), archive + "!" + safe);
                if (content.length != entry.size()) {
                    throw new GameException(archive + "!" + safe + ": size " + content.length
                            + " does not match manifest size " + entry.size());
                }
                String actual = sha256(content, archive + "!" + safe);
                if (!actual.equalsIgnoreCase(entry.sha256())) {
                    throw new GameException(archive + "!" + safe + ": SHA-256 mismatch");
                }
            }
            for (String name : names) {
                if (name.equals(MANIFEST) || name.equals(SIGNATURE) || declared.contains(name)) continue;
                throw new GameException(archive + ": undeclared entry " + name);
            }
        } catch (IOException e) {
            throw new GameException(archive + ": cannot open asset pack", e);
        } catch (ArithmeticException e) {
            throw new GameException(archive + "!" + MANIFEST + ": size overflow", e);
        }

        AssetPack pack = new AssetPack(path, manifest);
        if (signatureBytes != null && signatureBytes.length == 0) {
            throw new GameException(archive + "!" + SIGNATURE + ": empty signature");
        }
        if (mount) {
            MOUNTED.removeIf(old -> old.path.equals(pack.path));
            MOUNTED.add(0, pack);
            List<String> order = MOUNTED.stream().map(AssetPack::path).map(Path::toString).toList();
            // Assets.mount may be a no-op in this build; the descriptor is supplied regardless.
            Assets.mount(new Mount(pack.path, order, pack.entries));
        }
        return pack;
    }

    public static CompletableFuture<AssetPack> openAsync(Path path) {
        return CompletableFuture.supplyAsync(() -> open(path), IO.workerPool());
    }

    private record Pending(String path, byte[] bytes, boolean compressed) { }

    private static boolean compressByDefault(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : new String[]{".png", ".jpg", ".jpeg", ".gif", ".webp", ".ogg", ".mp3",
                ".wav", ".zip", ".pack", ".jar", ".gz", ".zst", ".ktx2"}) {
            if (lower.endsWith(ext)) return false;
        }
        return true;
    }

    private static void writeArchive(Path target, byte[] manifestBytes, List<Pending> files, String archive)
            throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target), StandardCharsets.UTF_8)) {
            putEntry(zip, MANIFEST, manifestBytes, false, archive + "!" + MANIFEST);
            for (Pending p : files) putEntry(zip, p.path, p.bytes, p.compressed, archive + "!" + p.path);
        }
    }

    private static void putEntry(ZipOutputStream zip, String name, byte[] bytes, boolean compressed, String source)
            throws IOException {
        ZipEntry entry = new ZipEntry(name);
        if (compressed) {
            entry.setMethod(ZipEntry.DEFLATED);
        } else {
            CRC32 crc = new CRC32();
            crc.update(bytes);
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(bytes.length);
            entry.setCompressedSize(bytes.length);
            entry.setCrc(crc.getValue());
        }
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    private static byte[] readZip(ZipFile zip, ZipEntry entry, long limit, String source) throws IOException {
        if (entry.getSize() >= 0 && entry.getSize() > limit) {
            throw new GameException(source + ": entry size " + entry.getSize() + " exceeds limit " + limit);
        }
        try (InputStream in = zip.getInputStream(entry)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(Math.max(entry.getSize(), 0), 65536));
            byte[] buffer = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buffer)) >= 0) {
                total += n;
                if (total > limit) throw new GameException(source + ": entry exceeds limit " + limit);
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    // ------------------------------------------------------------------ diff

    /** Compares two pack files by manifest. */
    public static Diff diff(Path a, Path b) {
        return open(a, false).diff(open(b, false));
    }

    /** Compares this pack's manifest with another's. */
    public Diff diff(AssetPack other) {
        if (other == null) throw new GameException("AssetPack: null pack for diff");
        Map<String, Entry> left = byPath(entries);
        Map<String, Entry> right = byPath(other.entries);
        List<String> added = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        List<String> changed = new ArrayList<>();
        for (String path : right.keySet()) {
            if (!left.containsKey(path)) added.add(path);
            else if (!left.get(path).equals(right.get(path))) changed.add(path);
        }
        for (String path : left.keySet()) if (!right.containsKey(path)) removed.add(path);
        Collections.sort(added);
        Collections.sort(removed);
        Collections.sort(changed);
        return new Diff(List.copyOf(added), List.copyOf(removed), List.copyOf(changed));
    }

    private static Map<String, Entry> byPath(List<Entry> entries) {
        Map<String, Entry> map = new HashMap<>();
        for (Entry e : entries) map.put(e.path(), e);
        return map;
    }

    // ------------------------------------------------------------------ signatures

    /** Generates an Ed25519 key pair for pack signing. */
    public static KeyPair generateKeys() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new GameException("AssetPack: Ed25519 is not available", e);
        }
    }

    /** Signs the exact manifest bytes and stores a Base64 signature sidecar in the zip. */
    public byte[] sign(PrivateKey key) {
        if (key == null) throw new GameException(name() + ": null signing key");
        byte[] manifestBytes = readManifestBytes(path);
        byte[] signature;
        try {
            Signature signer = Signature.getInstance("Ed25519");
            signer.initSign(key);
            signer.update(manifestBytes);
            signature = signer.sign();
        } catch (GeneralSecurityException e) {
            throw new GameException(name() + ": signing failed", e);
        }
        writeSignature(path, Base64.getEncoder().encodeToString(signature));
        return signature;
    }

    public static byte[] sign(Path pack, PrivateKey key) { return open(pack, false).sign(key); }

    /** Verifies the stored signature against the manifest; returns false when absent/invalid format. */
    public boolean verify(PublicKey key) {
        if (key == null) throw new GameException(name() + ": null verification key");
        byte[] stored;
        try (ZipFile zip = new ZipFile(path.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry entry = zip.getEntry(SIGNATURE);
            if (entry == null) return false;
            stored = readZip(zip, entry, 4096, name() + "!" + SIGNATURE);
        } catch (IOException e) {
            throw new GameException(name() + ": cannot read signature", e);
        }
        byte[] signature;
        try {
            signature = Base64.getDecoder().decode(new String(stored, StandardCharsets.US_ASCII).trim());
        } catch (IllegalArgumentException e) {
            throw new GameException(name() + "!" + SIGNATURE + ": invalid Base64 signature", e);
        }
        if (signature.length != 64) {
            throw new GameException(name() + "!" + SIGNATURE + ": invalid Ed25519 signature length " + signature.length);
        }
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(readManifestBytes(path));
            return verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            throw new GameException(name() + ": signature verification failed", e);
        }
    }

    public static boolean verify(Path pack, PublicKey key) { return open(pack, false).verify(key); }

    private byte[] readManifestBytes(Path archive) {
        try (ZipFile zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry entry = zip.getEntry(MANIFEST);
            if (entry == null) throw new GameException(archive + ": missing " + MANIFEST);
            return readZip(zip, entry, IoLimits.maxDecodedBytes, archive + "!" + MANIFEST);
        } catch (IOException e) {
            throw new GameException(archive + ": cannot read manifest", e);
        }
    }

    private void writeSignature(Path archive, String encoded) {
        Path temp = siblingTemp(archive);
        String archiveName = String.valueOf(archive);
        try {
            try (ZipFile zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8);
                 ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(temp), StandardCharsets.UTF_8)) {
                for (ZipEntry entry : Collections.list(zip.entries())) {
                    if (entry.getName().equals(SIGNATURE) || entry.isDirectory()) continue;
                    byte[] content = readZip(zip, entry, IoLimits.maxDecodedBytes, archiveName + "!" + entry.getName());
                    putEntry(out, entry.getName(), content,
                            entry.getMethod() == ZipEntry.DEFLATED, archiveName + "!" + entry.getName());
                }
                putEntry(out, SIGNATURE, encoded.getBytes(StandardCharsets.US_ASCII), false, archiveName + "!" + SIGNATURE);
            }
            move(temp, archive, archiveName);
        } catch (IOException e) {
            deleteQuietly(temp);
            throw new GameException(archiveName + ": cannot write signature", e);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static String sha256(byte[] bytes, String source) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new GameException(source + ": SHA-256 is not available", e);
        }
    }

    private static Path siblingTemp(Path target) {
        Path absolute = target.toAbsolutePath();
        Path parent = absolute.getParent();
        try {
            return Files.createTempFile(parent == null ? Path.of(".") : parent, ".onestep-pack-", ".tmp");
        } catch (IOException e) {
            throw new GameException(target + ": cannot create temporary file", e);
        }
    }

    private static void move(Path temp, Path target, String source) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path path) {
        try { Files.deleteIfExists(path); } catch (IOException ignored) { }
    }
}

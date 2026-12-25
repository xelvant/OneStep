package onestep.io;

import onestep.core.GameException;
import onestep.core.Log;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * Local save-slot storage. The library defines no slot names, keys or schema: callers choose the
 * slot number and every key. Records live under the user data directory
 * ({@code -Donestep.saveDir=...} overrides {@code ~/.onestep/saves}).
 *
 * <p>Each record has a versioned header with flags, timestamp, CRC-32 and length. Optional
 * AES-256-GCM encryption uses PBKDF2WithHmacSHA256 with a random 16-byte salt and 12-byte nonce
 * stored in the payload header; an authentication failure is always a GameException. Writes are
 * atomic and rotate {@code .bakN} files; a corrupt primary falls back to the newest valid backup
 * and logs a warning. {@link #cloudSync()} is explicitly NOT DONE.</p>
 */
public final class Save {
    private static final byte[] MAGIC = {'O', 'N', 'E', 'S', 'A', 'V', 'E', '1'};
    private static final int FORMAT_VERSION = 1;
    private static final int FLAG_COMPRESSED = 1;
    private static final int FLAG_ENCRYPTED = 2;
    private static final int SALT_BYTES = 16;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int PBKDF2_ITERATIONS = 120_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static volatile boolean defaultCompress = false;
    private static volatile String defaultPassphrase = null;
    private static volatile int defaultVersion = 1;
    private static volatile List<Function<Object, Object>> defaultMigrators = List.of();
    private static volatile int defaultBackups = 2;

    private Save() { }

    /** Header metadata returned by {@link Slot#metadata(String)}. */
    public record Metadata(long size, long time, int version) { }

    /** One numbered save slot. Obtain it with {@link #slot(int)}. */
    public static final class Slot {
        private final int index;
        private final Path directory;
        private boolean compress;
        private String passphrase;
        private int version;
        private List<Function<Object, Object>> migrators;
        private int backups;

        private Slot(int index) {
            this.index = index;
            this.directory = slotDirectory(index);
            this.compress = defaultCompress;
            this.passphrase = defaultPassphrase;
            this.version = defaultVersion;
            this.migrators = defaultMigrators;
            this.backups = Math.max(0, defaultBackups);
        }

        public int index() { return index; }
        public Path directory() { return directory; }

        public Slot compress(boolean on) { compress = on; return this; }
        public Slot encrypt(String passphrase) {
            this.passphrase = passphrase == null || passphrase.isEmpty() ? null : passphrase;
            return this;
        }
        public Slot backups(int count) {
            if (count < 0 || count > 32) throw new GameException("Save: backup count " + count + " out of range");
            backups = count;
            return this;
        }
        /** Steps are ordered by source version: step 0 upgrades version 1 to 2, step 1 upgrades 2 to 3, etc. */
        public Slot versioning(int version, List<Function<Object, Object>> steps) {
            if (version < 0) throw new GameException("Save: negative version");
            if (steps == null) throw new GameException("Save: null migrator list");
            this.version = version;
            this.migrators = List.copyOf(steps);
            return this;
        }

        @SafeVarargs
        public final Slot versioning(int version, Function<Object, Object>... steps) {
            return versioning(version, steps == null ? List.of() : List.of(steps));
        }

        public void write(String key, Object value) {
            String name = checkKey(key);
            if (value == null) throw new GameException(label() + " " + name + ": cannot save null");
            byte[] payload = Serializer.toBytes(value);
            byte[] stored = payload;
            int flags = 0;
            if (compress) {
                stored = deflate(stored, label() + " " + name);
                flags |= FLAG_COMPRESSED;
            }
            if (passphrase != null) {
                stored = Save.encrypt(stored, passphrase, label() + " " + name);
                flags |= FLAG_ENCRYPTED;
            }
            byte[] envelope = envelope(name, flags, stored);
            Path primary = pathFor(name);
            rotateBackups(primary);
            Data.writeAtomic(primary, envelope);
        }

        public CompletableFuture<Void> writeAsync(String key, Object value) {
            return CompletableFuture.runAsync(() -> write(key, value), IO.workerPool());
        }

        public <T> T read(String key, Class<T> type) {
            if (type == null) throw new GameException("Save: null target type");
            String name = checkKey(key);
            Path primary = pathFor(name);
            List<Path> candidates = new ArrayList<>();
            candidates.add(primary);
            for (int i = 1; i <= backups; i++) candidates.add(primary.resolveSibling(fileName(name) + ".bak" + i));
            GameException firstError = null;
            for (Path candidate : candidates) {
                if (!Files.isRegularFile(candidate)) continue;
                byte[] bytes;
                try {
                    bytes = Data.readFile(candidate, "save");
                    Object decoded = decode(bytes, name, type);
                    if (!candidate.equals(primary)) {
                        Log.warn("save slot %d key %s: primary unreadable, recovered %s", index, name, candidate.getFileName());
                        Data.writeAtomic(primary, bytes);
                    }
                    return type.cast(decoded);
                } catch (GameException e) {
                    if (firstError == null) firstError = e;
                } catch (RuntimeException e) {
                    if (firstError == null) {
                        firstError = new GameException(label() + " " + name + ": " + e.getMessage(), e);
                    }
                }
            }
            if (firstError != null) throw firstError;
            throw new GameException(label() + " " + name + ": no saved record");
        }

        public <T> CompletableFuture<T> readAsync(String key, Class<T> type) {
            return CompletableFuture.supplyAsync(() -> read(key, type), IO.workerPool());
        }

        public boolean exists(String key) {
            String name = checkKey(key);
            Path primary = pathFor(name);
            if (Files.isRegularFile(primary)) return true;
            for (int i = 1; i <= backups; i++) {
                if (Files.isRegularFile(primary.resolveSibling(fileName(name) + ".bak" + i))) return true;
            }
            return false;
        }

        public boolean delete(String key) {
            String name = checkKey(key);
            Path primary = pathFor(name);
            boolean removed = Files.isRegularFile(primary);
            try {
                Files.deleteIfExists(primary);
                for (int i = 1; i <= 32; i++) {
                    Files.deleteIfExists(primary.resolveSibling(fileName(name) + ".bak" + i));
                }
            } catch (IOException e) {
                throw new GameException(label() + " " + name + ": cannot delete record", e);
            }
            return removed;
        }

        public List<String> list() {
            if (!Files.isDirectory(directory)) return List.of();
            List<String> keys = new ArrayList<>();
            try (var stream = Files.list(directory)) {
                stream.filter(Files::isRegularFile).forEach(path -> {
                    String file = path.getFileName().toString();
                    int end = file.endsWith(".sav") ? file.length() - 4 : file.lastIndexOf(".sav.bak");
                    if (end <= 0) return;
                    String encoded = file.substring(0, end);
                    try {
                        keys.add(new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8));
                    } catch (IllegalArgumentException ignored) {
                        // Not a record file created by Save.
                    }
                });
            } catch (IOException e) {
                throw new GameException(label() + ": cannot list records", e);
            }
            Collections.sort(keys);
            return Collections.unmodifiableList(keys);
        }

        public Metadata metadata(String key) {
            String name = checkKey(key);
            Path primary = pathFor(name);
            if (!Files.isRegularFile(primary)) throw new GameException(label() + " " + name + ": no saved record");
            byte[] bytes = Data.readFile(primary, "save");
            Header header = header(bytes, label() + " " + name);
            if (!header.key.equals(name)) {
                throw new GameException(label() + " " + name + ": record key mismatch");
            }
            try {
                return new Metadata(Files.size(primary), Files.getLastModifiedTime(primary).toMillis(), header.version);
            } catch (IOException e) {
                throw new GameException(label() + " " + name + ": cannot read metadata", e);
            }
        }

        /** Cloud synchronization is NOT DONE; local slots only. */
        public void cloudSync() {
            throw new GameException("Save.cloudSync: NOT DONE (local save slots only)");
        }

        private String label() { return "Save slot " + index; }

        private String checkKey(String key) {
            if (key == null || key.isBlank()) throw new GameException(label() + ": empty key");
            if (key.indexOf('\0') >= 0) throw new GameException(label() + ": NUL in key");
            if (key.getBytes(StandardCharsets.UTF_8).length > IoLimits.maxStringBytes) {
                throw new GameException(label() + ": key too long");
            }
            return key;
        }

        private Path pathFor(String key) {
            Path resolved = IoPaths.resolveUnder(directory, fileName(key), label());
            return resolved;
        }

        private String fileName(String key) {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(key.getBytes(StandardCharsets.UTF_8)) + ".sav";
        }

        private void rotateBackups(Path primary) {
            if (backups == 0) return;
            try {
                Files.createDirectories(directory);
                String base = primary.getFileName().toString();
                for (int i = backups; i >= 2; i--) {
                    Path from = primary.resolveSibling(base + ".bak" + (i - 1));
                    Path to = primary.resolveSibling(base + ".bak" + i);
                    if (Files.exists(from)) Files.move(from, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    else Files.deleteIfExists(to);
                }
                if (Files.isRegularFile(primary)) {
                    Files.copy(primary, primary.resolveSibling(base + ".bak1"),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException e) {
                throw new GameException(label() + ": cannot rotate backups", e);
            }
        }

        private <T> Object decode(byte[] bytes, String key, Class<T> type) {
            String source = label() + " " + key;
            Header header = header(bytes, source);
            if (!header.key.equals(key)) throw new GameException(source + ": record key mismatch");
            if (header.version > version) {
                throw new GameException(source + ": save version " + header.version
                        + " is newer than supported version " + version);
            }
            if (bytes.length - header.length != header.storedLength) {
                throw new GameException(source + ": truncated payload");
            }
            byte[] stored = java.util.Arrays.copyOfRange(bytes, header.length, bytes.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(bytes, 0, header.lengthWithoutCrc);
            crc.update(stored, 0, stored.length);
            if (crc.getValue() != header.crc) throw new GameException(source + ": CRC mismatch (corrupt save)");

            byte[] payload = stored;
            if ((header.flags & FLAG_ENCRYPTED) != 0) payload = decrypt(payload, passphrase, source);
            if ((header.flags & FLAG_COMPRESSED) != 0) payload = inflate(payload, source);
            Object value = Serializer.fromBytes(payload, type);
            for (int v = header.version; v < version; v++) {
                int step = v - 1; // migrators[0] upgrades version 1 -> 2, and so on
                if (step < 0 || step >= migrators.size()) {
                    throw new GameException(source + ": no migrator from version " + v + " to " + (v + 1));
                }
                try {
                    value = migrators.get(step).apply(value);
                } catch (RuntimeException e) {
                    throw new GameException(source + ": migration " + v + " -> " + (v + 1) + " failed", e);
                }
                if (value == null) throw new GameException(source + ": migrator " + v + " returned null");
            }
            if (type != Object.class && !type.isInstance(value)) {
                throw new GameException(source + ": migrated value is not a " + type.getName());
            }
            return value;
        }

        private byte[] envelope(String key, int flags, byte[] stored) {
            ByteWriter header = ByteWriter.create(64 + key.length());
            header.writeBytes(MAGIC);
            header.writeInt(FORMAT_VERSION);
            header.writeInt(version);
            header.writeLong(System.currentTimeMillis());
            header.writeU8(flags);
            header.writeString(key);
            header.writeInt(stored.length);
            header.writeLong(0L); // CRC placeholder
            int lengthWithoutCrc = header.position() - 8;
            byte[] prefix = header.toBytes();
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(prefix, 0, lengthWithoutCrc);
            crc.update(stored, 0, stored.length);
            header.seek(lengthWithoutCrc);
            header.writeLong(crc.getValue());
            byte[] head = header.toBytes();
            byte[] out = new byte[head.length + stored.length];
            System.arraycopy(head, 0, out, 0, head.length);
            System.arraycopy(stored, 0, out, head.length, stored.length);
            return out;
        }

        private static Header header(byte[] bytes, String source) {
            if (bytes == null || bytes.length < 38) throw new GameException(source + ": truncated save header");
            ByteReader in = ByteReader.of(bytes, source);
            byte[] magic = in.readBytes(8);
            if (!java.util.Arrays.equals(magic, MAGIC)) throw new GameException(source + ": bad save magic");
            int format = in.readInt();
            if (format != FORMAT_VERSION) throw new GameException(source + ": unsupported save format " + format);
            int version = in.readInt();
            if (version < 0) throw new GameException(source + ": invalid save version " + version);
            long time = in.readLong();
            int flags = in.readU8();
            if ((flags & ~(FLAG_COMPRESSED | FLAG_ENCRYPTED)) != 0) {
                throw new GameException(source + ": unknown save flags " + flags);
            }
            String key = in.readString();
            int length = in.readInt();
            long crc = in.readLong();
            int withoutCrc = in.position() - 8;
            return new Header(key, version, time, flags, length, crc, in.position(), withoutCrc);
        }
    }

    private record Header(String key, int version, long time, int flags, int storedLength,
                          long crc, int length, int lengthWithoutCrc) { }

    // ------------------------------------------------------------------ static defaults

    public static Slot slot(int index) {
        if (index < 0 || index > 999_999) throw new GameException("Save: slot index " + index + " out of range");
        return new Slot(index);
    }

    public static void compress(boolean on) { defaultCompress = on; }

    /** Sets the default passphrase for new slots; null or empty disables encryption. */
    public static void encrypt(String passphrase) { defaultPassphrase = passphrase; }

    /** Steps are ordered by source version: step 0 upgrades version 1 to 2, step 1 upgrades 2 to 3, etc. */
    public static void versioning(int version, List<Function<Object, Object>> migrators) {
        if (version < 0) throw new GameException("Save: negative version");
        defaultVersion = version;
        defaultMigrators = migrators == null ? List.of() : List.copyOf(migrators);
    }

    @SafeVarargs
    public static void versioning(int version, Function<Object, Object>... migrators) {
        versioning(version, migrators == null ? List.<Function<Object, Object>>of() : List.of(migrators));
    }

    public static void backups(int count) {
        if (count < 0 || count > 32) throw new GameException("Save: backup count " + count + " out of range");
        defaultBackups = count;
    }

    /** Cloud synchronization is NOT DONE; local slots only. */
    public static void cloudSync() {
        throw new GameException("Save.cloudSync: NOT DONE (local save slots only)");
    }

    static Path userDataDir() {
        String override = System.getProperty("onestep.userDataDir");
        if (override != null && !override.isBlank()) return Path.of(override);
        return Path.of(System.getProperty("user.home", "."), ".onestep");
    }

    private static Path slotDirectory(int index) {
        return userDataDir().resolve("saves").resolve(String.format(Locale.ROOT, "slot-%d", index));
    }

    // ------------------------------------------------------------------ crypto / compression

    private static byte[] deflate(byte[] input, String source) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream(input.length);
             DeflaterOutputStream deflate = new DeflaterOutputStream(out)) {
            deflate.write(input);
            deflate.finish();
            return out.toByteArray();
        } catch (IOException e) {
            throw new GameException(source + ": compression failed", e);
        }
    }

    private static byte[] inflate(byte[] input, String source) {
        long limit = Math.min(IoLimits.maxInflateBytes, IoLimits.maxDecodedBytes);
        try (java.io.ByteArrayInputStream in = new java.io.ByteArrayInputStream(input);
             InflaterInputStream inflate = new InflaterInputStream(in);
             ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(input.length * 2, 65536))) {
            byte[] buffer = new byte[8192];
            long total = 0;
            int n;
            while ((n = inflate.read(buffer)) >= 0) {
                total += n;
                if (total > limit) throw new GameException(source + ": inflated size exceeds limit " + limit);
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new GameException(source + ": decompression failed", e);
        }
    }

    private static byte[] encrypt(byte[] input, String passphrase, String source) {
        byte[] salt = new byte[SALT_BYTES];
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(salt);
        RANDOM.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(passphrase, salt), new GCMParameterSpec(TAG_BITS, nonce));
            byte[] sealed = cipher.doFinal(input);
            byte[] out = new byte[SALT_BYTES + NONCE_BYTES + sealed.length];
            System.arraycopy(salt, 0, out, 0, SALT_BYTES);
            System.arraycopy(nonce, 0, out, SALT_BYTES, NONCE_BYTES);
            System.arraycopy(sealed, 0, out, SALT_BYTES + NONCE_BYTES, sealed.length);
            return out;
        } catch (GeneralSecurityException e) {
            throw new GameException(source + ": encryption failed", e);
        }
    }

    private static byte[] decrypt(byte[] input, String passphrase, String source) {
        if (passphrase == null) {
            throw new GameException(source + ": save is encrypted but no passphrase is configured");
        }
        if (input.length < SALT_BYTES + NONCE_BYTES + 16) {
            throw new GameException(source + ": truncated encrypted payload");
        }
        byte[] salt = java.util.Arrays.copyOfRange(input, 0, SALT_BYTES);
        byte[] nonce = java.util.Arrays.copyOfRange(input, SALT_BYTES, SALT_BYTES + NONCE_BYTES);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(passphrase, salt), new GCMParameterSpec(TAG_BITS, nonce));
            return cipher.doFinal(input, SALT_BYTES + NONCE_BYTES, input.length - SALT_BYTES - NONCE_BYTES);
        } catch (javax.crypto.AEADBadTagException e) {
            throw new GameException(source + ": authentication failed (wrong passphrase or tampered save)", e);
        } catch (GeneralSecurityException e) {
            throw new GameException(source + ": decryption failed", e);
        }
    }

    private static SecretKeySpec key(String passphrase, byte[] salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, 256);
        try {
            byte[] bits = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return new SecretKeySpec(bits, "AES");
        } finally {
            spec.clearPassword();
        }
    }
}

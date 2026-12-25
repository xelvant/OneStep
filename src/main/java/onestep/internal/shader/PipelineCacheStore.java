package onestep.internal.shader;

import onestep.core.GameException;
import onestep.core.Log;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;

/**
 * Persists a Vulkan pipeline cache with OneStep's own validation envelope.
 *
 * <p>Header (little endian): magic, version, 16 device-UUID bytes, payload
 * length, CRC32 of the payload. Foreign, corrupt or cross-device caches are
 * discarded before their payload ever reaches Vulkan. Header validation is pure
 * and works headlessly; the VkDevice-touching methods are no-ops when no device
 * is supplied.</p>
 */
public final class PipelineCacheStore {

    public static final int MAGIC = 0x4F4E5331; // 'ON S1'
    public static final int VERSION = 1;
    public static final int HEADER_SIZE = 32;

    private final Path file;
    private final AtomicInteger loads = new AtomicInteger();
    private final AtomicInteger saves = new AtomicInteger();
    private final AtomicInteger rejected = new AtomicInteger();

    public PipelineCacheStore() { this(SpirvCache.defaultDirectory().resolve("pipeline-cache.bin")); }

    public PipelineCacheStore(Path file) {
        this.file = file.toAbsolutePath().normalize();
    }

    public Path file() { return file; }

    /** Creates a VkPipelineCache, seeding it with a valid persisted payload if present. */
    public long create(VkDevice device, UUID deviceUuid) {
        if (device == null) return 0L;
        byte[] payload = null;
        if (Files.isRegularFile(file)) {
            try {
                payload = payload(Files.readAllBytes(file), deviceUuid);
                if (payload == null) rejected.incrementAndGet();
            } catch (Throwable t) {
                payload = null;
                rejected.incrementAndGet();
            }
            if (payload == null) deleteQuietly(file);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineCacheCreateInfo info = VkPipelineCacheCreateInfo.calloc(stack);
            info.sType$Default();
            if (payload != null && payload.length > 0) {
                ByteBuffer initial = stack.malloc(payload.length);
                initial.put(payload).flip();
                info.pInitialData(initial);
                loads.incrementAndGet();
            }
            LongBuffer handle = stack.mallocLong(1);
            int result = VK10.vkCreatePipelineCache(device, info, null, handle);
            if (result != VK10.VK_SUCCESS) {
                throw new GameException("vkCreatePipelineCache failed: " + result);
            }
            return handle.get(0);
        }
    }

    /** Reads the driver's opaque cache data and writes it with our envelope. */
    public void save(VkDevice device, long cache, UUID deviceUuid) {
        if (device == null || cache == 0L) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer size = stack.mallocPointer(1);
            int result = VK10.vkGetPipelineCacheData(device, cache, size, null);
            if (result != VK10.VK_SUCCESS && result != VK10.VK_INCOMPLETE) return;
            long dataSize = size.get(0);
            if (dataSize <= 0 || dataSize > Integer.MAX_VALUE) return;
            ByteBuffer data = stack.malloc((int) dataSize);
            result = VK10.vkGetPipelineCacheData(device, cache, size, data);
            if (result != VK10.VK_SUCCESS && result != VK10.VK_INCOMPLETE) return;
            byte[] payload = new byte[data.remaining()];
            data.get(payload);
            Files.createDirectories(file.getParent());
            writeAtomic(wrap(payload, deviceUuid));
            saves.incrementAndGet();
        } catch (Throwable t) {
            Log.warn("[PipelineCacheStore] save failed: %s", t.getMessage());
        }
    }

    public void destroy(VkDevice device, long cache) {
        if (device != null && cache != 0L) VK10.vkDestroyPipelineCache(device, cache, null);
    }

    /** Validates the envelope and returns the opaque Vulkan payload, or null. */
    public static byte[] payload(byte[] bytes, UUID expectedUuid) {
        if (bytes == null || bytes.length < HEADER_SIZE) return null;
        try {
            ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            if (buffer.getInt() != MAGIC) return null;
            if (buffer.getInt() != VERSION) return null;
            byte[] uuid = new byte[16];
            buffer.get(uuid);
            if (expectedUuid != null && !Arrays.equals(uuid, uuidBytes(expectedUuid))) return null;
            int length = buffer.getInt();
            int checksum = buffer.getInt();
            if (length < 0 || length != bytes.length - HEADER_SIZE) return null;
            CRC32 crc = new CRC32();
            crc.update(bytes, HEADER_SIZE, length);
            if ((int) crc.getValue() != checksum) return null;
            return Arrays.copyOfRange(bytes, HEADER_SIZE, bytes.length);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean valid(byte[] bytes, UUID expectedUuid) {
        return payload(bytes, expectedUuid) != null;
    }

    /** Builds a valid envelope around an opaque driver payload (also used by tests). */
    public static byte[] wrap(byte[] payload, UUID deviceUuid) {
        byte[] body = payload == null ? new byte[0] : payload;
        ByteBuffer out = ByteBuffer.allocate(HEADER_SIZE + body.length).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(MAGIC);
        out.putInt(VERSION);
        out.put(uuidBytes(deviceUuid));
        out.putInt(body.length);
        CRC32 crc = new CRC32();
        crc.update(body, 0, body.length);
        out.putInt((int) crc.getValue());
        out.put(body);
        return out.array();
    }

    public String stats() {
        return "PipelineCacheStore: file=" + file + " loads=" + loads.get()
                + " saves=" + saves.get() + " rejected=" + rejected.get();
    }

    private void writeAtomic(byte[] bytes) throws IOException {
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(temp, bytes);
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static byte[] uuidBytes(UUID uuid) {
        if (uuid == null) return new byte[16];
        ByteBuffer out = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        out.putLong(uuid.getMostSignificantBits());
        out.putLong(uuid.getLeastSignificantBits());
        return out.array();
    }

    private static void deleteQuietly(Path path) {
        try { Files.deleteIfExists(path); }
        catch (Throwable ignored) { }
    }
}

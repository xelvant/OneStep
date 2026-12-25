package onestep.io;

import onestep.core.GameException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IoTransportTests {
    @Test
    void compressionRoundTrips() {
        byte[] data = "M7 deflate/gzip round trip".repeat(40).getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(data, Compress.inflate(Compress.deflate(data)));
        assertArrayEquals(data, Compress.gunzip(Compress.gzip(data)));
    }

    @Test
    void inflateGuardRejectsBomb() {
        long original = IoLimits.maxInflateBytes;
        try {
            IoLimits.maxInflateBytes = 16;
            byte[] bomb = Compress.deflate(new byte[1024]);
            GameException e = assertThrows(GameException.class, () -> Compress.inflate(bomb));
            assertTrue(e.getMessage().contains("size limit"));
        } finally {
            IoLimits.maxInflateBytes = original;
        }
    }

    @Test
    void zipReadWriteAndTraversalGuard() throws Exception {
        Path dir = java.nio.file.Files.createTempDirectory("onestep-zip-test");
        Path zip = dir.resolve("pack.zip");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("a/b.txt", "hello".getBytes(StandardCharsets.UTF_8));
        Zip.write(zip, entries);
        assertEquals("hello", new String(Zip.read(zip).get("a/b.txt"), StandardCharsets.UTF_8));

        Path evil = dir.resolve("evil.zip");
        Map<String, byte[]> bad = new LinkedHashMap<>();
        bad.put("../escape.txt", new byte[]{1});
        assertThrows(GameException.class, () -> Zip.write(evil, bad));

        java.nio.file.Files.deleteIfExists(zip);
        java.nio.file.Files.deleteIfExists(evil);
        java.nio.file.Files.deleteIfExists(dir);
    }

    @Test
    void atomicWriteAndHash() throws Exception {
        Path dir = java.nio.file.Files.createTempDirectory("onestep-files-test");
        Path file = dir.resolve("value.txt");
        onestep.io.Files.atomicWrite(file, "one".getBytes(StandardCharsets.UTF_8), true);
        onestep.io.Files.atomicWrite(file, "two".getBytes(StandardCharsets.UTF_8), true);
        assertEquals("two", new String(onestep.io.Files.readBytes(file), StandardCharsets.UTF_8));
        assertTrue(java.nio.file.Files.exists(dir.resolve("value.txt.bak")));
        assertEquals(64, onestep.io.Files.hash(file).length());
        java.nio.file.Files.deleteIfExists(file);
        java.nio.file.Files.deleteIfExists(dir.resolve("value.txt.bak"));
        java.nio.file.Files.deleteIfExists(dir);
    }
}

package onestep.io;

import onestep.core.GameException;
import onestep.math.Color;
import onestep.math.Vec3;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IoCoreTests {
    @Test
    void byteWriterReaderRoundTrip() {
        ByteWriter w = ByteWriter.create()
                .writeInt(0x12345678)
                .writeVarint(300)
                .writeZigzag(-42)
                .writeString("héllo")
                .writeVec3(new Vec3(1f, 2f, 3f))
                .writeColor(Color.rgb(0.1f, 0.2f, 0.3f));
        ByteReader r = ByteReader.of(w.toBytes(), "roundtrip.bin");

        assertEquals(0x12345678, r.readInt());
        assertEquals(300, r.readVarint());
        assertEquals(-42, r.readZigzag());
        assertEquals("héllo", r.readString());
        Vec3 v = r.readVec3();
        assertEquals(1f, v.x, 1e-6f);
        assertEquals(2f, v.y, 1e-6f);
        assertEquals(3f, v.z, 1e-6f);
        Color c = r.readColor();
        assertEquals(0.1f, c.r, 1e-6f);
        assertEquals(0.2f, c.g, 1e-6f);
        assertEquals(0.3f, c.b, 1e-6f);
        assertEquals(0, r.remaining());
    }

    @Test
    void bigEndianSwitchIsSymmetric() {
        byte[] bytes = ByteWriter.create().bigEndian().writeInt(0x01020304).toBytes();
        assertArrayEquals(new byte[]{1, 2, 3, 4}, bytes);
        assertEquals(0x01020304, ByteReader.of(bytes, "be.bin").bigEndian().readInt());
    }

    @Test
    void truncatedInputNamesSource() {
        ByteReader r = ByteReader.of(new byte[]{1, 2}, "short.bin");
        GameException e = assertThrows(GameException.class, r::readInt);
        assertTrue(e.getMessage().contains("short.bin"));
        assertTrue(e.getMessage().contains("truncated"));
    }

    @Test
    void pathsRejectTraversalAndAbsoluteLocations() {
        assertEquals("a/b/c.txt", IoPaths.safeRelative("a/../a/b/c.txt", "pack.zip"));
        assertThrows(GameException.class, () -> IoPaths.safeRelative("../secret.txt", "pack.zip"));
        assertThrows(GameException.class, () -> IoPaths.safeRelative("/etc/passwd", "pack.zip"));
        assertThrows(GameException.class, () -> IoPaths.safeRelative("C:/secret.txt", "pack.zip"));
    }

    @Test
    void registryRoundTripsCustomFormat() {
        IO.registerLoader("m7t", (in, name) -> new String(in.readAllBytes(), StandardCharsets.UTF_8));
        IO.registerExporter("m7t", (value, out, name) ->
                out.write(((String) value).getBytes(StandardCharsets.UTF_8)));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        IO.save("payload", out, "test.m7t");
        String loaded = IO.load(new ByteArrayInputStream(out.toByteArray()), "test.m7t", String.class);
        assertEquals("payload", loaded);
        assertTrue(IO.canRead("m7t"));
        assertTrue(IO.canWrite("m7t"));
        assertTrue(IO.supported().stream().anyMatch(f -> f.extension().equals("m7t")));
        assertFalse(IO.canRead("definitely-not-registered"));
    }
}

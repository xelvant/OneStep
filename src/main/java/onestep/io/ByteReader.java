package onestep.io;

import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec3;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;

/** Bounds-safe little-endian byte reader with an optional big-endian switch. */
public final class ByteReader {
    private final byte[] data;
    private final int base;
    private final int limit;
    private int position;
    private boolean bigEndian;
    private final String source;

    private ByteReader(byte[] data, int off, int len, String source) {
        if (data == null || off < 0 || len < 0 || (long) off + len > data.length) {
            throw new onestep.core.GameException(source + ": invalid byte range");
        }
        this.data = data;
        this.base = off;
        this.limit = off + len;
        this.position = off;
        this.source = source;
    }

    public static ByteReader of(byte[] bytes) { return new ByteReader(bytes, 0, bytes.length, "bytes"); }
    public static ByteReader of(byte[] bytes, String source) { return new ByteReader(bytes, 0, bytes.length, source); }
    public static ByteReader wrap(byte[] bytes, int off, int len, String source) { return new ByteReader(bytes, off, len, source); }

    public ByteReader bigEndian() { bigEndian = true; return this; }
    public ByteReader littleEndian() { bigEndian = false; return this; }
    public boolean isBigEndian() { return bigEndian; }
    public String source() { return source; }

    public int position() { return position - base; }
    public int remaining() { return limit - position; }

    public ByteReader seek(int pos) {
        if (pos < 0 || pos > remaining()) fail("seek " + pos + " out of range");
        position = base + pos;
        return this;
    }

    public ByteReader skip(int count) {
        require(count);
        position += count;
        return this;
    }

    public ByteReader align(int alignment) {
        if (alignment <= 0) fail("invalid alignment " + alignment);
        int pad = (alignment - (position - base) % alignment) % alignment;
        if (pad > 0) skip(pad);
        return this;
    }

    private void require(int count) {
        if (count < 0 || count > remaining()) fail("truncated read of " + count + " bytes");
    }

    private void fail(String problem) {
        throw new onestep.core.GameException(source + ": " + problem);
    }

    public int readU8() { require(1); return data[position++] & 0xFF; }
    public int readByte() { return (byte) readU8(); }

    public int readShort() {
        require(2);
        int a = data[position++] & 0xFF;
        int b = data[position++] & 0xFF;
        return bigEndian ? (a << 8) | b : (b << 8) | a;
    }

    public int readInt() {
        require(4);
        int v = 0;
        if (bigEndian) {
            for (int i = 0; i < 4; i++) v = (v << 8) | (data[position++] & 0xFF);
        } else {
            for (int i = 0; i < 4; i++) v |= (data[position++] & 0xFF) << (i * 8);
        }
        return v;
    }

    public long readLong() {
        require(8);
        long v = 0;
        if (bigEndian) {
            for (int i = 0; i < 8; i++) v = (v << 8) | (data[position++] & 0xFFL);
        } else {
            for (int i = 0; i < 8; i++) v |= (data[position++] & 0xFFL) << (i * 8);
        }
        return v;
    }

    public float readFloat() { return Float.intBitsToFloat(readInt()); }
    public double readDouble() { return Double.longBitsToDouble(readLong()); }

    public long readVarint() {
        long result = 0;
        for (int shift = 0; shift < 70; shift += 7) {
            int b = readU8();
            result |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                if (shift > 63 && result != 0) fail("varint overflow");
                return result;
            }
        }
        fail("varint too long");
        return 0;
    }

    public long readZigzag() {
        long n = readVarint();
        return (n >>> 1) ^ -(n & 1L);
    }

    public byte[] readBytes(int count) {
        require(count);
        byte[] out = Arrays.copyOfRange(data, position, position + count);
        position += count;
        return out;
    }

    public void readBytes(byte[] out, int off, int len) {
        if (out == null || off < 0 || len < 0 || off + len > out.length) fail("invalid destination range");
        require(len);
        System.arraycopy(data, position, out, off, len);
        position += len;
    }

    public String readString() {
        long len = readVarint();
        if (len > IoLimits.maxStringBytes) fail("string length " + len + " exceeds limit " + IoLimits.maxStringBytes);
        byte[] bytes = readBytes((int) len);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public Vec3 readVec3() { return new Vec3(readFloat(), readFloat(), readFloat()); }
    public Color readColor() { return new Color(readFloat(), readFloat(), readFloat(), readFloat()); }
    public Aabb readAabb() {
        return new Aabb(readFloat(), readFloat(), readFloat(), readFloat(), readFloat(), readFloat());
    }

    /** Immutable slice view of {@code len} bytes at the current position. */
    public ByteReader slice(int len) {
        require(len);
        ByteReader r = new ByteReader(data, position, len, source);
        position += len;
        return r;
    }

    public long crc32() {
        CRC32 crc = new CRC32();
        crc.update(data, base, remaining());
        return crc.getValue();
    }
}

package onestep.io;

import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec3;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;

/** Bounds-safe little-endian byte writer with an optional big-endian switch. */
public final class ByteWriter {
    private byte[] data;
    private int position;
    private boolean bigEndian;

    private ByteWriter(int capacity) { data = new byte[Math.max(16, capacity)]; }

    public static ByteWriter create() { return new ByteWriter(256); }
    public static ByteWriter create(int capacity) { return new ByteWriter(capacity); }

    public ByteWriter bigEndian() { bigEndian = true; return this; }
    public ByteWriter littleEndian() { bigEndian = false; return this; }
    public boolean isBigEndian() { return bigEndian; }

    public int position() { return position; }

    public ByteWriter seek(int pos) {
        if (pos < 0 || pos > data.length) throw new onestep.core.GameException("ByteWriter: seek " + pos + " out of range");
        position = pos;
        return this;
    }

    public ByteWriter align(int alignment) {
        if (alignment <= 0) throw new onestep.core.GameException("ByteWriter: invalid alignment " + alignment);
        while (position % alignment != 0) writeByte(0);
        return this;
    }

    public ByteWriter skip(int count) {
        if (count < 0) throw new onestep.core.GameException("ByteWriter: negative skip");
        ensure(count);
        Arrays.fill(data, position, position + count, (byte) 0);
        position += count;
        return this;
    }

    private void ensure(int extra) {
        long needed = (long) position + extra;
        if (needed > IoLimits.maxDecodedBytes) {
            throw new onestep.core.GameException("ByteWriter: buffer exceeds limit " + IoLimits.maxDecodedBytes);
        }
        if (needed <= data.length) return;
        int cap = data.length;
        while (cap < needed) {
            long next = (long) cap * 2;
            cap = next > IoLimits.maxDecodedBytes ? (int) IoLimits.maxDecodedBytes : (int) next;
        }
        data = Arrays.copyOf(data, cap);
    }

    public ByteWriter writeByte(int v) { ensure(1); data[position++] = (byte) v; return this; }
    public ByteWriter writeU8(int v) { return writeByte(v & 0xFF); }

    public ByteWriter writeShort(int v) {
        ensure(2);
        if (bigEndian) { data[position++] = (byte) (v >>> 8); data[position++] = (byte) v; }
        else { data[position++] = (byte) v; data[position++] = (byte) (v >>> 8); }
        return this;
    }

    public ByteWriter writeInt(int v) {
        ensure(4);
        if (bigEndian) {
            data[position++] = (byte) (v >>> 24); data[position++] = (byte) (v >>> 16);
            data[position++] = (byte) (v >>> 8); data[position++] = (byte) v;
        } else {
            data[position++] = (byte) v; data[position++] = (byte) (v >>> 8);
            data[position++] = (byte) (v >>> 16); data[position++] = (byte) (v >>> 24);
        }
        return this;
    }

    public ByteWriter writeLong(long v) {
        ensure(8);
        for (int i = 0; i < 8; i++) {
            int shift = bigEndian ? (56 - i * 8) : (i * 8);
            data[position++] = (byte) (v >>> shift);
        }
        return this;
    }

    public ByteWriter writeFloat(float v) { return writeInt(Float.floatToRawIntBits(v)); }
    public ByteWriter writeDouble(double v) { return writeLong(Double.doubleToRawLongBits(v)); }

    /** Unsigned LEB128. */
    public ByteWriter writeVarint(long value) {
        if (value < 0) throw new onestep.core.GameException("ByteWriter: negative varint " + value);
        do {
            int b = (int) (value & 0x7F);
            value >>>= 7;
            writeByte(value != 0 ? b | 0x80 : b);
        } while (value != 0);
        return this;
    }

    public ByteWriter writeZigzag(long value) { return writeVarint((value << 1) ^ (value >> 63)); }

    public ByteWriter writeBytes(byte[] bytes) { return writeBytes(bytes, 0, bytes.length); }

    public ByteWriter writeBytes(byte[] bytes, int off, int len) {
        if (bytes == null || off < 0 || len < 0 || off + len > bytes.length) {
            throw new onestep.core.GameException("ByteWriter: invalid byte range");
        }
        ensure(len);
        System.arraycopy(bytes, off, data, position, len);
        position += len;
        return this;
    }

    public ByteWriter writeString(String value) {
        byte[] utf = value.getBytes(StandardCharsets.UTF_8);
        if (utf.length > IoLimits.maxStringBytes) {
            throw new onestep.core.GameException("ByteWriter: string exceeds limit " + IoLimits.maxStringBytes);
        }
        writeVarint(utf.length);
        return writeBytes(utf);
    }

    public ByteWriter writeVec3(Vec3 v) { return writeFloat(v.x).writeFloat(v.y).writeFloat(v.z); }
    public ByteWriter writeColor(Color c) { return writeFloat(c.r).writeFloat(c.g).writeFloat(c.b).writeFloat(c.a); }
    public ByteWriter writeAabb(Aabb b) {
        return writeFloat(b.minX).writeFloat(b.minY).writeFloat(b.minZ)
                .writeFloat(b.maxX).writeFloat(b.maxY).writeFloat(b.maxZ);
    }

    public byte[] toBytes() { return Arrays.copyOf(data, position); }

    /** CRC32 over the bytes written so far. */
    public long crc32() {
        CRC32 crc = new CRC32();
        crc.update(data, 0, position);
        return crc.getValue();
    }

    /** Immutable view of the already-written bytes; later writes do not affect it. */
    public ByteReader reader() { return ByteReader.of(toBytes()); }
}

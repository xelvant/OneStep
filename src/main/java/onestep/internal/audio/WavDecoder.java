package onestep.internal.audio;

import onestep.core.GameException;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** WAV parser: PCM 8/16/24/32, IEEE float 32/64, WAVE_FORMAT_EXTENSIBLE, chunk skipping and smpl loops. */
public final class WavDecoder implements Decoder {
    /** Header-only metadata. */
    public static final class Info {
        public final String format;
        public final int channels;
        public final int sampleRate;
        public final int bitsPerSample;
        public final long frames;
        public final float duration;
        Info(String format, int channels, int sampleRate, int bitsPerSample, long frames) {
            this.format = format;
            this.channels = channels;
            this.sampleRate = sampleRate;
            this.bitsPerSample = bitsPerSample;
            this.frames = frames;
            this.duration = frames / (float) Math.max(1, sampleRate);
        }
    }

    private final String name;
    private final Pcm pcm;
    private long cursor;

    private WavDecoder(String name, Pcm pcm) {
        this.name = name;
        this.pcm = pcm;
    }

    public static Info info(byte[] bytes, String name) {
        Header h = parse(bytes, name);
        return new Info(h.description, h.channels, h.sampleRate, h.bits, h.frames);
    }

    public static Pcm decode(byte[] bytes, String name) {
        Header h = parse(bytes, name);
        float[] raw = new float[(int) h.frames * h.channels];
        ByteBuffer data = ByteBuffer.wrap(bytes, h.dataOffset, h.dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        int n = raw.length;
        boolean integer = h.format == 1 || h.format == 0xFFFE && h.subFormat == 1;
        for (int i = 0; i < n; i++) {
            switch (h.bits) {
                case 8 -> raw[i] = integer
                        ? (Byte.toUnsignedInt(data.get()) - 128) / 128f
                        : data.get() / 128f;
                case 16 -> raw[i] = integer
                        ? data.getShort() / 32768f
                        : halfToFloat(data.getShort());
                case 24 -> raw[i] = integer
                        ? readInt24(data) / 8388608f
                        : readFloat24(data);
                case 32 -> raw[i] = integer
                        ? data.getInt() / 2147483648f
                        : data.getFloat();
                case 64 -> raw[i] = (float) data.getDouble();
                default -> throw new GameException("WAV '" + name + "': unsupported bit depth " + h.bits);
            }
        }
        int target = h.channels > 2 ? 2 : h.channels;
        return new Pcm(AudioUtil.downmix(raw, h.channels, target), target, h.sampleRate,
                h.loopStart, h.loopEnd);
    }

    public static Decoder open(byte[] bytes, String name) { return new WavDecoder(name, decode(bytes, name)); }

    private static float readInt24(ByteBuffer b) {
        int v = Byte.toUnsignedInt(b.get()) | (Byte.toUnsignedInt(b.get()) << 8) | ((int) b.get() << 16);
        return v / 8388608f;
    }

    private static float readFloat24(ByteBuffer b) {
        int v = Byte.toUnsignedInt(b.get()) | (Byte.toUnsignedInt(b.get()) << 8) | ((int) b.get() << 16);
        if ((v & 0x800000) != 0) v |= 0xFF000000;
        return Float.intBitsToFloat(v << 8);
    }

    private static float halfToFloat(short h) {
        int sign = (h & 0x8000) << 16;
        int exp = (h >> 10) & 0x1F, mant = h & 0x3FF;
        if (exp == 0) return Float.intBitsToFloat(sign | (mant == 0 ? 0 : (mant << 13)));
        if (exp == 0x1F) return Float.intBitsToFloat(sign | 0x7F800000 | (mant << 13));
        return Float.intBitsToFloat(sign | ((exp + 112) << 23) | (mant << 13));
    }

    private static Header parse(byte[] bytes, String name) {
        if (bytes.length < 12) throw new GameException("WAV '" + name + "': file is too short");
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (tag(b, 0) != 0x46464952) throw new GameException("WAV '" + name + "': missing RIFF header");
        if (tag(b, 8) != 0x45564157) throw new GameException("WAV '" + name + "': missing WAVE form");
        int format = 0, channels = 0, sampleRate = 0, bits = 0, subFormat = 0;
        int dataOffset = -1, dataBytes = 0, loopStart = -1, loopEnd = -1;
        int pos = 12;
        while (pos + 8 <= bytes.length) {
            int id = tag(b, pos), size = b.getInt(pos + 4);
            int body = pos + 8;
            if (size < 0 || body + size > bytes.length) {
                throw new GameException("WAV '" + name + "': truncated chunk at " + pos);
            }
            if (id == 0x20746D66) { // fmt 
                if (size < 16) throw new GameException("WAV '" + name + "': fmt chunk too short");
                format = b.getShort(body) & 0xFFFF;
                channels = b.getShort(body + 2) & 0xFFFF;
                sampleRate = b.getInt(body + 4);
                bits = b.getShort(body + 14) & 0xFFFF;
                if (format == 0xFFFE && size >= 40) subFormat = b.getShort(body + 24) & 0xFFFF;
            } else if (id == 0x61746164) { // data
                dataOffset = body;
                dataBytes = size;
            } else if (id == 0x6C706D73 && size >= 40) { // smpl
                int loops = b.getInt(body + 28);
                if (loops > 0 && size >= 36 + 24) {
                    loopStart = b.getInt(body + 36 + 8);
                    loopEnd = b.getInt(body + 36 + 12);
                }
            }
            pos = body + size + (size & 1);
        }
        if (format == 0 || channels <= 0 || sampleRate <= 0 || bits <= 0) {
            throw new GameException("WAV '" + name + "': missing or invalid fmt chunk");
        }
        if (dataOffset < 0) throw new GameException("WAV '" + name + "': missing data chunk");
        if (format != 1 && format != 3 && !(format == 0xFFFE && (subFormat == 1 || subFormat == 3))) {
            throw new GameException("WAV '" + name + "': unsupported format tag " + format);
        }
        if (bits != 8 && bits != 16 && bits != 24 && bits != 32 && bits != 64) {
            throw new GameException("WAV '" + name + "': unsupported bit depth " + bits);
        }
        int blockAlign = Math.max(1, channels * bits / 8);
        long frames = dataBytes / blockAlign;
        if (frames <= 0) throw new GameException("WAV '" + name + "': empty data chunk");
        if (loopEnd > frames) loopEnd = (int) frames;
        String description = (format == 3 || subFormat == 3) ? "IEEE_FLOAT" : "PCM";
        return new Header(format, subFormat, description, channels, sampleRate, bits,
                dataOffset, dataBytes, loopStart, loopEnd, frames);
    }

    private static int tag(ByteBuffer b, int at) {
        return (Byte.toUnsignedInt(b.get(at)))
                | (Byte.toUnsignedInt(b.get(at + 1)) << 8)
                | (Byte.toUnsignedInt(b.get(at + 2)) << 16)
                | (Byte.toUnsignedInt(b.get(at + 3)) << 24);
    }

    private static String fourcc(int tag) {
        return new String(new byte[]{(byte) tag, (byte) (tag >> 8), (byte) (tag >> 16), (byte) (tag >> 24)},
                StandardCharsets.US_ASCII);
    }

    private static final class Header {
        final int format, subFormat, channels, sampleRate, bits, dataOffset, dataBytes, loopStart, loopEnd;
        final String description;
        final long frames;
        Header(int format, int subFormat, String description, int channels, int sampleRate, int bits,
               int dataOffset, int dataBytes, int loopStart, int loopEnd, long frames) {
            this.format = format; this.subFormat = subFormat; this.description = description;
            this.channels = channels; this.sampleRate = sampleRate; this.bits = bits;
            this.dataOffset = dataOffset; this.dataBytes = dataBytes;
            this.loopStart = loopStart; this.loopEnd = loopEnd; this.frames = frames;
        }
    }

    @Override public int channels() { return pcm.channels; }
    @Override public int sampleRate() { return pcm.sampleRate; }
    @Override public long frames() { return pcm.frames(); }
    @Override public long position() { return cursor; }
    @Override public boolean seek(long frame) {
        if (frame < 0 || frame > pcm.frames()) return false;
        cursor = frame;
        return true;
    }
    @Override public int read(float[] out, int offset, int frames) {
        int available = (int) Math.min(frames, pcm.frames() - cursor);
        if (available <= 0) return -1;
        System.arraycopy(pcm.samples, (int) cursor * pcm.channels, out, offset, available * pcm.channels);
        cursor += available;
        return available;
    }
    @Override public long loopStart() { return pcm.loopStartFrame; }
    @Override public long loopEnd() { return pcm.loopEndFrame; }
    @Override public void close() { cursor = pcm.frames(); }
}

package onestep.internal.audio;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.BitstreamException;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;
import onestep.core.GameException;

import java.io.ByteArrayInputStream;

/**
 * MPEG Layer I/II/III decoder backed by JLayer. Supports full decode, header scanning and
 * sample-accurate seeking by rebuilding the bitstream at the requested PCM frame.
 * Decoded samples are always interleaved and downmixed to at most stereo.
 */
public final class Mp3Decoder implements Decoder {
    private final String name;
    private final byte[] bytes;
    private final int channels, sampleRate;
    private final long frames;
    private final int sinkChannels;
    private final float[] framePcm;

    private Bitstream stream;
    private javazoom.jl.decoder.Decoder decoder;
    private int pendingOffset, pendingFrames;
    private long cursor;
    private boolean closed, eof;

    private Mp3Decoder(String name, byte[] bytes) {
        if (bytes == null || bytes.length < 4) throw new GameException("MP3 '" + name + "': empty data");
        this.name = name == null || name.isBlank() ? "mp3" : name;
        this.bytes = bytes.clone();
        Scan scan = scan(this.bytes, this.name);
        this.channels = scan.channels;
        this.sampleRate = scan.sampleRate;
        this.frames = scan.frames;
        this.sinkChannels = Math.min(2, channels);
        this.framePcm = new float[1152 * sinkChannels];
        resetStream();
    }

    /** Returns true when the bytes start with an ID3 tag or a raw MPEG frame sync. */
    public static boolean isMp3(byte[] bytes) {
        if (bytes == null || bytes.length < 3) return false;
        boolean id3 = bytes[0] == 'I' && bytes[1] == 'D' && bytes[2] == '3';
        boolean sync = (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xE0) == 0xE0;
        return id3 || sync;
    }

    public static Info info(byte[] bytes, String name) {
        Mp3Decoder d = new Mp3Decoder(name, bytes);
        try {
            return new Info(d.channels, d.sampleRate, d.frames);
        } finally {
            d.close();
        }
    }

    public static Pcm decode(byte[] bytes, String name) {
        Mp3Decoder d = new Mp3Decoder(name, bytes);
        try {
            long capacity = Math.min(d.frames, Integer.MAX_VALUE / Math.max(1, d.sinkChannels));
            float[] all = new float[(int) capacity * d.sinkChannels];
            int off = 0;
            while (off < all.length) {
                int wanted = Math.min(4096, (all.length - off) / d.sinkChannels);
                int got = d.read(all, off, wanted);
                if (got <= 0) break;
                off += got * d.sinkChannels;
            }
            if (off < all.length) {
                float[] exact = new float[off];
                System.arraycopy(all, 0, exact, 0, off);
                all = exact;
            }
            return new Pcm(all, d.sinkChannels, d.sampleRate);
        } finally {
            d.close();
        }
    }

    public static Decoder open(byte[] bytes, String name) { return new Mp3Decoder(name, bytes); }

    @Override public int channels() { return channels; }
    @Override public int sampleRate() { return sampleRate; }
    @Override public long frames() { return frames; }
    @Override public long position() { return cursor; }
    @Override public long loopStart() { return -1; }
    @Override public long loopEnd() { return -1; }

    @Override public boolean seek(long frame) {
        if (closed || frame < 0 || frame > frames) return false;
        resetStream();
        cursor = frame;
        if (frame == frames) {
            eof = true;
            return true;
        }
        long remaining = frame;
        try {
            while (true) {
                Header header = stream.readFrame();
                if (header == null) return false;
                int perFrame = samplesPerFrame(header);
                if (remaining >= perFrame) {
                    // Decode skipped frames too: MPEG bit reservoirs survive the seek.
                    convertFrame(header);
                    remaining -= perFrame;
                    stream.closeFrame();
                    continue;
                }
                pendingFrames = convertFrame(header);
                pendingOffset = (int) remaining;
                stream.closeFrame();
                return true;
            }
        } catch (BitstreamException e) {
            throw new GameException("MP3 '" + name + "': seek failed", e);
        }
    }

    @Override public int read(float[] out, int offset, int wantedFrames) {
        if (closed || out == null || offset < 0 || offset >= out.length
                || wantedFrames <= 0 || cursor >= frames) return -1;
        int maxFrames = Math.min(wantedFrames, (out.length - offset) / sinkChannels);
        int total = 0;
        while (total < maxFrames) {
            if (pendingFrames <= 0 && !loadNextFrame()) break;
            int take = Math.min(pendingFrames - pendingOffset, maxFrames - total);
            if (take <= 0) break;
            System.arraycopy(framePcm, pendingOffset * sinkChannels,
                    out, offset + total * sinkChannels, take * sinkChannels);
            pendingOffset += take;
            if (pendingOffset >= pendingFrames) {
                pendingOffset = 0;
                pendingFrames = 0;
            }
            total += take;
        }
        if (total <= 0) return -1;
        cursor += total;
        return total;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        closeStream();
    }

    private void resetStream() {
        closeStream();
        stream = new Bitstream(new ByteArrayInputStream(bytes));
        decoder = new javazoom.jl.decoder.Decoder();
        pendingOffset = 0;
        pendingFrames = 0;
        eof = false;
    }

    private void closeStream() {
        if (stream != null) {
            try { stream.close(); } catch (BitstreamException ignored) { }
            stream = null;
        }
        decoder = null;
    }

    private boolean loadNextFrame() {
        if (eof || stream == null) return false;
        Header header;
        try {
            header = stream.readFrame();
        } catch (BitstreamException e) {
            throw new GameException("MP3 '" + name + "': read failed", e);
        }
        if (header == null) {
            eof = true;
            return false;
        }
        pendingFrames = convertFrame(header);
        pendingOffset = 0;
        try { stream.closeFrame(); } catch (RuntimeException ignored) { }
        return true;
    }

    private int convertFrame(Header header) {
        try {
            SampleBuffer buffer = (SampleBuffer) decoder.decodeFrame(header, stream);
            short[] pcm = buffer.getBuffer();
            int shorts = Math.max(0, Math.min(buffer.getBufferLength(), pcm.length));
            int sourceChannels = Math.max(1, decoder.getOutputChannels());
            int count = shorts / sourceChannels;
            int write = 0;
            for (int i = 0; i < count; i++) {
                if (sourceChannels == 1) {
                    framePcm[write++] = pcm[i] / 32768f;
                } else if (sinkChannels == 1) {
                    framePcm[write++] = (pcm[i * sourceChannels] + pcm[i * sourceChannels + 1]) / 65536f;
                } else {
                    framePcm[write++] = pcm[i * sourceChannels] / 32768f;
                    framePcm[write++] = pcm[i * sourceChannels + 1] / 32768f;
                }
            }
            return count;
        } catch (javazoom.jl.decoder.DecoderException e) {
            throw new GameException("MP3 '" + name + "': JLayer decode failed", e);
        }
    }

    private static Scan scan(byte[] bytes, String name) {
        Bitstream stream = null;
        try {
            stream = new Bitstream(new ByteArrayInputStream(bytes));
            Header first = null;
            long totalFrames = 0;
            Header header;
            while ((header = stream.readFrame()) != null) {
                if (first == null) first = header;
                totalFrames += samplesPerFrame(header);
                stream.closeFrame();
            }
            if (first == null) throw new GameException("MP3 '" + name + "': no MPEG frames found");
            int rate = first.frequency();
            if (rate <= 0) throw new GameException("MP3 '" + name + "': invalid sample rate " + rate);
            int ch = first.mode() == Header.SINGLE_CHANNEL ? 1 : 2;
            return new Scan(ch, rate, totalFrames);
        } catch (BitstreamException e) {
            throw new GameException("MP3 '" + name + "': JLayer scan failed", e);
        } finally {
            if (stream != null) {
                try { stream.close(); } catch (BitstreamException ignored) { }
            }
        }
    }

    private static int samplesPerFrame(Header header) {
        int layer = header.layer();
        if (layer == 1) return 384;
        int version = header.version();
        if (layer == 2) return version == Header.MPEG1 ? 1152 : 384;
        return version == Header.MPEG1 ? 1152 : 576;
    }

    private static final class Scan {
        final int channels, sampleRate;
        final long frames;
        Scan(int channels, int sampleRate, long frames) {
            this.channels = channels;
            this.sampleRate = sampleRate;
            this.frames = frames;
        }
    }

    /** MP3 header metadata. */
    public static final class Info {
        public final int channels, sampleRate;
        public final long frames;
        public final float duration;
        Info(int channels, int sampleRate, long frames) {
            this.channels = channels;
            this.sampleRate = sampleRate;
            this.frames = frames;
            this.duration = frames / (float) Math.max(1, sampleRate);
        }
    }
}

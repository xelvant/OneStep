package onestep.internal.audio;

import onestep.core.GameException;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/** OGG Vorbis decoding through STBVorbis. Supports full decode and streaming reads. */
public final class OggDecoder implements Decoder {
    private final String name;
    private final ByteBuffer file;
    private final long context;
    private final int channels, sampleRate;
    private final long frames;
    private final FloatBuffer scratch;
    private final float[] multiScratch;
    private long cursor;
    private boolean closed;

    private OggDecoder(String name, byte[] bytes) {
        this.name = name;
        this.file = MemoryUtil.memAlloc(Math.max(1, bytes.length));
        this.file.put(bytes).flip();
        long ctx = 0L;
        int ch = 0;
        int rate = 0;
        int length = 0;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer errorOut = stack.mallocInt(1);
            ctx = STBVorbis.stb_vorbis_open_memory(file, errorOut, null);
            if (ctx == 0L) throw new GameException("OGG '" + name + "': STBVorbis error " + errorOut.get(0));
            STBVorbisInfo info = STBVorbisInfo.calloc(stack);
            STBVorbis.stb_vorbis_get_info(ctx, info);
            // stb_vorbis_open_memory's third parameter is an error code, not channels.
            // The real channel count comes from stb_vorbis_get_info.
            ch = info.channels();
            if (ch <= 0 || ch > 8) throw new GameException("OGG '" + name + "': unsupported channel count " + ch);
            rate = info.sample_rate();
            length = Math.max(0, STBVorbis.stb_vorbis_stream_length_in_samples(ctx));
        } catch (Throwable t) {
            if (ctx != 0L) STBVorbis.stb_vorbis_close(ctx);
            MemoryUtil.memFree(file);
            if (t instanceof GameException e) throw e;
            throw new GameException("OGG '" + name + "': STBVorbis failed", t);
        }
        this.context = ctx;
        this.channels = ch;
        this.sampleRate = rate;
        this.frames = length;
        this.scratch = MemoryUtil.memAllocFloat(4096 * Math.max(1, ch));
        this.multiScratch = ch > 2 ? new float[4096 * ch] : null;
    }

    public static Info info(byte[] bytes, String name) {
        OggDecoder d = new OggDecoder(name, bytes);
        Info result = new Info(d.channels, d.sampleRate, d.frames);
        d.close();
        return result;
    }

    public static Pcm decode(byte[] bytes, String name) {
        OggDecoder d = new OggDecoder(name, bytes);
        try {
            int srcChannels = d.channels;
            int target = srcChannels > 2 ? 2 : srcChannels;
            float[] all = new float[(int) d.frames * srcChannels];
            int off = 0;
            while (off < all.length) {
                int wanted = Math.min(d.scratch.capacity(), all.length - off);
                d.scratch.clear();
                d.scratch.limit(wanted);
                // stb_vorbis returns frames PER CHANNEL, not a total float count.
                int gotFrames = STBVorbis.stb_vorbis_get_samples_float_interleaved(
                        d.context, srcChannels, d.scratch);
                if (gotFrames <= 0) break;
                d.scratch.position(0);
                d.scratch.get(all, off, gotFrames * srcChannels);
                off += gotFrames * srcChannels;
                d.cursor += gotFrames;
            }
            if (off < all.length) {
                float[] exact = new float[off];
                System.arraycopy(all, 0, exact, 0, off);
                all = exact;
            }
            return new Pcm(AudioUtil.downmix(all, srcChannels, target), target, d.sampleRate);
        } finally {
            d.close();
        }
    }

    public static Decoder open(byte[] bytes, String name) { return new OggDecoder(name, bytes); }

    @Override public int channels() { return channels; }
    @Override public int sampleRate() { return sampleRate; }
    @Override public long frames() { return frames; }
    @Override public long position() { return cursor; }
    @Override public long loopStart() { return -1; }
    @Override public long loopEnd() { return -1; }
    @Override public boolean seek(long frame) {
        if (frame < 0 || frame > frames) return false;
        boolean ok = STBVorbis.stb_vorbis_seek_frame(context, (int) frame);
        if (ok) cursor = frame;
        return ok;
    }

    @Override public int read(float[] out, int offset, int wantedFrames) {
        if (closed || wantedFrames <= 0 || cursor >= frames) return -1;
        int sinkChannels = Math.min(2, channels);
        int maxFrames = Math.min(wantedFrames, (out.length - offset) / sinkChannels);
        int totalFrames = 0;
        // Fill the whole chunk so the streamer always has a generous buffer margin.
        while (totalFrames < maxFrames) {
            int want = Math.min(scratch.capacity() / channels, maxFrames - totalFrames);
            scratch.clear();
            scratch.limit(want * channels);
            // stb_vorbis returns frames PER CHANNEL, not a total float count.
            int gotFrames = STBVorbis.stb_vorbis_get_samples_float_interleaved(context, channels, scratch);
            if (gotFrames <= 0) break;
            scratch.position(0);
            if (channels > 2) {
                scratch.get(multiScratch, 0, gotFrames * channels);
                System.arraycopy(AudioUtil.downmix(multiScratch, channels, 2), 0,
                        out, offset + totalFrames * 2, gotFrames * 2);
            } else {
                scratch.get(out, offset + totalFrames * channels, gotFrames * channels);
            }
            totalFrames += gotFrames;
        }
        if (totalFrames <= 0) return -1;
        cursor += totalFrames;
        return totalFrames;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        STBVorbis.stb_vorbis_close(context);
        MemoryUtil.memFree(scratch);
        MemoryUtil.memFree(file);
    }

    /** OGG header metadata. */
    public static final class Info {
        public final int channels, sampleRate;
        public final long frames;
        public final float duration;
        Info(int channels, int sampleRate, long frames) {
            this.channels = channels; this.sampleRate = sampleRate; this.frames = frames;
            this.duration = frames / (float) Math.max(1, sampleRate);
        }
    }
}

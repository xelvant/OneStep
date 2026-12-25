package onestep.internal.audio;

import onestep.audio.Music;
import onestep.core.Log;

import java.util.Arrays;

/**
 * Streaming state for one music stream.
 *
 * <p>Three roles never overlap: the game thread changes controls, one decoder thread
 * fills preallocated PCM chunks, and one audio thread (about 100 Hz) only recycles OpenAL
 * buffers. Handoff uses a small monitor and reused arrays, so no per-frame heap allocation
 * occurs in any role.</p>
 */
public final class StreamHandle {
    public final Music owner;
    public final int[] buffers;
    public final int bufferFrames;
    public final float[][] chunks;
    public final int[] chunkFrames;
    public final float[] silence;
    private final float[] monoChunk;
    private final int[] queuedFrames;
    private int chunkRead, chunkWrite, chunkCount, queueHead, queueCount;

    public int source;
    public Decoder decoder;
    public Thread decoderThread;
    public volatile boolean playing, paused, stopRequested, finished, dead, started, looping;
    public volatile float volume = 1f, busGain = 1f, fadeFrom = 1f, fadeTo = 1f, fadeTime, fadeElapsed;
    public volatile float tempo = 1f;
    public volatile long loopStart = -1, loopEnd = -1, pendingSeek = -1;
    public long readFrames, consumedFrames;
    public volatile int pendingBeatIndex = -1;
    public int underruns;
    public int bpm;
    public int lastBeatIndex = -1;

    public StreamHandle(Music owner, AudioBackend backend, Decoder decoder, int bufferCount, int bufferFrames) {
        this.owner = owner;
        this.decoder = decoder;
        this.bufferFrames = Math.max(256, bufferFrames);
        int n = Math.max(2, bufferCount);
        this.buffers = new int[n];
        this.chunks = new float[n][this.bufferFrames * 2];
        this.chunkFrames = new int[n];
        this.queuedFrames = new int[n + 1];
        this.silence = new float[this.bufferFrames * 2];
        this.monoChunk = new float[this.bufferFrames];
        for (int i = 0; i < n; i++) buffers[i] = backend.createBuffer(2, decoder == null ? 48000 : decoder.sampleRate(), null);
        this.source = backend.createSource();
    }

    public int channels() { return decoder == null ? 2 : decoder.channels(); }
    public int sampleRate() { return decoder == null ? 48000 : decoder.sampleRate(); }
    public long frames() { return decoder == null ? 0 : decoder.frames(); }

    /** Decoder-thread body. Blocks without allocation when the chunk ring is full. */
    public void decodeLoop() {
        try {
            while (!stopRequested) {
                synchronized (this) {
                    while (chunkCount >= chunks.length - 1 && !stopRequested) wait(20);
                    if (stopRequested) break;
                }
                if (pendingSeek >= 0) {
                    long target = pendingSeek;
                    pendingSeek = -1;
                    if (decoder.seek(target)) {
                        synchronized (this) {
                            chunkRead = chunkWrite = chunkCount = 0;
                            readFrames = target;
                        }
                    }
                }
                int idx = chunkWrite;
                int wanted = bufferFrames;
                if (looping && loopEnd > loopStart && loopEnd > 0 && readFrames + wanted > loopEnd) {
                    wanted = (int) Math.max(1, loopEnd - readFrames);
                }
                int got = channels() == 1
                        ? decoder.read(monoChunk, 0, wanted)
                        : decoder.read(chunks[idx], 0, wanted);
                if (got <= 0) {
                    long restart = loopStart >= 0 ? loopStart : 0;
                    if (looping && decoder.seek(restart)) {
                        readFrames = restart;
                        synchronized (this) { consumedFrames = restart; }
                        continue;
                    }
                    finished = true;
                    synchronized (this) { notifyAll(); }
                    synchronized (this) {
                        while (!stopRequested && pendingSeek < 0 && chunkCount == 0) wait(20);
                    }
                    continue;
                }
                if (channels() == 1) {
                    for (int i = 0; i < got; i++) {
                        float v = monoChunk[i];
                        chunks[idx][i * 2] = v;
                        chunks[idx][i * 2 + 1] = v;
                    }
                }
                chunkFrames[idx] = got;
                synchronized (this) {
                    chunkWrite = (chunkWrite + 1) % chunks.length;
                    chunkCount++;
                    readFrames += got;
                    notifyAll();
                }
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            java.io.StringWriter sw = new java.io.StringWriter();
            t.printStackTrace(new java.io.PrintWriter(sw));
            Log.warn("Music decoder stopped: %s\n%s", t.getMessage(), sw);
        } finally {
            finished = true;
        }
    }

    /** Audio-thread refill. Never allocates and never touches the decoder. */
    public void refill(AudioBackend backend) {
        if (!playing || paused || dead || decoder == null) return;
        if (!started) {
            synchronized (this) {
                while (chunkCount > 0 && queueCount < buffers.length - 1) {
                    int frames = takeChunk();
                    if (frames <= 0) break;
                    float[] chunk = chunks[(chunkRead - 1 + chunks.length) % chunks.length];
                    int slot = (queueHead + queueCount) % buffers.length;
                    backend.uploadBuffer(buffers[slot], 2, sampleRate(), chunk, frames);
                    backend.queue(source, buffers[slot]);
                    pushQueued(frames);
                }
            }
            if (queueCount > 0) {
                started = true;
                backend.play(source);
            }
        }
        int processed = backend.processed(source);
        while (processed-- > 0) {
            int buffer = backend.unqueue(source);
            if (buffer <= 0) continue;
            int queuedFrames = popQueued();
            float[] chunk = null;
            // Keep the ring slot reserved until upload finishes. Freeing it before the
            // upload let the decoder overwrite chunkRead while OpenAL was reading it.
            synchronized (this) {
                if (chunkCount > 0) {
                    chunk = chunks[chunkRead];
                    queuedFrames = chunkFrames[chunkRead];
                }
            }
            if (chunk != null) {
                backend.uploadBuffer(buffer, 2, sampleRate(), chunk, queuedFrames);
                backend.queue(source, buffer);
                pushQueued(queuedFrames);
                synchronized (this) {
                    chunkRead = (chunkRead + 1) % chunks.length;
                    chunkCount--;
                    notifyAll();
                }
            } else {
                int silentFrames = bufferFrames;
                backend.uploadBuffer(buffer, 2, sampleRate(), silence, silentFrames);
                backend.queue(source, buffer);
                pushQueued(silentFrames);
                underruns++;
                if (underruns == 1 || (underruns & (underruns - 1)) == 0) {
                    Log.warn("Music stream underrun: %s (%d total)",
                            owner == null ? "stream" : owner.name(), underruns);
                }
            }
        }
        // A source that drained its queue goes to AL_STOPPED; replay once refilled.
        if (queueCount > 0 && !backend.playing(source)) backend.play(source);
        if (bpm > 0) {
            int beat = (int) (positionSeconds() * bpm / 60f);
            if (beat != lastBeatIndex) {
                lastBeatIndex = beat;
                pendingBeatIndex = beat;
            }
        }
        if (finished && queueCount == 0 && chunkCount == 0) playing = false;
    }

    private int takeChunk() {
        if (chunkCount <= 0) return 0;
        int frames = chunkFrames[chunkRead];
        chunkRead = (chunkRead + 1) % chunks.length;
        chunkCount--;
        return frames;
    }

    private void pushQueued(int frames) {
        int idx = (queueHead + queueCount) % queuedFrames.length;
        queuedFrames[idx] = frames;
        queueCount++;
        consumedFrames += frames;
    }

    private int popQueued() {
        if (queueCount <= 0) return 0;
        int frames = queuedFrames[queueHead];
        queueHead = (queueHead + 1) % queuedFrames.length;
        queueCount--;
        return frames;
    }

    public int queuedBuffers() { return queueCount; }
    public int decodedChunks() { return chunkCount; }

    public float positionSeconds() { return consumedFrames / (float) Math.max(1, sampleRate()); }
    public float durationSeconds() { return frames() / (float) Math.max(1, sampleRate()); }

    public void requestSeek(float seconds) {
        synchronized (this) {
            pendingSeek = (long) (Math.max(0f, seconds) * sampleRate());
            chunkRead = chunkWrite = chunkCount = 0;
            consumedFrames = pendingSeek;
            lastBeatIndex = -1;
            notifyAll();
        }
    }

    public void resetQueue(AudioBackend backend) {
        backend.stop(source);
        backend.clearQueued(source);
        synchronized (this) {
            chunkRead = chunkWrite = chunkCount = 0;
            queueHead = queueCount = 0;
            readFrames = consumedFrames = 0;
            started = false;
            finished = false;
            lastBeatIndex = -1;
            notifyAll();
        }
    }

    public void dispose(AudioBackend backend) {
        stopRequested = true;
        synchronized (this) { notifyAll(); }
        if (decoderThread != null && decoderThread != Thread.currentThread()) {
            try { decoderThread.interrupt(); } catch (Throwable ignored) { }
        }
        backend.stop(source);
        backend.clearQueued(source);
        backend.deleteSource(source);
        for (int b : buffers) backend.deleteBuffer(b);
        if (decoder != null) decoder.close();
        decoder = null;
        dead = true;
    }

    /** Fills a scratch silence buffer; used by tests that exercise underrun handling. */
    public void clearSilence() { Arrays.fill(silence, 0f); }
}

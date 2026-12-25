package onestep.audio;

import onestep.internal.audio.Mp3Decoder;
import onestep.internal.audio.OggDecoder;
import onestep.internal.audio.WavDecoder;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Audio file reading and WAV writing. WAV, OGG and MP3 decode; only WAV encoding is supported. */
public final class AudioIO {
    private AudioIO() { }

    public static List<String> supported() { return List.of("wav (read/write)", "ogg (read)", "mp3 (read)"); }

    public static Sound read(byte[] bytes, String name) {
        if (bytes == null || bytes.length < 4) throw new IllegalArgumentException("empty audio data");
        if (bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F') {
            return Sound.fromPcm(name == null ? "wav" : name, WavDecoder.decode(bytes, name));
        }
        if (bytes[0] == 'O' && bytes[1] == 'g' && bytes[2] == 'g' && bytes[3] == 'S') {
            return Sound.fromPcm(name == null ? "ogg" : name, OggDecoder.decode(bytes, name));
        }
        if (Mp3Decoder.isMp3(bytes)) {
            return Sound.fromPcm(name == null ? "mp3" : name, Mp3Decoder.decode(bytes, name));
        }
        throw new IllegalArgumentException("unsupported audio format: " + name);
    }

    public static Sound read(Path path) throws IOException {
        String name = path.getFileName().toString();
        return read(Files.readAllBytes(path), name);
    }

    public static String info(byte[] bytes, String name) {
        if (bytes != null && bytes.length >= 4 && bytes[0] == 'R' && bytes[1] == 'I') {
            WavDecoder.Info i = WavDecoder.info(bytes, name);
            return String.format("%s %dch %dHz %d-bit %.3fs", i.format, i.channels,
                    i.sampleRate, i.bitsPerSample, i.duration);
        }
        if (bytes != null && bytes.length >= 4 && bytes[0] == 'O' && bytes[1] == 'g') {
            OggDecoder.Info i = OggDecoder.info(bytes, name);
            return String.format("VORBIS %dch %dHz %.3fs", i.channels, i.sampleRate, i.duration);
        }
        if (Mp3Decoder.isMp3(bytes)) {
            Mp3Decoder.Info i = Mp3Decoder.info(bytes, name);
            return String.format("MPEG %dch %dHz %.3fs", i.channels, i.sampleRate, i.duration);
        }
        return "unknown";
    }

    /** Writes 16-bit PCM WAV. Conversion happens here, never in the runtime. */
    public static void writeWav(Sound sound, Path path) throws IOException {
        try (OutputStream out = Files.newOutputStream(path)) { writeWav(sound, out); }
    }
    public static void writeWav(Sound sound, OutputStream out) throws IOException {
        if (sound == null) throw new IllegalArgumentException("sound is null");
        int channels = Math.max(1, sound.channels());
        int frames = sound.frames();
        int dataBytes = frames * channels * 2;
        ByteBuffer b = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'R', 'I', 'F', 'F'});
        b.putInt(36 + dataBytes);
        b.put(new byte[]{'W', 'A', 'V', 'E'});
        b.put(new byte[]{'f', 'm', 't', ' '});
        b.putInt(16); b.putShort((short) 1); b.putShort((short) channels);
        b.putInt(sound.sampleRate()); b.putInt(sound.sampleRate() * channels * 2);
        b.putShort((short) (channels * 2)); b.putShort((short) 16);
        b.put(new byte[]{'d', 'a', 't', 'a'});
        b.putInt(dataBytes);
        float[] pcm = sound.pcm.samples;
        for (int i = 0; i < pcm.length; i++) {
            float v = onestep.internal.audio.AudioUtil.clamp(pcm[i], -1f, 1f);
            b.putShort((short) (v < 0f ? v * 32768f : v * 32767f));
        }
        out.write(b.array());
    }
}

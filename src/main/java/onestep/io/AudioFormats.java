package onestep.io;

import onestep.audio.AudioIO;
import onestep.audio.Sound;

/** Registers the existing M6 AudioIO formats through the generic IO registry. */
public final class AudioFormats {
    private AudioFormats() { }

    /** Called reflectively by IOBuiltins. */
    public static void registerIO() {
        IO.registerLoader("wav", (in, name) -> AudioIO.read(in.readAllBytes(), name));
        IO.registerLoader("ogg", (in, name) -> AudioIO.read(in.readAllBytes(), name));
        IO.registerLoader("mp3", (in, name) -> AudioIO.read(in.readAllBytes(), name));
        IO.registerExporter("wav", (Sound sound, java.io.OutputStream out, String name) ->
                AudioIO.writeWav(sound, out));
    }
}

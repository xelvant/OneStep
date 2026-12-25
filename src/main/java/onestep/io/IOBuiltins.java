package onestep.io;

import onestep.core.GameException;

import java.lang.reflect.Method;

/** Registers built-in M7 formats through the public IO registry. */
final class IOBuiltins {
    private static final String[] FORMAT_CLASSES = {
            "onestep.io.Compress",
            "onestep.io.Zip",
            "onestep.io.Data",
            "onestep.io.Json",
            "onestep.io.Table",
            "onestep.io.ImageIO2",
            "onestep.io.TextureIO",
            "onestep.io.ModelIO",
            "onestep.io.VoxIO",
            "onestep.io.Schematic",
            "onestep.io.FontIO",
            "onestep.io.SpriteIO",
            "onestep.io.TilemapIO",
            "onestep.io.AudioFormats"
    };

    private IOBuiltins() { }

    static void register() {
        for (String name : FORMAT_CLASSES) {
            try {
                Class<?> type = Class.forName(name, true, IO.class.getClassLoader());
                Method register = type.getMethod("registerIO");
                register.invoke(null);
            } catch (ClassNotFoundException ignored) {
                // Optional built-in not present in this build.
            } catch (ReflectiveOperationException e) {
                throw new GameException("IO: cannot register " + name, e);
            }
        }
    }
}

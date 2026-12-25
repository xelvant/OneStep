package onestep.io;

import onestep.core.GameException;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * Native file dialogs via LWJGL tinyfd when the optional {@code lwjgl-tinyfd} module is present.
 *
 * <p>These methods must be called from the main thread: they block until the native dialog is
 * dismissed, so calling them from the game loop freezes rendering for that time. A cancelled
 * dialog, or a build without tinyfd, returns {@code null}.
 */
public final class FileDialog {
    private static final String TINYFD = "org.lwjgl.util.tinyfd.TinyFileDialogs";

    private FileDialog() { }

    /** Opens a single-file dialog; {@code filters} is a {@code ;} or {@code |} separated list. */
    public static String open(String filters) {
        return call("tinyfd_openFileDialog", 5,
                "Open file", "", patterns(filters), description(filters), Boolean.FALSE);
    }

    /** Opens a save dialog seeded with {@code defaultName}. */
    public static String save(String defaultName, String filters) {
        return call("tinyfd_saveFileDialog", 4,
                "Save file", defaultName == null ? "" : defaultName, patterns(filters), description(filters));
    }

    /** Opens a folder-selection dialog. */
    public static String pickFolder() {
        return call("tinyfd_selectFolderDialog", 2, "Select folder", "");
    }

    private static String call(String name, int parameterCount, Object... args) {
        Class<?> type;
        try {
            type = Class.forName(TINYFD, true, FileDialog.class.getClassLoader());
        } catch (Throwable unavailable) {
            return null;
        }
        Method method = find(type, name, parameterCount);
        if (method == null) return null;
        try {
            Object result = method.invoke(null, args);
            return result instanceof String text ? text : null;
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new GameException("FileDialog: native " + name + " failed: " + cause.getMessage(), cause);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new GameException("FileDialog: cannot invoke " + name + ": " + e.getMessage(), e);
        }
    }

    private static Method find(Class<?> type, String name, int parameterCount) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameterCount
                    && Modifier.isStatic(method.getModifiers())) return method;
        }
        return null;
    }

    private static String[] patterns(String filters) {
        if (filters == null || filters.isBlank()) return null;
        List<String> out = new ArrayList<>();
        for (String part : filters.split("[;|]")) {
            String value = part.trim();
            if (value.isEmpty()) continue;
            if (value.startsWith("*.")) out.add(value);
            else if (value.startsWith(".")) out.add("*" + value);
            else out.add("*." + value);
        }
        return out.isEmpty() ? null : out.toArray(String[]::new);
    }

    private static String description(String filters) {
        if (filters == null || filters.isBlank()) return null;
        return filters.replace(';', ' ').replace('|', ' ').trim();
    }
}

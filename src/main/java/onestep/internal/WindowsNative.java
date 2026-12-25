package onestep.internal;

import onestep.core.Config;
import onestep.core.Log;
import onestep.math.Color;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.Library;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.system.libffi.FFICIF;
import org.lwjgl.system.libffi.FFIType;
import org.lwjgl.system.libffi.LibFFI;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.system.MemoryUtil.memAddress;

/**
 * Small Windows-only native bridge for window colours.
 *
 * <p>Uses LWJGL's bundled libffi, so no extra dependency is required. Every entry
 * point is guarded by {@link Config#isWindows()} and fails softly: a missing DWM
 * API, denied registry write or older Windows build simply leaves the OS default
 * in place. Nothing here is called on Linux/macOS.</p>
 */
public final class WindowsNative {
    private static final Map<String, SharedLibrary> LIBRARIES = new HashMap<>();
    private static final Map<String, Long> FUNCTIONS = new HashMap<>();

    // DWMWA_* values from dwmapi.h.
    private static final int DWMWA_BORDER_COLOR = 34;
    private static final int DWMWA_CAPTION_COLOR = 35;

    // Registry constants.
    private static final long HKEY_CURRENT_USER = 0x80000001L;
    private static final int KEY_SET_VALUE = 0x0002;
    private static final int REG_DWORD = 4;

    // SendMessageTimeout constants.
    private static final long HWND_BROADCAST = 0xFFFFL;
    private static final int WM_SETTINGCHANGE = 0x001A;
    private static final int SMTO_ABORTIFHUNG = 0x0002;

    private WindowsNative() {}

    /** Applies a per-window caption/border colour through DWM. */
    public static boolean applyTitleBarColor(long hwnd, Color color) {
        if (!Config.isWindows() || hwnd == 0 || color == null) return false;
        int colorRef = colorRef(color);
        boolean border = setDwmColor(hwnd, DWMWA_BORDER_COLOR, colorRef);
        boolean caption = setDwmColor(hwnd, DWMWA_CAPTION_COLOR, colorRef);
        return border && caption;
    }

    /**
     * Applies the system taskbar/Start accent. This is intentionally opt-in and
     * Windows-only: it writes the current user's personalisation keys.
     */
    public static boolean applyTaskbarAccent(Color color) {
        if (!Config.isWindows() || color == null) return false;
        int abgr = abgr(color);
        boolean ok = true;
        ok &= setRegistryDword("Software\\Microsoft\\Windows\\DWM", "AccentColor", abgr);
        ok &= setRegistryDword("Software\\Microsoft\\Windows\\DWM", "ColorizationColor", abgr);
        ok &= setRegistryDword("Software\\Microsoft\\Windows\\DWM", "ColorizationAfterglow", abgr);
        ok &= setRegistryDword("Software\\Microsoft\\Windows\\DWM", "EnableWindowColorization", 1);
        ok &= setRegistryDword("Software\\Microsoft\\Windows\\DWM", "ColorPrevalence", 1);
        ok &= setRegistryDword("Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                "ColorPrevalence", 1);
        ok &= setRegistryDword("Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\Accent",
                "AccentColorMenu", abgr);
        ok &= setRegistryDword("Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\Accent",
                "StartColorMenu", abgr);
        broadcastImmersiveColorSet();
        return ok;
    }

    private static boolean setDwmColor(long hwnd, int attribute, int colorRef) {
        long fn = function("dwmapi", "DwmSetWindowAttribute");
        if (fn == 0) return false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer hWnd = stack.mallocLong(1).put(0, hwnd);
            IntBuffer attr = stack.mallocInt(1).put(0, attribute);
            IntBuffer color = stack.mallocInt(1).put(0, colorRef);
            IntBuffer size = stack.mallocInt(1).put(0, 4);
            // libffi dereferences each avalue before placing it in the register.
            // A pointer argument therefore needs a pointer-sized slot holding the address.
            PointerBuffer colorPtr = stack.pointers(memAddress(color));
            int hr = callInt(stack, fn, LibFFI.ffi_type_sint32,
                    new FFIType[]{LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint32,
                            LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint32},
                    memAddress(hWnd), memAddress(attr), memAddress(colorPtr), memAddress(size));
            if (hr < 0) Log.warn("DWM colour attribute %d returned HRESULT %08x", attribute, hr);
            return hr >= 0;
        } catch (Throwable t) {
            Log.warn("Failed to set DWM colour attribute %d", attribute, t);
            return false;
        }
    }

    private static boolean setRegistryDword(String subKey, String name, int value) {
        long open = function("advapi32", "RegOpenKeyExW");
        long set = function("advapi32", "RegSetValueExW");
        long close = function("advapi32", "RegCloseKey");
        if (open == 0 || set == 0 || close == 0) return false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer key = stack.UTF16(subKey, true);
            LongBuffer root = stack.mallocLong(1).put(0, HKEY_CURRENT_USER);
            IntBuffer options = stack.mallocInt(1).put(0, 0);
            IntBuffer access = stack.mallocInt(1).put(0, KEY_SET_VALUE);
            LongBuffer handle = stack.mallocLong(1);
            PointerBuffer keyPtr = stack.pointers(memAddress(key));
            PointerBuffer handlePtr = stack.pointers(memAddress(handle));
            int opened = callInt(stack, open, LibFFI.ffi_type_sint32,
                    new FFIType[]{LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer,
                            LibFFI.ffi_type_uint32, LibFFI.ffi_type_uint32,
                            LibFFI.ffi_type_pointer},
                    memAddress(root), memAddress(keyPtr), memAddress(options),
                    memAddress(access), memAddress(handlePtr));
            if (opened != 0) {
                Log.warn("Could not open HKCU\\%s (error %d)", subKey, opened);
                return false;
            }
            try {
                ByteBuffer valueName = stack.UTF16(name, true);
                IntBuffer reserved = stack.mallocInt(1).put(0, 0);
                IntBuffer type = stack.mallocInt(1).put(0, REG_DWORD);
                IntBuffer data = stack.mallocInt(1).put(0, value);
                IntBuffer bytes = stack.mallocInt(1).put(0, 4);
                PointerBuffer namePtr = stack.pointers(memAddress(valueName));
                PointerBuffer dataPtr = stack.pointers(memAddress(data));
                int written = callInt(stack, set, LibFFI.ffi_type_sint32,
                        new FFIType[]{LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer,
                                LibFFI.ffi_type_uint32, LibFFI.ffi_type_uint32,
                                LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint32},
                        memAddress(handle), memAddress(namePtr), memAddress(reserved),
                        memAddress(type), memAddress(dataPtr), memAddress(bytes));
                if (written != 0) Log.warn("Could not set Windows colour value %s (error %d)", name, written);
                return written == 0;
            } finally {
                callInt(stack, close, LibFFI.ffi_type_sint32,
                        new FFIType[]{LibFFI.ffi_type_pointer}, memAddress(handle));
            }
        } catch (Throwable t) {
            Log.warn("Failed to write Windows colour value %s", name, t);
            return false;
        }
    }

    /** Tells Explorer to reload personalisation colours without a logout. */
    private static void broadcastImmersiveColorSet() {
        long fn = function("user32", "SendMessageTimeoutW");
        if (fn == 0) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer hwnd = stack.mallocLong(1).put(0, HWND_BROADCAST);
            IntBuffer message = stack.mallocInt(1).put(0, WM_SETTINGCHANGE);
            LongBuffer wParam = stack.mallocLong(1).put(0, 0L);
            ByteBuffer section = stack.UTF16("ImmersiveColorSet", true);
            IntBuffer flags = stack.mallocInt(1).put(0, SMTO_ABORTIFHUNG);
            IntBuffer timeout = stack.mallocInt(1).put(0, 1000);
            LongBuffer result = stack.mallocLong(1);
            PointerBuffer sectionPtr = stack.pointers(memAddress(section));
            PointerBuffer resultPtr = stack.pointers(memAddress(result));
            callLong(stack, fn, LibFFI.ffi_type_pointer,
                    new FFIType[]{LibFFI.ffi_type_pointer, LibFFI.ffi_type_uint32,
                            LibFFI.ffi_type_pointer, LibFFI.ffi_type_pointer,
                            LibFFI.ffi_type_uint32, LibFFI.ffi_type_uint32,
                            LibFFI.ffi_type_pointer},
                    memAddress(hwnd), memAddress(message), memAddress(wParam),
                    memAddress(sectionPtr), memAddress(flags), memAddress(timeout),
                    memAddress(resultPtr));
        } catch (Throwable t) {
            Log.warn("Failed to refresh Windows accent colour", t);
        }
    }

    /** COLORREF: 0x00BBGGRR, used by DWM's SetWindowAttribute. */
    private static int colorRef(Color c) {
        return channel(c.r) << 16 | channel(c.g) << 8 | channel(c.b);
    }

    /** ABGR: 0xFFBBGGRR, used by the personalisation registry values. */
    private static int abgr(Color c) {
        return 0xFF000000 | colorRef(c);
    }

    private static int channel(float f) {
        return Math.max(0, Math.min(255, Math.round(f * 255f)));
    }

    private static int callInt(MemoryStack stack, long fn, FFIType result,
                               FFIType[] types, long... values) {
        return (int) call(stack, fn, result, types, values, false);
    }

    private static long callLong(MemoryStack stack, long fn, FFIType result,
                                 FFIType[] types, long... values) {
        return call(stack, fn, result, types, values, true);
    }

    private static long call(MemoryStack stack, long fn, FFIType result,
                             FFIType[] types, long[] values, boolean wideReturn) {
        FFICIF cif = FFICIF.malloc(stack);
        PointerBuffer argTypes = stack.mallocPointer(types.length);
        for (int i = 0; i < types.length; i++) argTypes.put(i, types[i].address());
        argTypes.limit(types.length);
        int prepared = LibFFI.ffi_prep_cif(cif, LibFFI.FFI_DEFAULT_ABI, result, argTypes);
        if (prepared != LibFFI.FFI_OK) {
            Log.warn("libffi could not prepare Windows call (%d)", prepared);
            return wideReturn ? -1L : Integer.MIN_VALUE;
        }
        PointerBuffer arguments = stack.mallocPointer(values.length);
        for (int i = 0; i < values.length; i++) arguments.put(i, values[i]);
        arguments.limit(values.length);
        ByteBuffer returnValue = stack.malloc(8);
        LibFFI.ffi_call(cif, fn, returnValue, arguments);
        return wideReturn ? returnValue.getLong(0) : returnValue.getInt(0);
    }

    private static long function(String library, String name) {
        String key = library + "!" + name;
        Long cached = FUNCTIONS.get(key);
        if (cached != null) return cached;
        SharedLibrary lib = LIBRARIES.get(library);
        if (lib == null) {
            try {
                lib = Library.loadNative(library, library);
                LIBRARIES.put(library, lib);
            } catch (Throwable t) {
                Log.warn("Windows library %s is unavailable", library, t);
                FUNCTIONS.put(key, 0L);
                return 0L;
            }
        }
        long address;
        try {
            address = lib.getFunctionAddress(name);
        } catch (Throwable t) {
            Log.warn("Windows function %s!%s is unavailable", library, name, t);
            address = 0L;
        }
        FUNCTIONS.put(key, address);
        return address;
    }
}

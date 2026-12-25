package onestep.audio;

/** Device enumeration result. Contains no backend-native types. */
public final class AudioDeviceInfo {
    public final int index;
    public final String name;
    public final boolean current;
    public final String extensions;

    public AudioDeviceInfo(int index, String name, boolean current, String extensions) {
        this.index = index;
        this.name = name == null ? "unknown" : name;
        this.current = current;
        this.extensions = extensions == null ? "" : extensions;
    }

    @Override public String toString() { return name + " [index=" + index + (current ? ", current" : "") + "]"; }
}

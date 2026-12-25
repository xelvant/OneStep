package onestep.audio.events;

/** Emitted when the audio device changes or disconnects. */
public final class DeviceChanged {
    public final String device;
    public final boolean disconnected;
    public DeviceChanged(String device, boolean disconnected) {
        this.device = device; this.disconnected = disconnected;
    }
}

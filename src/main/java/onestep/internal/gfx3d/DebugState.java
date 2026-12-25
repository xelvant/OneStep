package onestep.internal.gfx3d;

import java.util.function.Consumer;

/**
 * M3x debug toggles, fixed-size category timers, graph rings and console commands.
 * All storage is preallocated; registration happens at setup, not per frame.
 */
public final class DebugState {
    private static final DebugState INSTANCE = new DebugState();
    private static final int MAX_TIMERS = 32;
    private static final int MAX_GRAPHS = 24;
    private static final int GRAPH_SAMPLES = 64;
    private static final int MAX_COMMANDS = 32;
    private static final int MAX_CATEGORIES = 32;
    private static final String[] EMPTY_ARGS = new String[0];

    public boolean wireframe;
    public boolean showNormals;
    public boolean showChunks;
    public boolean showBounds;
    public boolean showLights;
    public boolean overlay;
    public boolean console;
    public boolean freezeCulling;

    private final String[] timerNames = new String[MAX_TIMERS];
    private final long[] timerStart = new long[MAX_TIMERS];
    private final long[] timerTotal = new long[MAX_TIMERS];
    private final int[] timerCalls = new int[MAX_TIMERS];
    private int timerCount;

    private final String[] graphNames = new String[MAX_GRAPHS];
    private final float[][] graphValues = new float[MAX_GRAPHS][GRAPH_SAMPLES];
    private final int[] graphHead = new int[MAX_GRAPHS];
    private final int[] graphCount = new int[MAX_GRAPHS];
    private int graphCountSlots;

    private final String[] commandNames = new String[MAX_COMMANDS];
    private final Consumer<String[]>[] commandHandlers = newConsumerArray(MAX_COMMANDS);
    private int commandCount;
    private final String[] categoryNames = new String[MAX_CATEGORIES];
    private final boolean[] categoryFlags = new boolean[MAX_CATEGORIES];
    private int categoryCount;

    public static DebugState instance() { return INSTANCE; }

    private DebugState() { }

    /** Thin named enable flags used by M3c lighting/nav/physics debug overlays. */
    public void show(String name, boolean on) {
        if (name == null) return;
        for (int i = 0; i < categoryCount; i++) {
            if (name.equals(categoryNames[i])) { categoryFlags[i] = on; return; }
        }
        if (categoryCount >= MAX_CATEGORIES) return;
        categoryNames[categoryCount] = name;
        categoryFlags[categoryCount] = on;
        categoryCount++;
    }

    public void hide(String name) { show(name, false); }

    public boolean categoryEnabled(String name) {
        for (int i = 0; i < categoryCount; i++) if (name.equals(categoryNames[i])) return categoryFlags[i];
        return true;
    }

    @SuppressWarnings("unchecked")
    private static Consumer<String[]>[] newConsumerArray(int n) {
        return (Consumer<String[]>[]) new Consumer<?>[n];
    }

    public void begin(String name) {
        if (name == null) return;
        int i = timerSlot(name, true);
        if (i >= 0) timerStart[i] = System.nanoTime();
    }

    public void end(String name) {
        if (name == null) return;
        int i = timerSlot(name, false);
        if (i < 0 || timerStart[i] == 0L) return;
        timerTotal[i] += System.nanoTime() - timerStart[i];
        timerCalls[i]++;
        timerStart[i] = 0L;
    }

    /** Milliseconds per call for a registered category, or 0 when never sampled. */
    public float timing(String name) {
        int i = timerSlot(name, false);
        if (i < 0 || timerCalls[i] == 0) return 0f;
        return (float) (timerTotal[i] / 1_000_000.0) / timerCalls[i];
    }

    public void graph(String name, float value) {
        if (name == null) return;
        int i = graphSlot(name, true);
        if (i < 0) return;
        graphValues[i][graphHead[i]] = value;
        graphHead[i] = (graphHead[i] + 1) % GRAPH_SAMPLES;
        graphCount[i] = Math.min(GRAPH_SAMPLES, graphCount[i] + 1);
    }

    public float graphLast(String name) {
        int i = graphSlot(name, false);
        if (i < 0 || graphCount[i] == 0) return 0f;
        return graphValues[i][(graphHead[i] + GRAPH_SAMPLES - 1) % GRAPH_SAMPLES];
    }

    public float graphAverage(String name) {
        int i = graphSlot(name, false);
        if (i < 0 || graphCount[i] == 0) return 0f;
        float sum = 0f;
        for (int k = 0; k < graphCount[i]; k++) sum += graphValues[i][k];
        return sum / graphCount[i];
    }

    public void command(String name, Consumer<String[]> handler) {
        if (name == null || handler == null) return;
        for (int i = 0; i < commandCount; i++) {
            if (name.equals(commandNames[i])) {
                commandHandlers[i] = handler;
                return;
            }
        }
        if (commandCount >= commandNames.length) return;
        commandNames[commandCount] = name;
        commandHandlers[commandCount] = handler;
        commandCount++;
    }

    public boolean execute(String name) {
        for (int i = 0; i < commandCount; i++) {
            if (name.equals(commandNames[i])) {
                commandHandlers[i].accept(EMPTY_ARGS);
                return true;
            }
        }
        return false;
    }

    /** Allocation happens only when explicitly requested for logging or overlay text. */
    public String stats() {
        StringBuilder sb = new StringBuilder(256);
        sb.append("debug: wire=").append(wireframe)
                .append(" normals=").append(showNormals)
                .append(" chunks=").append(showChunks)
                .append(" bounds=").append(showBounds)
                .append(" lights=").append(showLights)
                .append(" overlay=").append(overlay)
                .append(" console=").append(console)
                .append(" freezeCulling=").append(freezeCulling)
                .append(" | timers=").append(timerCount)
                .append(" graphs=").append(graphCountSlots)
                .append(" commands=").append(commandCount);
        for (int i = 0; i < timerCount; i++) {
            if (timerCalls[i] == 0) continue;
            sb.append(" | ").append(timerNames[i]).append('=')
                    .append(String.format("%.3fms", timing(timerNames[i])));
        }
        for (int i = 0; i < graphCountSlots; i++) {
            if (graphCount[i] == 0) continue;
            sb.append(" | ").append(graphNames[i]).append('=')
                    .append(String.format("%.2f", graphAverage(graphNames[i])));
        }
        return sb.toString();
    }

    private int timerSlot(String name, boolean create) {
        for (int i = 0; i < timerCount; i++) if (name.equals(timerNames[i])) return i;
        if (!create || timerCount >= timerNames.length) return -1;
        timerNames[timerCount] = name;
        return timerCount++;
    }

    private int graphSlot(String name, boolean create) {
        for (int i = 0; i < graphCountSlots; i++) if (name.equals(graphNames[i])) return i;
        if (!create || graphCountSlots >= graphNames.length) return -1;
        graphNames[graphCountSlots] = name;
        return graphCountSlots++;
    }
}

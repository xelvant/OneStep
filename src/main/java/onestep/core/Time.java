package onestep.core;

import java.util.Arrays;

public final class Time {
    private static float delta, unscaledDelta, elapsed, fixedStep = 1f/60f, alpha;
    private static float scale = 1f;
    private static boolean paused = false;
    private static long frame;
    private static float fps, fpsAvg;
    private static float fpsAccum; private static int fpsFrames; private static float fpsTimer;
    private static float slowScale=1f, slowRemaining=0f;

    // Fixed-size ring used by the M3a verification reports. Sampling itself never
    // allocates; frameMsStats() is only called from once-per-second logging.
    private static final int FRAME_SAMPLE_COUNT = 300;
    private static final float[] FRAME_SAMPLES = new float[FRAME_SAMPLE_COUNT];
    private static int frameSampleCursor, frameSampleLength;

    public static void init(){
        delta=0; unscaledDelta=0; elapsed=0; frame=0; fps=0; fpsAvg=0;
        Arrays.fill(FRAME_SAMPLES, 0f);
        frameSampleCursor=0; frameSampleLength=0;
    }

    public static void update(float rawDt){
        unscaledDelta = rawDt;
        recordFrame(rawDt * 1000f);
        if (paused) rawDt = 0;
        if (slowRemaining > 0) {
            slowRemaining -= rawDt;
            scale = slowScale;
            if (slowRemaining <= 0){ slowScale=1f; scale=1f; }
        }
        delta = rawDt * scale;
        elapsed += delta;
        frame++;
        // fps
        fps = (delta>0)? 1f/delta : 0;
        fpsTimer += unscaledDelta;
        fpsFrames++;
        if (fpsTimer >= 0.5f) {
            fpsAvg = fpsFrames / fpsTimer;
            fpsTimer = 0; fpsFrames = 0;
        }
    }

    private static void recordFrame(float ms) {
        if (ms <= 0f) return;
        FRAME_SAMPLES[frameSampleCursor] = ms;
        frameSampleCursor = (frameSampleCursor + 1) % FRAME_SAMPLE_COUNT;
        if (frameSampleLength < FRAME_SAMPLE_COUNT) frameSampleLength++;
    }

    /** Average frame time in ms over the last 300 rendered frames. */
    public static float frameMsAvg() {
        if (frameSampleLength == 0) return 0f;
        float sum = 0f;
        for (int i = 0; i < frameSampleLength; i++) sum += FRAME_SAMPLES[i];
        return sum / frameSampleLength;
    }

    /** 99th-percentile frame time in ms over the last 300 rendered frames. */
    public static float frameMsP99() {
        if (frameSampleLength == 0) return 0f;
        float[] sorted = Arrays.copyOf(FRAME_SAMPLES, frameSampleLength);
        Arrays.sort(sorted);
        int index = (int) Math.ceil(sorted.length * 0.99) - 1;
        return sorted[Math.max(0, Math.min(index, sorted.length - 1))];
    }

    public static String frameMsStats() {
        return String.format("frame avg=%.2fms p99=%.2fms", frameMsAvg(), frameMsP99());
    }

    public static void endFrame(){}

    public static float delta(){ return delta; }
    public static float unscaledDelta(){ return unscaledDelta; }
    public static float elapsed(){ return elapsed; }
    public static long frame(){ return frame; }
    public static float fps(){ return fps; }
    public static float fpsAvg(){ return fpsAvg; }
    public static float scale(){ return scale; }
    public static void scale(float f){ setScale(f); }
    public static void setScale(float f){ scale = f; }
    public static float fixedStep(){ return fixedStep; }
    public static float alpha(){ return alpha; }
    public static void setAlpha(float a){ alpha=a; }
    public static void pause(){ paused=true; }
    public static void resume(){ paused=false; }
    public static void slowMotion(float s, float seconds){ slowScale=s; slowRemaining=seconds; }

    public static final class Stopwatch {
        private long start = System.nanoTime();
        public static Stopwatch start(){ return new Stopwatch(); }
        public long elapsedMs(){ return (System.nanoTime()-start)/1_000_000L; }
        public long lap(){ long e=elapsedMs(); start=System.nanoTime(); return e; }
    }
}

package obs07.photonics.runtime;

// Time spent on the render thread, per frame, over the current reporting window.
final class Perf {

    static final String[] STAGES = { "sections", "models", "upload", "other" };
    private final long[] stage = new long[STAGES.length];
    private final long[] peakStage = new long[STAGES.length];
    private long mark;
    private long frameStart;
    private long windowNanos, windowMax;
    private int windowFrames;
    private double lastAverageMs, lastMaxMs;
    private final long[] windowStage = new long[STAGES.length];
    private final double[] lastStageMs = new double[STAGES.length];
    // bytes the render thread allocated inside the mod, and the same per second over the last window
    private long allocStart = -1, windowAlloc, windowStartNanos = System.nanoTime();
    private double lastAllocMb;
    private static final Object THREADS;
    private static final java.lang.reflect.Method ALLOCATED;

    // the allocation counter of the runtime, reached through the interface the thread bean implements
    static {
        Object bean = null;
        java.lang.reflect.Method method = null;
        try {
            bean = java.lang.management.ManagementFactory.getThreadMXBean();
            for (Class<?> type = bean.getClass(); type != null && method == null; type = type.getSuperclass()) {
                for (Class<?> face : type.getInterfaces()) {
                    if (!face.getName().equals("com.sun.management.ThreadMXBean")) continue;
                    method = face.getMethod("getThreadAllocatedBytes", long.class);
                    break;
                }
            }
        } catch (Throwable t) {
            method = null;
        }
        THREADS = bean;
        ALLOCATED = method;
    }

    // bytes a thread allocated since it started, -1 when the runtime does not tell
    static long allocated(long thread) {
        try {
            return ALLOCATED != null ? (Long) ALLOCATED.invoke(THREADS, thread) : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    private long peakNanos;
    long captures, captureNanos;

    void beginFrame() {
        frameStart = mark = System.nanoTime();
        java.util.Arrays.fill(stage, 0);
        allocStart = allocated(Thread.currentThread().getId());
    }

    // time since the previous mark goes to this stage
    void stage(int index) {
        long now = System.nanoTime();
        stage[index] += now - mark;
        mark = now;
    }

    void endFrame() {
        stage(3);
        long spent = System.nanoTime() - frameStart;
        if (spent > peakNanos) {
            peakNanos = spent;
            System.arraycopy(stage, 0, peakStage, 0, stage.length);
        }
        windowNanos += spent;
        windowMax = Math.max(windowMax, spent);
        windowFrames++;
        for (int i = 0; i < stage.length; i++) windowStage[i] += stage[i];
        if (allocStart >= 0) windowAlloc += Math.max(0, allocated(Thread.currentThread().getId()) - allocStart);
    }

    // mean time of each stage per frame over the last window, and what the mod allocated on the render thread
    String stagesLine() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < STAGES.length; i++) {
            out.append(STAGES[i]).append(String.format(java.util.Locale.ROOT, " %.2f, ", lastStageMs[i]));
        }
        return out.append(String.format(java.util.Locale.ROOT, "%.2f ms a frame, %.1f MB allocated a second", lastAverageMs, lastAllocMb)).toString();
    }

    // closes the window; the values stay readable until the next call
    void roll() {
        lastAverageMs = windowFrames == 0 ? 0 : windowNanos / 1e6 / windowFrames;
        lastMaxMs = windowMax / 1e6;
        for (int i = 0; i < windowStage.length; i++) {
            lastStageMs[i] = windowFrames == 0 ? 0 : windowStage[i] / 1e6 / windowFrames;
            windowStage[i] = 0;
        }
        long now = System.nanoTime();
        lastAllocMb = windowAlloc / 1048576.0 / Math.max(0.001, (now - windowStartNanos) / 1e9);
        windowAlloc = 0;
        windowStartNanos = now;
        windowNanos = windowMax = 0;
        windowFrames = 0;
    }

    double averageMs() {
        return lastAverageMs;
    }

    double maxMs() {
        return lastMaxMs;
    }

    // longest frame since the structure started
    double peakMs() {
        return peakNanos / 1e6;
    }

    private long slowestNanos;
    private String slowestKind = "none";
    private Object slowestWhat;

    // steps by kind since the structure started: the first five are the captures, by the way the block is
    // drawn, and add up to captureNanos; "voxels", "atlas read" and "tesr read" are spent inside other steps
    static final String[] KINDS = { "simple", "probe", "tile capture", "context capture", "tile entity renderer", "model drawn alone",
        "block info", "section copy", "restore", "voxels", "atlas read", "tesr read" };
    private final long[] kindNanos = new long[KINDS.length], kindCount = new long[KINDS.length];

    // a step that is part of another one, or too short to be worth naming
    void count(String kind, long nanos) {
        for (int i = 0; i < KINDS.length; i++) {
            if (!KINDS[i].equals(kind)) continue;
            kindNanos[i] += nanos;
            kindCount[i]++;
            return;
        }
    }

    // more time for a step already counted
    void more(String kind, long nanos) {
        for (int i = 0; i < KINDS.length; i++) if (KINDS[i].equals(kind)) kindNanos[i] += nanos;
    }

    // "kind count (seconds)" for every kind that was seen
    String kinds() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < KINDS.length; i++) {
            if (kindCount[i] == 0) continue;
            if (out.length() > 0) out.append(", ");
            out.append(KINDS[i]).append(' ').append(kindCount[i]).append(String.format(java.util.Locale.ROOT, " (%.2f s)", kindNanos[i] / 1e9));
        }
        return out.length() == 0 ? "none" : out.toString();
    }

    // a single step that cannot be interrupted; the longest one is kept for the log
    void step(String kind, Object what, long nanos) {
        count(kind, nanos);
        if (nanos > slowestNanos) {
            slowestNanos = nanos;
            slowestKind = kind;
            slowestWhat = what;
        }
    }

    String slowestStep() {
        return String.format(java.util.Locale.ROOT, "%s %s %.1f ms", slowestKind, slowestWhat == null ? "" : slowestWhat, slowestNanos / 1e6);
    }

    // where the longest frame spent its time
    String peakStages() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < STAGES.length; i++) {
            if (i > 0) out.append(", ");
            out.append(STAGES[i]).append(' ').append(String.format(java.util.Locale.ROOT, "%.1f", peakStage[i] / 1e6));
        }
        return out.toString();
    }

    void reset() {
        peakNanos = 0;
        slowestNanos = 0;
        slowestKind = "none";
        slowestWhat = null;
        captures = captureNanos = 0;
        java.util.Arrays.fill(kindNanos, 0);
        java.util.Arrays.fill(kindCount, 0);
    }

    double captureMicros() {
        return captures == 0 ? 0 : captureNanos / 1e3 / captures;
    }
}

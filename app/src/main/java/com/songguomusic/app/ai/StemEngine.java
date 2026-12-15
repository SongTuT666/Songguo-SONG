package com.songguomusic.app.ai;

/** Model v1/v2. No general-purpose graph loader is exposed to the UI.
 * Inputs and stems are 7.8 s of normalized interleaved stereo at 44.1 kHz. */
public final class StemEngine implements AutoCloseable {
    public static final int FRAMES = 343980;
    public static final int RATE = 44100;
    public static volatile long loadMs, inferMs, analyzeMs, ortMs, synthMs;
    private long model;
    private final long[] timings = new long[3];
    static {
        System.loadLibrary("onnxruntime");
        System.loadLibrary("songstems");
    }

    private static native long openModel(String path, int threads);
    private static native boolean infer(long handle, float[] input, float[][] stems);
    private static native void trimModel(long handle);
    private static native void lastTimings(long handle, long[] out);
    private static native void releaseModel(long handle);

    public StemEngine(String verifiedModel, int threads) {
        long start = System.nanoTime();
        model = openModel(verifiedModel, threads);
        if (model == 0L) throw new IllegalStateException("Unable to load the local stem model");
        loadMs = (System.nanoTime()-start)/1000000L;
    }

    /** Model order is drums, bass, other, vocals. */
    public synchronized float[][] run(float[] pcm) {
        float[][] stems = new float[4][2 * FRAMES];
        runInto(pcm,stems);
        return stems;
    }

    /** Long mixes reuse the same four output arrays for the whole request. */
    public synchronized void runInto(float[] pcm, float[][] stems) {
        if (model == 0L) throw new IllegalStateException("Engine closed");
        if (pcm.length != 2 * FRAMES || stems.length != 4) throw new IllegalArgumentException("Unexpected sample count");
        for (float[] lane : stems)
            if (lane == null || lane.length != pcm.length) throw new IllegalArgumentException("Invalid output");
        long start = System.nanoTime();
        if (!infer(model, pcm, stems)) throw new IllegalStateException("Invalid stem output");
        inferMs = (System.nanoTime()-start)/1000000L;
        lastTimings(model, timings);
        analyzeMs = timings[0];
        ortMs = timings[1];
        synthMs = timings[2];
    }

    /** Return idle workspace pages to the OS while keeping the loaded session warm. */
    public synchronized void trimMemory() {
        if (model != 0L) trimModel(model);
    }

    @Override public synchronized void close() {
        if (model != 0L) {
            releaseModel(model);
            model = 0L;
        }
    }
}

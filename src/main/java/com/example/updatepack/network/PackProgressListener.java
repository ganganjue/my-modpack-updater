package com.example.updatepack.network;

/**
 * Receives the progress of the {@code .mrpack} transfer itself.
 *
 * <p>The pack file is several megabytes and is fetched before any row can be shown, so a silent
 * transfer looks exactly like a hung one. The update screen subscribes to this to display a
 * percentage and a speed while the archive is on its way.</p>
 */
@FunctionalInterface
public interface PackProgressListener {
    /** Listener that ignores everything; used when the caller does not display progress. */
    PackProgressListener NONE = (downloaded, total, bytesPerSecond) -> {};

    /**
     * @param downloaded      bytes written so far
     * @param total           expected size, or a negative value when the server did not say
     * @param bytesPerSecond  smoothed speed, 0 before the first sample
     */
    void onProgress(long downloaded, long total, double bytesPerSecond);
}

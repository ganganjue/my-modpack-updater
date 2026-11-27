package com.example.updatepack.download;

/**
 * Transfer progress of one jar.
 *
 * @param downloaded     bytes written to the staging file so far
 * @param total          total size in bytes, or -1 when the server did not report it
 * @param bytesPerSecond smoothed speed; 0 while it is still unknown
 */
public record DownloadProgress(long downloaded, long total, double bytesPerSecond) {
    /** @return completion between 0 and 1, or 0 when the total size is unknown. */
    public float fraction() {
        if (this.total <= 0) {
            return 0.0F;
        }
        return Math.min(1.0F, (float) ((double) this.downloaded / (double) this.total));
    }
}

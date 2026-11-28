package com.example.updatepack.download;

/**
 * Aggregated transfer state of everything currently downloading.
 *
 * <p>Used for the header of the update screen: one percentage and one speed for the whole batch,
 * while each row still shows its own bar and speed.</p>
 *
 * @param downloaded      bytes already written across all active transfers
 * @param total           expected bytes of all active transfers, 0 when no size is known yet
 * @param bytesPerSecond  summed speed of all active transfers, 0 when nothing measured yet
 */
public record DownloadTotals(long downloaded, long total, double bytesPerSecond) {
    public static final DownloadTotals EMPTY = new DownloadTotals(0L, 0L, 0.0);

    /** @return progress in {@code [0, 1]}, or 0 while the total size is still unknown. */
    public float fraction() {
        if (this.total <= 0L) {
            return 0.0F;
        }
        return Math.min(1.0F, (float) ((double) this.downloaded / (double) this.total));
    }

    /** @return {@code true} when there is something worth showing in the header. */
    public boolean active() {
        return this.total > 0L || this.downloaded > 0L || this.bytesPerSecond > 0.0;
    }
}

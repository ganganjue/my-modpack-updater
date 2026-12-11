package com.example.updatepack.client;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import com.example.updatepack.client.ui.ModUpdateItem;
import com.example.updatepack.client.ui.UpdateStatus;
import com.example.updatepack.download.DownloadProgress;
import com.example.updatepack.download.DownloadQueue;
import com.example.updatepack.download.DownloadTotals;

import net.minecraft.client.Minecraft;

/**
 * Update state that outlives the screen instance.
 *
 * <p>Downloads keep running after the screen is closed and reopened, so their status and progress
 * cannot live in the screen. Everything the list shows is read from here; the screen only renders
 * it. Rows are keyed by pack path ({@code mods/xxx.jar}), which is unique per pack entry.</p>
 */
public final class UpdateSession {
    private static final Object LOCK = new Object();

    private static final Map<String, ModUpdateItem> ITEMS = new LinkedHashMap<>();
    private static final Map<String, DownloadProgress> PROGRESS = new ConcurrentHashMap<>();

    @Nullable
    private static volatile DownloadQueue queue;

    private UpdateSession() {}

    /**
     * The single download queue of this game session.
     *
     * <p>It is never shut down while the game runs, so closing the screen does not cancel queued
     * transfers. Its threads are daemons, so game exit still terminates immediately.</p>
     */
    public static DownloadQueue queue() {
        DownloadQueue local = queue;
        if (local == null) {
            synchronized (LOCK) {
                if (queue == null) {
                    queue = new DownloadQueue(Minecraft.getInstance());
                }
                local = queue;
            }
        }
        return local;
    }

    /**
     * Adopts freshly built rows, keeping any row that is already downloading, waiting for a restart
     * or failed (those carry state the pack index cannot express).
     */
    public static void merge(List<ModUpdateItem> baseItems) {
        synchronized (LOCK) {
            List<String> paths = new ArrayList<>(baseItems.size());
            for (ModUpdateItem base : baseItems) {
                paths.add(base.path());
                ModUpdateItem existing = ITEMS.get(base.path());
                // Ignored rows are recomputed on every check, so a fresh result may replace them
                // (that is how removing something from the blacklist shows up). Everything else
                // that is not a plain comparison result carries state worth keeping.
                if (existing != null && existing.status() != UpdateStatus.UPDATABLE
                        && existing.status() != UpdateStatus.UP_TO_DATE
                        && existing.status() != UpdateStatus.BLACKLISTED) {
                    continue;
                }
                ITEMS.put(base.path(), base);
                if (existing == null || existing.status() != base.status()) {
                    PROGRESS.remove(base.path());
                }
            }
            ITEMS.keySet().retainAll(paths);
        }
    }

    /** Stores a row state; leaving DOWNLOADING drops its progress sample. */
    public static void putItem(ModUpdateItem item) {
        synchronized (LOCK) {
            ITEMS.put(item.path(), item);
            if (item.status() != UpdateStatus.DOWNLOADING) {
                PROGRESS.remove(item.path());
            }
        }
    }

    public static void putProgress(String path, DownloadProgress progress) {
        PROGRESS.put(path, progress);
    }

    @Nullable
    public static ModUpdateItem item(String path) {
        synchronized (LOCK) {
            return ITEMS.get(path);
        }
    }

    public static List<ModUpdateItem> items() {
        synchronized (LOCK) {
            return List.copyOf(ITEMS.values());
        }
    }

    public static List<String> paths() {
        synchronized (LOCK) {
            return List.copyOf(ITEMS.keySet());
        }
    }

    @Nullable
    public static DownloadProgress progress(String path) {
        return PROGRESS.get(path);
    }

    /**
     * Sums up everything that is downloading right now.
     *
     * <p>Sizes come from the pack index rather than from the HTTP response, so a queued row already
     * counts towards the total before its first byte arrives; the bar therefore does not jump when
     * the three parallel slots rotate.</p>
     */
    public static DownloadTotals totals() {
        synchronized (LOCK) {
            long downloaded = 0L;
            long total = 0L;
            double speed = 0.0;
            for (ModUpdateItem item : ITEMS.values()) {
                if (item.status() != UpdateStatus.DOWNLOADING) {
                    continue;
                }
                DownloadProgress progress = PROGRESS.get(item.path());
                long expected = item.fileSize() > 0 ? item.fileSize()
                        : (progress == null ? 0L : Math.max(0L, progress.total()));
                total += expected;
                if (progress != null) {
                    downloaded += Math.max(0L, progress.downloaded());
                    speed += Math.max(0.0, progress.bytesPerSecond());
                }
            }
            return new DownloadTotals(downloaded, total, speed);
        }
    }

    /** @return whether any row is known yet; false until the first pack index is applied. */
    public static boolean hasItems() {
        synchronized (LOCK) {
            return !ITEMS.isEmpty();
        }
    }

    /** @return how many rows currently have {@code status}. */
    public static int count(UpdateStatus status) {
        synchronized (LOCK) {
            int count = 0;
            for (ModUpdateItem item : ITEMS.values()) {
                if (item.status() == status) {
                    count++;
                }
            }
            return count;
        }
    }
}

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

import net.minecraft.client.Minecraft;

/**
 * Update state that outlives the screen instance.
 *
 * <p>Downloads keep running after the screen is closed and reopened, so their status and progress
 * cannot live in the screen. Everything the list shows is read from here; the screen only renders
 * it. All mutation happens on the client thread, the lock is belt and braces.</p>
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
     * Adopts freshly computed rows, keeping any row that is already downloading, waiting for a
     * restart or failed (those carry state the manifest cannot express).
     */
    public static void merge(List<ModUpdateItem> baseItems) {
        synchronized (LOCK) {
            List<String> names = new ArrayList<>(baseItems.size());
            for (ModUpdateItem base : baseItems) {
                names.add(base.fileName());
                ModUpdateItem existing = ITEMS.get(base.fileName());
                if (existing != null && existing.status() != UpdateStatus.UPDATABLE
                        && existing.status() != UpdateStatus.UP_TO_DATE) {
                    continue;
                }
                ITEMS.put(base.fileName(), base);
                if (existing == null || existing.status() != base.status()) {
                    PROGRESS.remove(base.fileName());
                }
            }
            ITEMS.keySet().retainAll(names);
        }
    }

    /** Stores a row state; leaving DOWNLOADING drops its progress sample. */
    public static void putItem(ModUpdateItem item) {
        synchronized (LOCK) {
            ITEMS.put(item.fileName(), item);
            if (item.status() != UpdateStatus.DOWNLOADING) {
                PROGRESS.remove(item.fileName());
            }
        }
    }

    public static void putProgress(String fileName, DownloadProgress progress) {
        PROGRESS.put(fileName, progress);
    }

    @Nullable
    public static ModUpdateItem item(String fileName) {
        synchronized (LOCK) {
            return ITEMS.get(fileName);
        }
    }

    public static List<ModUpdateItem> items() {
        synchronized (LOCK) {
            return List.copyOf(ITEMS.values());
        }
    }

    public static List<String> fileNames() {
        synchronized (LOCK) {
            return List.copyOf(ITEMS.keySet());
        }
    }

    @Nullable
    public static DownloadProgress progress(String fileName) {
        return PROGRESS.get(fileName);
    }

    /** @return whether any row is known yet; false until the first manifest is applied. */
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

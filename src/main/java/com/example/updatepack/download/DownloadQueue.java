package com.example.updatepack.download;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.example.updatepack.client.ui.ModUpdateItem;
import com.example.updatepack.client.ui.UpdateStatus;
import com.example.updatepack.network.GitHubMirror;
import com.example.updatepack.network.PackCategory;
import com.example.updatepack.plan.PlanEntry;
import com.example.updatepack.plan.UpdatePlanStore;
import com.mojang.logging.LogUtils;

/**
 * Bounded background executor for staged downloads.
 *
 * <p>At most {@value #MAX_CONCURRENT_DOWNLOADS} files are transferred at the same time; further
 * items wait in the pool queue. Every {@code onDone} callback is dispatched through
 * {@code callbackExecutor}, which the client passes as {@code Minecraft.getInstance()}, so touching
 * widgets from a callback is safe.</p>
 *
 * <p>The queue belongs to the game session, not to a screen: transfers keep running after the
 * update screen is closed and are only stopped when the game exits (the threads are daemons).
 * Only entries that need work are queued, the staging directory is the sole write target, and the
 * live game folders are never touched.</p>
 */
public final class DownloadQueue {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** Hard concurrency ceiling: the pool simply has no more threads than this. */
    public static final int MAX_CONCURRENT_DOWNLOADS = 3;

    private final ExecutorService pool;
    /** Where release assets are fetched from; switched by the mirror probe on the update screen. */
    private volatile GitHubMirror mirror = GitHubMirror.DIRECT;
    /** The downloaded {@code .mrpack}; needed for entries whose bytes live in the archive. */
    @Nullable
    private volatile Path tempMrpack;

    /** Receives throttled progress updates on the callback executor; set by the screen. */
    @Nullable
    private volatile BiConsumer<String, DownloadProgress> progressSink;
    private final Executor callbackExecutor;
    private final AtomicBoolean batchRunning = new AtomicBoolean(false);
    private final AtomicInteger downloadThreadIds = new AtomicInteger();

    private volatile CompletableFuture<Void> currentBatch = CompletableFuture.completedFuture(null);

    public DownloadQueue(Executor callbackExecutor) {
        this.callbackExecutor = callbackExecutor;
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "modpack-updater-download-" + this.downloadThreadIds.incrementAndGet());
            // Never keep the JVM alive: a missed shutdown must not hang game exit.
            thread.setDaemon(true);
            return thread;
        };
        this.pool = Executors.newFixedThreadPool(MAX_CONCURRENT_DOWNLOADS, threadFactory);
    }

    /**
     * Stages every {@link UpdateStatus#UPDATABLE} item of {@code items}.
     *
     * <p>Clicking "update all" twice cannot start the batch twice: while a batch is running the
     * same future is returned and nothing new is scheduled.</p>
     *
     * @return a future that completes when every queued item has finished, on the callback executor
     */
    public CompletableFuture<Void> submitAll(List<ModUpdateItem> items, StagingManager staging,
                                             UpdatePlanStore plan, Consumer<ModUpdateItem> onDone) {
        if (this.pool.isShutdown()) {
            LOGGER.warn("Download queue is shut down; ignoring batch request");
            return CompletableFuture.completedFuture(null);
        }
        if (!this.batchRunning.compareAndSet(false, true)) {
            LOGGER.debug("Download batch already running; ignoring duplicate request");
            return this.currentBatch;
        }

        List<ModUpdateItem> candidates = items.stream()
                .filter(item -> item.status() == UpdateStatus.UPDATABLE)
                .toList();
        if (candidates.isEmpty()) {
            this.batchRunning.set(false);
            return CompletableFuture.completedFuture(null);
        }

        this.currentBatch = this.enqueue(candidates, staging, plan, onDone);
        return this.currentBatch;
    }

    /** Stages a single item, e.g. the retry of a failed row or one row button press. */
    public CompletableFuture<Void> submitOne(ModUpdateItem item, StagingManager staging,
                                            UpdatePlanStore plan, Consumer<ModUpdateItem> onDone) {
        if (this.pool.isShutdown()) {
            LOGGER.warn("Download queue is shut down; ignoring request for {}", item.path());
            return CompletableFuture.completedFuture(null);
        }
        return this.enqueue(List.of(item), staging, plan, onDone);
    }

    /** Registers where transfer progress is delivered (file name to progress). */
    public void setProgressSink(@Nullable BiConsumer<String, DownloadProgress> sink) {
        this.progressSink = sink;
    }

    /**
     * Points the queue at the pack archive that {@link com.example.updatepack.network.PackSource#OVERRIDE}
     * entries are extracted from.
     *
     * <p>Set from the screen whenever a check completes; {@code null} while no archive is available
     * (for example when the rows come from the disk cache).</p>
     */
    public void setTempMrpack(@Nullable Path tempMrpack) {
        this.tempMrpack = tempMrpack;
    }

    /** Chooses the source used for the next transfers. */
    public void setMirror(GitHubMirror mirror) {
        this.mirror = mirror == null ? GitHubMirror.DIRECT : mirror;
    }

    public boolean isBatchRunning() {
        return this.batchRunning.get();
    }

    private CompletableFuture<Void> enqueue(List<ModUpdateItem> items, StagingManager staging,
                                            UpdatePlanStore plan, Consumer<ModUpdateItem> onDone) {
        List<CompletableFuture<Void>> tasks = new ArrayList<>(items.size());
        for (ModUpdateItem item : items) {
            tasks.add(this.enqueueOne(item, staging, plan, onDone));
        }
        return CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new))
                .whenComplete((ignored, throwable) -> this.batchRunning.set(false));
    }

    private CompletableFuture<Void> enqueueOne(ModUpdateItem item, StagingManager staging,
                                               UpdatePlanStore plan, Consumer<ModUpdateItem> onDone) {
        return CompletableFuture.supplyAsync(() -> this.stage(item, staging, plan), this.pool)
                .handleAsync((result, throwable) -> {
                    ModUpdateItem finished = throwable == null
                            ? result
                            : item.withStatus(UpdateStatus.FAILED, messageOf(unwrap(throwable)));
                    try {
                        onDone.accept(finished);
                    } catch (RuntimeException e) {
                        // A broken callback must not cancel the rest of the batch.
                        LOGGER.warn("Download callback failed for {}", item.path(), e);
                    }
                    return null;
                }, this.callbackExecutor);
    }

    /** Blocking part; runs on a pool thread and converts failures into a FAILED item. */
    private ModUpdateItem stage(ModUpdateItem item, StagingManager staging, UpdatePlanStore plan) {
        Consumer<DownloadProgress> progress = update -> {
            BiConsumer<String, DownloadProgress> sink = this.progressSink;
            if (sink == null) {
                return;
            }
            this.callbackExecutor.execute(() -> sink.accept(item.path(), update));
        };

        String downloadUrl = null;
        if (!item.isOverride()) {
            downloadUrl = item.downloads().isEmpty() ? null : item.downloads().get(0);
            if (downloadUrl == null || downloadUrl.isBlank()) {
                return item.withStatus(UpdateStatus.FAILED, "Pack entry has no download url");
            }
        }

        Path mrpack = this.tempMrpack;
        try {
            if (item.isOverride()) {
                // Overrides have no URL: their bytes are already in the archive.
                staging.extractOverride(mrpack, item.path(), item.sha512());
            } else {
                staging.downloadToStaging(item.path(), downloadUrl, item.sha512(), this.mirror, progress);
            }

            PlanEntry entry = new PlanEntry(
                    item.path(),
                    item.fileName(),
                    item.fileName(),
                    item.category().planKind(),
                    item.source(),
                    item.category() == PackCategory.CONFIGS);
            // Remember the archive only when it was actually used: the early service deletes it.
            plan.appendEntry(entry, item.isOverride() ? mrpack : null);
            LOGGER.info("Staged {} ({})", item.path(), item.source());
            return item.withStatus(UpdateStatus.PENDING_RESTART, null);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Failed to stage {}", item.path(), e);
            return item.withStatus(UpdateStatus.FAILED, messageKeyOf(item, e));
        }
    }

    /**
     * Maps a failure to the text the row shows.
     *
     * <p>Two cases are player actionable and therefore translated; everything else keeps the raw
     * technical message, which is more useful in a bug report.</p>
     */
    private static String messageKeyOf(ModUpdateItem item, Throwable throwable) {
        String message = messageOf(throwable);
        if (message.contains("Override entry is missing")) {
            return "gui.updatepack.error.override_missing";
        }
        if (item.isOverride() && message.contains("Temporary pack is unavailable")) {
            return "gui.updatepack.error.pack_unavailable";
        }
        return message;
    }

    @Nullable
    private static Throwable unwrap(Throwable throwable) {
        Throwable current = throwable;
        while ((current instanceof CompletionException || current instanceof UncheckedIOException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static String messageOf(@Nullable Throwable throwable) {
        if (throwable == null) {
            return "Unknown error";
        }
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.toString() : message;
    }
}

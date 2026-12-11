package com.example.updatepack.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.annotation.Nullable;

import com.example.updatepack.Updatepack;
import com.example.updatepack.client.ui.ModUpdateItem;
import com.example.updatepack.client.ui.UpdateStatus;
import com.example.updatepack.download.DownloadProgress;
import com.example.updatepack.network.GitHubClient;
import com.example.updatepack.network.PackCategory;
import com.example.updatepack.network.PackFile;
import com.example.updatepack.network.PackIndex;
import com.example.updatepack.plan.UpdatePlanStore;
import com.example.updatepack.util.BlacklistStore;
import com.example.updatepack.util.Hashing;
import com.example.updatepack.util.LoaderVersion;
import com.example.updatepack.util.PackIndexCache;
import com.example.updatepack.util.VersionUtil;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;

/**
 * Checks the modpack repository once per game launch and remembers the outcome.
 *
 * <p>The main menu kicks this off, so the update screen can open with data already available and a
 * player sees whether anything needs updating without opening anything. The parsed index is cached
 * on disk as well, so the screen can paint instantly even before this check completes.</p>
 *
 * <p>Comparison is by SHA-512: a pack entry is up to date when the local jar has the same hash.
 * Entries listed in {@link BlacklistStore} keep their local file untouched and are shown as
 * ignored rather than as updates.</p>
 */
public final class UpdateCheck {
    // Configure the modpack repository here before distributing the mod.
    public static final String OWNER = "ganganjue";
    public static final String REPO = "Updatepack";

    private static final SystemToast.SystemToastId TOAST_ID = new SystemToast.SystemToastId(6000L);
    private static final PackIndexCache CACHE = new PackIndexCache();
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private static volatile Result latest;
    private static CompletableFuture<Result> current = CompletableFuture.completedFuture(null);
    /** True while a check is in flight; the screen uses it to disable the refresh button. */
    private static volatile boolean checking;
    /** Progress of the {@code .mrpack} transfer itself, cleared as soon as the check ends. */
    @Nullable
    private static volatile DownloadProgress packProgress;

    /**
     * @param index                 the parsed pack index, or {@code null} when the check failed
     * @param items                 rows built from the index against the installed files
     * @param checkedAt             epoch millis of the check
     * @param failed                whether the check itself failed (offline, no asset, bad index)
     * @param requiredLoader        NeoForge version the pack asks for, only set when it is newer than
     *                              the running one; {@code null} when there is nothing to warn about
     * @param currentLoader         the running NeoForge version, paired with {@code requiredLoader}
     */
    public record Result(@Nullable PackIndex index, List<ModUpdateItem> items, long checkedAt,
                         boolean failed, @Nullable String requiredLoader,
                         @Nullable String currentLoader) {
        public Result {
            items = items == null ? List.of() : List.copyOf(items);
        }

        /** @return {@code true} when the pack needs a newer loader than the one running. */
        public boolean hasLoaderWarning() {
            return this.requiredLoader != null && this.currentLoader != null;
        }
    }

    private UpdateCheck() {}

    /**
     * Runs the once-per-launch check, or returns the one already running/finished.
     *
     * @return a future completing on the client thread once the result is known
     */
    public static CompletableFuture<Result> ensure() {
        if (STARTED.compareAndSet(false, true)) {
            current = run(true);
        }
        return current;
    }

    /**
     * Forces a new check, unless one is already running.
     *
     * <p>Returning the running future matters: the pack is several megabytes, and a second click
     * used to start a second download of the same file, halving the speed of both.</p>
     */
    public static CompletableFuture<Result> refresh() {
        CompletableFuture<Result> running = current;
        if (checking && running != null && !running.isDone()) {
            Updatepack.LOGGER.debug("A pack check is already running; reusing it");
            return running;
        }
        STARTED.set(true);
        current = run(false);
        return current;
    }

    /** @return whether a pack check is currently in flight. */
    public static boolean isChecking() {
        return checking;
    }

    /** @return progress of the {@code .mrpack} transfer, or {@code null} when none is running. */
    @Nullable
    public static DownloadProgress packProgress() {
        return packProgress;
    }

    /** @return the most recent result of this session, or {@code null} before the first completion. */
    @Nullable
    public static Result latest() {
        return latest;
    }

    private static CompletableFuture<Result> run(boolean notify) {
        checking = true;
        packProgress = null;
        return GitHubClient.fetchLatestPackIndex(OWNER, REPO,
                        (downloaded, total, bytesPerSecond) ->
                                packProgress = new DownloadProgress(downloaded, total, bytesPerSecond))
                .thenApply(UpdateCheck::prepare)
                .thenApplyAsync(result -> {
                    latest = result;
                    if (notify && !result.failed()) {
                        int updates = countUpdatable(result.items());
                        if (updates > 0) {
                            showToast(updates);
                        }
                    }
                    return result;
                }, Minecraft.getInstance())
                .whenComplete((result, throwable) -> {
                    checking = false;
                    // The archive is parsed by now; keeping the bar at 100% would be misleading.
                    packProgress = null;
                });
    }

    /** Runs on a worker thread: refreshes the disk cache and hashes the installed files. */
    private static Result prepare(@Nullable PackIndex index) {
        recyclePreviousTemp(index);
        if (index == null) {
            return new Result(null, List.of(), System.currentTimeMillis(), true, null, null);
        }
        // The temp path belongs to this launch only and must never reach the disk cache.
        CACHE.save(OWNER, REPO, index.withoutTemp());
        List<ModUpdateItem> items = buildItems(index);
        String[] warning = loaderWarning(index);
        long checkedAt = System.currentTimeMillis();
        if (warning != null) {
            Updatepack.LOGGER.warn("Pack requires NeoForge {} but this client runs {}",
                    warning[0], warning[1]);
        }
        return new Result(index, items, checkedAt, false,
                warning == null ? null : warning[0], warning == null ? null : warning[1]);
    }

    /**
     * Compares {@code dependencies.neoforge} with the running loader.
     *
     * @return {@code {required, current}} when the pack needs a newer loader, otherwise {@code null}
     */
    @Nullable
    private static String[] loaderWarning(PackIndex index) {
        String required = index.dependencies().get("neoforge");
        if (required == null || required.isBlank()) {
            return null;
        }
        String current = LoaderVersion.neoForge();
        if (current == null) {
            // Without a version from the loader a warning would be guesswork; stay silent.
            return null;
        }
        return VersionUtil.compare(current, required) < 0 ? new String[]{required.trim(), current} : null;
    }

    /**
     * Deletes the pack archive of the previous check, unless a pending plan still needs it.
     *
     * <p>A refresh downloads a new {@code .mrpack}; without this every check in a long session would
     * leave one behind in the system temp directory.</p>
     */
    private static void recyclePreviousTemp(@Nullable PackIndex next) {
        Result previous = latest;
        PackIndex old = previous == null ? null : previous.index();
        Path oldTemp = old == null ? null : old.tempMrpack();
        if (oldTemp == null) {
            return;
        }
        Path nextTemp = next == null ? null : next.tempMrpack();
        if (oldTemp.equals(nextTemp)) {
            return;
        }
        try {
            String referenced = new UpdatePlanStore().tempMrpackPath();
            if (referenced != null && oldTemp.toAbsolutePath().toString().equals(referenced)) {
                // The early service will delete it after applying the staged overrides.
                return;
            }
            Files.deleteIfExists(oldTemp);
            Updatepack.LOGGER.debug("Deleted the previous temporary pack {}", oldTemp);
        } catch (IOException | RuntimeException e) {
            Updatepack.LOGGER.warn("Could not delete the previous temporary pack {}", oldTemp, e);
        }
    }

    /**
     * Builds the rows for one index against the local game directory.
     *
     * <p>Every pack path is resolved against the game directory, so mods, resource packs, shaders
     * and configs are all handled the same way. Blocking (it hashes local files); call it from a
     * worker thread. The size from the index is used as a cheap pre-check so unchanged files
     * usually need no hashing at all.</p>
     */
    public static List<ModUpdateItem> buildItems(PackIndex index) {
        Path gameDir = FMLPaths.GAMEDIR.get();
        // Read once: the list is small and every row asks about it.
        Set<String> ignored = new BlacklistStore().paths();
        List<ModUpdateItem> items = new ArrayList<>(index.files().size());
        for (PackFile file : index.files()) {
            String fileName = file.fileName();
            Path local = gameDir.resolve(file.path().replace('\\', '/')).normalize();
            if (!local.startsWith(gameDir)) {
                // The parser already rejects such entries; this is the last line of defence before
                // a path is stored in a plan the early service will follow.
                Updatepack.LOGGER.warn("Ignoring pack entry outside the game directory: {}", file.path());
                continue;
            }
            boolean installed = Files.isRegularFile(local);
            boolean upToDate = installed && matches(local, file.sha512(), file.fileSize());
            UpdateStatus status = ignored.contains(file.path()) ? UpdateStatus.BLACKLISTED
                    : (upToDate ? UpdateStatus.UP_TO_DATE : UpdateStatus.UPDATABLE);
            items.add(new ModUpdateItem(
                    file.path(),
                    fileName,
                    PackCategory.of(file.path()),
                    file.source(),
                    file.sha512(),
                    file.downloads(),
                    file.fileSize(),
                    installed,
                    status,
                    null));
        }
        return List.copyOf(items);
    }

    /**
     * Recomputes a single row, off the client thread.
     *
     * <p>Used after ignoring, restoring or undoing a removal: the row has to go back to the correct
     * state (up to date / updatable / ignored) without re-downloading the whole pack, and hashing a
     * multi-megabyte jar must not happen on the render thread.</p>
     *
     * @return a future completing on the client thread with the refreshed row
     */
    public static CompletableFuture<ModUpdateItem> recheckItem(ModUpdateItem item) {
        return CompletableFuture.supplyAsync(() -> recompute(item))
                .thenApplyAsync(refreshed -> refreshed, Minecraft.getInstance());
    }

    /**
     * Blocking half of {@link #recheckItem}; no client classes involved so it can be exercised on
     * its own.
     *
     * @return the row as it would look after a fresh check, honouring the ignore list
     */
    static ModUpdateItem recompute(ModUpdateItem item) {
        Path gameDir = FMLPaths.GAMEDIR.get();
        Path local = gameDir.resolve(item.path().replace('\\', '/')).normalize();
        boolean installed = local.startsWith(gameDir) && Files.isRegularFile(local);
        boolean upToDate = installed && matches(local, item.sha512(), item.fileSize());
        UpdateStatus status;
        if (new BlacklistStore().contains(item.path())) {
            status = UpdateStatus.BLACKLISTED;
        } else {
            status = upToDate ? UpdateStatus.UP_TO_DATE : UpdateStatus.UPDATABLE;
        }
        return new ModUpdateItem(item.path(), item.fileName(), item.category(), item.source(),
                item.sha512(), item.downloads(), item.fileSize(), installed, status, null);
    }

    private static boolean matches(Path local, String expectedSha512, long expectedSize) {
        try {
            if (expectedSize > 0 && Files.size(local) != expectedSize) {
                return false;
            }
            return expectedSha512.equalsIgnoreCase(Hashing.sha512(local));
        } catch (IOException e) {
            Updatepack.LOGGER.warn("Could not hash {}; treating it as outdated", local, e);
            return false;
        }
    }

    /** @return how many rows currently need an update. */
    public static int countUpdatable(List<ModUpdateItem> items) {
        int count = 0;
        for (ModUpdateItem item : items) {
            if (item.status() == UpdateStatus.UPDATABLE) {
                count++;
            }
        }
        return count;
    }

    private static void showToast(int updates) {
        SystemToast.add(Minecraft.getInstance().getToasts(), TOAST_ID,
                Component.translatable("gui.updatepack.toast.title"),
                Component.translatable("gui.updatepack.toast.updates", String.valueOf(updates)));
    }
}

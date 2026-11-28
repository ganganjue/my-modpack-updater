package com.example.updatepack.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.annotation.Nullable;

import com.example.updatepack.Updatepack;
import com.example.updatepack.client.ui.ModUpdateItem;
import com.example.updatepack.client.ui.UpdateStatus;
import com.example.updatepack.network.GitHubClient;
import com.example.updatepack.network.PackCategory;
import com.example.updatepack.network.PackFile;
import com.example.updatepack.network.PackIndex;
import com.example.updatepack.util.Hashing;
import com.example.updatepack.util.PackIndexCache;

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
 * <p>Comparison is by SHA-512: a pack entry is up to date when the local jar has the same hash.</p>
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

    /**
     * @param index     the parsed pack index, or {@code null} when the check failed
     * @param items     rows built from the index against the installed jars
     * @param checkedAt epoch millis of the check
     * @param failed    whether the check itself failed (offline, no asset, bad index)
     */
    public record Result(@Nullable PackIndex index, List<ModUpdateItem> items, long checkedAt, boolean failed) {
        public Result {
            items = items == null ? List.of() : List.copyOf(items);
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

    /** Forces a new check; used by the refresh button, which shows its own UI feedback. */
    public static CompletableFuture<Result> refresh() {
        STARTED.set(true);
        current = run(false);
        return current;
    }

    /** @return the most recent result of this session, or {@code null} before the first completion. */
    @Nullable
    public static Result latest() {
        return latest;
    }

    private static CompletableFuture<Result> run(boolean notify) {
        return GitHubClient.fetchLatestPackIndex(OWNER, REPO)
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
                }, Minecraft.getInstance());
    }

    /** Runs on a worker thread: refreshes the disk cache and hashes the installed jars. */
    private static Result prepare(@Nullable PackIndex index) {
        if (index == null) {
            return new Result(null, List.of(), System.currentTimeMillis(), true);
        }
        CACHE.save(OWNER, REPO, index);
        return new Result(index, buildItems(index), System.currentTimeMillis(), false);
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
            items.add(new ModUpdateItem(
                    file.path(),
                    fileName,
                    PackCategory.of(file.path()),
                    file.sha512(),
                    file.downloads(),
                    file.fileSize(),
                    installed,
                    upToDate ? UpdateStatus.UP_TO_DATE : UpdateStatus.UPDATABLE,
                    null));
        }
        return List.copyOf(items);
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

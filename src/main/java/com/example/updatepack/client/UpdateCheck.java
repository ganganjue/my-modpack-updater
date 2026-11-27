package com.example.updatepack.client;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.annotation.Nullable;

import com.example.updatepack.Updatepack;
import com.example.updatepack.network.GitHubClient;
import com.example.updatepack.network.Manifest;
import com.example.updatepack.util.LocalModsScanner;
import com.example.updatepack.util.ManifestCache;
import com.example.updatepack.util.ManifestStatus;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;

/**
 * Checks the modpack repository once per game launch and remembers the outcome.
 *
 * <p>The main menu kicks this off, so the update screen can open with data already available and a
 * player sees whether anything needs updating without opening anything. Results are cached on disk
 * as well, so the screen can paint instantly even before this check completes.</p>
 */
public final class UpdateCheck {
    // Configure the modpack repository here before distributing the mod.
    public static final String OWNER = "ganganjue";
    public static final String REPO = "Updatepack";

    private static final SystemToast.SystemToastId TOAST_ID = new SystemToast.SystemToastId(6000L);
    private static final ManifestCache CACHE = new ManifestCache();
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private static volatile Result latest;
    private static CompletableFuture<Result> current = CompletableFuture.completedFuture(null);

    /**
     * @param manifest  the fetched manifest, or {@code null} when the check failed
     * @param updates   number of entries that need an update
     * @param checkedAt epoch millis of the check
     * @param failed    whether the check itself failed (offline, HTTP error, bad JSON)
     */
    public record Result(@Nullable Manifest manifest, int updates, long checkedAt, boolean failed) {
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
        return GitHubClient.fetchLatestManifest(OWNER, REPO)
                .thenApply(UpdateCheck::prepare)
                .thenApplyAsync(result -> {
                    latest = result;
                    if (notify && !result.failed() && result.updates() > 0) {
                        showToast(result.updates());
                    }
                    return result;
                }, Minecraft.getInstance());
    }

    /** Runs on a worker thread: scans {@code mods/} and refreshes the disk cache. */
    private static Result prepare(@Nullable Manifest manifest) {
        if (manifest == null) {
            return new Result(null, 0, System.currentTimeMillis(), true);
        }
        CACHE.save(OWNER, REPO, manifest);

        LocalModsScanner.Index index;
        try {
            index = LocalModsScanner.scan();
        } catch (RuntimeException e) {
            Updatepack.LOGGER.warn("Could not scan the mods folder; counting every entry as unknown", e);
            index = LocalModsScanner.Index.EMPTY;
        }
        return new Result(manifest, ManifestStatus.countUpdates(manifest, index), System.currentTimeMillis(), false);
    }

    private static void showToast(int updates) {
        SystemToast.add(Minecraft.getInstance().getToasts(), TOAST_ID,
                Component.translatable("gui.updatepack.toast.title"),
                Component.translatable("gui.updatepack.toast.updates", String.valueOf(updates)));
    }
}

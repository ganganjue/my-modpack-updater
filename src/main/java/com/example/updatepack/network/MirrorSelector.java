package com.example.updatepack.network;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

/**
 * Measures the GitHub mirrors once and remembers the fastest one for the whole session.
 *
 * <p>The probe is kicked off from {@code FMLClientSetupEvent}, so it runs while the game is still
 * loading the main menu and its result is ready before the first pack download. That matters
 * because the {@code .mrpack} is several megabytes: probing inside the download path used to add
 * up to six seconds of nothing before the first byte arrived.</p>
 *
 * <p>Measuring needs a real release asset URL, so the newest release is resolved first, and every
 * mirror is asked for the first byte of that same asset. Downloads run through the measured URL,
 * which makes the comparison honest. The choice is reused for {@link #CHOICE_TTL_MILLIS} and only
 * re-measured after that, so pressing refresh does not pay for a probe every time.</p>
 *
 * <p>Mirrors only rewrite {@code https://github.com/...} URLs. Anything else (Modrinth's CDN, for
 * example) is never proxied, so those URLs always stay direct.</p>
 */
public final class MirrorSelector {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final String GITHUB_PREFIX = "https://github.com/";
    /** How long one measurement stays valid; refreshing within this window reuses it. */
    private static final long CHOICE_TTL_MILLIS = 30L * 60_000L;
    /** Upper bound for a whole probe round; each mirror also times out inside {@link MirrorProbe}. */
    private static final long PROBE_TIMEOUT_SECONDS = 6L;

    /**
     * @param mirror   the fastest source, or {@link GitHubMirror#DIRECT} when none answered
     * @param millis   time to first byte of the probe, {@code 0} when nothing answered
     * @param probedAt epoch millis of the measurement
     * @param target   asset URL the probe used
     */
    public record Choice(GitHubMirror mirror, long millis, long probedAt, String target) {
        /** @return whether the measurement is recent enough to be reused. */
        boolean fresh() {
            return System.currentTimeMillis() - this.probedAt < CHOICE_TTL_MILLIS;
        }

        /** @return whether no mirror answered, so the direct connection was kept. */
        boolean direct() {
            return this.mirror.isDirect();
        }
    }

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "updatepack-mirror-probe");
        thread.setDaemon(true);
        return thread;
    });

    @Nullable
    private static volatile Choice choice;
    /** The start-up probe, kept so downloads can wait for it instead of probing again. */
    @Nullable
    private static volatile CompletableFuture<Choice> warmUp;

    private MirrorSelector() {}

    /**
     * Starts the start-up speed test, or returns the one already running.
     *
     * <p>Safe to call from anywhere and as often as needed: only the first call does work. The
     * future completes with {@code null} when the asset could not be resolved, in which case
     * downloads fall back to {@link #choose(String)}, which measures on demand.</p>
     */
    public static CompletableFuture<Choice> warmUp(String owner, String repo) {
        CompletableFuture<Choice> running = warmUp;
        if (running != null) {
            return running;
        }
        synchronized (MirrorSelector.class) {
            if (warmUp == null) {
                warmUp = CompletableFuture.supplyAsync(() -> measure(owner, repo), WORKER);
            }
            return warmUp;
        }
    }

    /** @return the most recent measurement, or {@code null} before the first one finished. */
    @Nullable
    public static Choice current() {
        return choice;
    }

    /**
     * Picks the source to download {@code assetUrl} from.
     *
     * <p>Blocking, but never for long: a fresh measurement is used as is, a running start-up probe
     * is awaited (it already knows the answer), and only a missing or stale one is measured here.
     * Called from pack-fetch worker threads.</p>
     */
    public static GitHubMirror choose(@Nullable String assetUrl) {
        if (assetUrl == null || !assetUrl.startsWith(GITHUB_PREFIX)) {
            return GitHubMirror.DIRECT;
        }
        Choice cached = choice;
        if (cached != null && cached.fresh()) {
            return cached.mirror();
        }
        CompletableFuture<Choice> pending = warmUp;
        if (pending != null && !pending.isDone()) {
            try {
                Choice warm = pending.get(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (warm != null && warm.fresh()) {
                    return warm.mirror();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return GitHubMirror.DIRECT;
            } catch (ExecutionException | TimeoutException e) {
                LOGGER.debug("Waiting for the start-up speed probe failed", e);
            }
        }
        Choice measured = probe(assetUrl);
        return measured == null ? GitHubMirror.DIRECT : measured.mirror();
    }

    /** Resolves the asset, measures every mirror against it and stores the winner. */
    @Nullable
    private static Choice measure(String owner, String repo) {
        String target = GitHubClient.latestPackAssetUrl(owner, repo);
        if (target == null || !target.startsWith(GITHUB_PREFIX)) {
            LOGGER.warn("Could not resolve the latest pack asset of {}/{}; the speed probe is skipped",
                    owner, repo);
            return null;
        }
        Choice measured = probe(target);
        if (measured == null) {
            return null;
        }
        if (measured.direct()) {
            LOGGER.warn("No GitHub source answered the speed probe; downloads stay on the direct connection");
        } else {
            LOGGER.info("Fastest GitHub source: {} ({} ms)", measured.mirror().label(), measured.millis());
        }
        return measured;
    }

    /** Runs one probe round against {@code target} and remembers the outcome. */
    @Nullable
    private static Choice probe(String target) {
        try {
            List<MirrorProbe.Result> results = MirrorProbe.probeAll(GitHubMirror.DEFAULTS, target)
                    .get(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            MirrorProbe.Result best = MirrorProbe.fastest(results);
            Choice measured = best == null
                    // Store the failure too: re-probing on every download would just stall again.
                    ? new Choice(GitHubMirror.DIRECT, 0L, System.currentTimeMillis(), target)
                    : new Choice(best.mirror(), best.millis(), System.currentTimeMillis(), target);
            choice = measured;
            LOGGER.debug("Speed probe finished: {} ({} ms)", measured.mirror().label(), measured.millis());
            return measured;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            LOGGER.debug("GitHub source probe failed; using the direct connection", e);
            return null;
        }
    }
}

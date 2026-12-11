package com.example.updatepack.network;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.example.updatepack.util.ModVersion;
import com.mojang.logging.LogUtils;

/**
 * Measures how fast each {@link GitHubMirror} answers, so downloads can use the quickest one.
 *
 * <p>Each probe requests the first two bytes of a real release asset and only waits for the
 * response headers, so even a large jar costs almost no traffic. Blocking work stays off the
 * client thread; callers hop back with {@code thenAcceptAsync(..., Minecraft.getInstance())}.</p>
 */
public final class MirrorProbe {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(4);
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(4);

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private MirrorProbe() {}

    /**
     * @param mirror    the source that was measured
     * @param reachable whether it answered with a usable status
     * @param millis    time to first response byte, 0 when unreachable
     * @param detail    failure reason for the tooltip / log, empty on success
     */
    public record Result(GitHubMirror mirror, boolean reachable, long millis, String detail) {
    }

    /** Probes every mirror in parallel and returns one result per mirror, in input order. */
    public static CompletableFuture<List<Result>> probeAll(List<GitHubMirror> mirrors, String sampleUrl) {
        List<CompletableFuture<Result>> probes = new ArrayList<>(mirrors.size());
        for (GitHubMirror mirror : mirrors) {
            probes.add(probe(mirror, sampleUrl));
        }
        return CompletableFuture.allOf(probes.toArray(CompletableFuture[]::new))
                .thenApply(ignored -> probes.stream().map(CompletableFuture::join).toList())
                .exceptionally(throwable -> {
                    LOGGER.warn("Mirror probe failed unexpectedly", throwable);
                    return List.of();
                });
    }

    /** @return the reachable mirror with the lowest latency, or {@code null} when none answered. */
    @Nullable
    public static Result fastest(List<Result> results) {
        Result best = null;
        for (Result result : results) {
            if (!result.reachable()) {
                continue;
            }
            if (best == null || result.millis() < best.millis()) {
                best = result;
            }
        }
        return best;
    }

    private static CompletableFuture<Result> probe(GitHubMirror mirror, String sampleUrl) {
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(mirror.apply(sampleUrl)))
                    .timeout(PROBE_TIMEOUT)
                    .header("User-Agent", ModVersion.userAgent())
                    // Ask for a single byte: enough to prove the path works, cheap even on a proxy
                    // that ignores Range.
                    .header("Range", "bytes=0-0")
                    .GET()
                    .build();
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(new Result(mirror, false, 0L, "bad url"));
        }

        long start = System.nanoTime();
        // ofInputStream completes as soon as the headers arrive, which is what we want to measure.
        return HTTP_CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                .handle((response, throwable) -> {
                    long millis = (System.nanoTime() - start) / 1_000_000L;
                    if (throwable != null) {
                        return new Result(mirror, false, 0L, rootMessage(throwable));
                    }
                    closeQuietly(response.body());
                    int status = response.statusCode();
                    if (status >= 200 && status < 400) {
                        return new Result(mirror, true, millis, "");
                    }
                    return new Result(mirror, false, 0L, "HTTP " + status);
                });
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message != null && !message.isBlank() ? message : current.getClass().getSimpleName();
    }

    private static void closeQuietly(@Nullable InputStream stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (IOException ignored) {
            // aborting the probe body on purpose
        }
    }
}

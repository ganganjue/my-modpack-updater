package com.example.updatepack.download;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.example.updatepack.network.GitHubMirror;
import com.example.updatepack.util.Hashing;
import com.example.updatepack.util.ModVersion;
import com.mojang.logging.LogUtils;

import net.neoforged.fml.loading.FMLPaths;

/**
 * Downloads release assets into a staging folder next to the game directory.
 *
 * <p>Large jars are fetched with several parallel HTTP range requests (the same trick aria2 uses
 * with {@code -x/-s}); servers without range support, and any failure in the middle of a chunked
 * transfer, fall back to a plain single-stream download. Progress and speed are reported to the
 * caller so the screen can draw a progress bar.</p>
 *
 * <p>Staged files keep the pack's folder layout under the staging directory
 * ({@code staging/mods/...}, {@code staging/config/...}), so the early service can move a whole
 * subtree back without guessing where a file belongs.</p>
 *
 * <p>Nothing is written outside the staging directory here: the staged files and the update plan
 * are applied by the early service on the next launch. All methods are blocking and are meant to
 * run on a worker thread.</p>
 */
public final class StagingManager {
    private static final Logger LOGGER = LogUtils.getLogger();

    public static final String STAGING_DIR_NAME = "modpack-update-staging";
    public static final String BACKUP_DIR_NAME = "modpack-update-backup";
    private static final String TEMP_SUFFIX = ".tmp";
    private static final String OVERRIDES_DIR = "overrides/";
    private static final String CLIENT_OVERRIDES_DIR = "client-overrides/";

    private static final String USER_AGENT = ModVersion.userAgent();

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    /** Generous: a single jar can be several megabytes on a slow line. */
    private static final Duration DOWNLOAD_TIMEOUT = Duration.ofMinutes(2);

    /** Parallel connections per file, mirroring aria2's default {@code -x4}. */
    private static final int CHUNK_CONNECTIONS = 4;
    /** Below this size the extra requests cost more than they save. */
    private static final long MIN_CHUNKED_SIZE = 512L * 1024L;
    /** One part per this many bytes, capped by {@link #CHUNK_CONNECTIONS}. */
    private static final long BYTES_PER_CHUNK = 256L * 1024L;
    private static final long PROGRESS_INTERVAL_NANOS = 150_000_000L;

    private static final int CHUNK_THREADS = CHUNK_CONNECTIONS * DownloadQueue.MAX_CONCURRENT_DOWNLOADS;
    private static final ExecutorService CHUNK_POOL = Executors.newFixedThreadPool(CHUNK_THREADS, daemonFactory());

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            // GitHub release assets redirect to objects.githubusercontent.com.
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public Path getStagingDir() {
        return FMLPaths.GAMEDIR.get().resolve(STAGING_DIR_NAME);
    }

    public Path getBackupDir() {
        return FMLPaths.GAMEDIR.get().resolve(BACKUP_DIR_NAME);
    }

    /**
     * Downloads one pack file into the staging directory and verifies its SHA-512.
     *
     * <p>The staged copy keeps the pack layout: {@code config/foo.toml} lands in
     * {@code staging/config/foo.toml}, so the early service can apply it by relative path alone.</p>
     *
     * @param path            pack relative path, e.g. {@code mods/create.jar}
     * @param downloadUrl     URL taken from the pack index ({@code files[].downloads}) as-is
     * @param expectedSha512  SHA-512 from the pack index, lower case hex
     * @return the staged file (inside {@link #getStagingDir()})
     * @throws IOException on a failed transfer, a missing hash, a mismatch, or an unusable path;
     *                     the temporary file is always removed on failure
     */
    public Path downloadToStaging(String path, String downloadUrl, String expectedSha512,
                                  GitHubMirror mirror, @Nullable Consumer<DownloadProgress> listener) throws IOException {
        String relativePath = requireSafeRelativePath(path);
        if (expectedSha512 == null || expectedSha512.isBlank()) {
            throw new IOException("Pack entry for " + relativePath
                    + " has no sha512; refusing to stage an unverified file");
        }
        if (downloadUrl == null || downloadUrl.isBlank()) {
            throw new IOException("Pack entry for " + relativePath + " has no download url");
        }
        String url = mirror.apply(downloadUrl.trim());

        Path staging = this.getStagingDir();
        Path target = staging.resolve(relativePath).normalize();
        if (!target.startsWith(staging)) {
            throw new IOException("Refusing path outside the staging directory: " + path);
        }
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = target.resolveSibling(target.getFileName() + TEMP_SUFFIX);

        boolean staged = false;
        try {
            download(url, temp, listener);

            String actualHash = Hashing.sha512(temp);
            if (!actualHash.equalsIgnoreCase(expectedSha512.trim())) {
                throw new IOException("SHA-512 mismatch for " + relativePath
                        + ": expected " + expectedSha512 + " but got " + actualHash);
            }

            moveIntoPlace(temp, target);
            staged = true;
            LOGGER.info("Staged {} ({} bytes)", relativePath, Files.size(target));
            return target;
        } finally {
            if (!staged) {
                deleteQuietly(temp);
            }
        }
    }

    /**
     * Copies one {@code overrides/} file out of the pack archive into the staging folder.
     *
     * <p>Overrides carry no download URL: their bytes are already in the {@code .mrpack}, so the
     * archive is read by name ({@link ZipFile}) instead of sequentially. {@code client-overrides/}
     * is preferred over {@code overrides/}, matching how the index was built.</p>
     *
     * @param mrpack          the downloaded {@code .mrpack}
     * @param path            pack relative path, e.g. {@code config/foo.toml}
     * @param expectedSha512  SHA-512 computed when the index was parsed, or {@code null} to skip the
     *                        check
     * @return the staged file (inside {@link #getStagingDir()})
     * @throws IOException when the archive or the entry is missing, or the content does not match
     */
    public Path extractOverride(Path mrpack, String path, @Nullable String expectedSha512) throws IOException {
        String relativePath = requireSafeRelativePath(path);
        if (mrpack == null || !Files.isRegularFile(mrpack)) {
            throw new IOException("Temporary pack is unavailable, please check for updates again");
        }

        Path staging = this.getStagingDir();
        Path target = staging.resolve(relativePath).normalize();
        if (!target.startsWith(staging)) {
            throw new IOException("Refusing path outside the staging directory: " + path);
        }
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = target.resolveSibling(target.getFileName() + TEMP_SUFFIX);

        boolean staged = false;
        try {
            Files.deleteIfExists(temp);
            try (ZipFile zip = new ZipFile(mrpack.toFile(), StandardCharsets.UTF_8)) {
                ZipEntry entry = findOverrideEntry(zip, relativePath);
                if (entry == null) {
                    throw new IOException("Override entry is missing from the pack: " + relativePath);
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
                }
            }

            if (expectedSha512 != null && !expectedSha512.isBlank()) {
                String actualHash = Hashing.sha512(temp);
                if (!actualHash.equalsIgnoreCase(expectedSha512.trim())) {
                    throw new IOException("SHA-512 mismatch for " + relativePath
                            + ": expected " + expectedSha512 + " but got " + actualHash);
                }
            }

            moveIntoPlace(temp, target);
            staged = true;
            LOGGER.info("Extracted override {} ({} bytes)", relativePath, Files.size(target));
            return target;
        } finally {
            if (!staged) {
                deleteQuietly(temp);
            }
        }
    }

    /** @return the archive entry for {@code path}, preferring the client only override folder. */
    @Nullable
    private static ZipEntry findOverrideEntry(ZipFile zip, String path) {
        ZipEntry entry = zip.getEntry(CLIENT_OVERRIDES_DIR + path);
        if (entry != null && !entry.isDirectory()) {
            return entry;
        }
        entry = zip.getEntry(OVERRIDES_DIR + path);
        return entry == null || entry.isDirectory() ? null : entry;
    }

    /* ------------------------------------------------------------------ transfer */

    private static void download(String url, Path destination,
                                 @Nullable Consumer<DownloadProgress> listener) throws IOException {
        long total = probeTotalSize(url);
        if (total >= MIN_CHUNKED_SIZE) {
            try {
                downloadChunked(url, destination, total, listener);
                return;
            } catch (IOException | RuntimeException e) {
                // Range unsupported or a chunk failed: start over with one connection.
                LOGGER.warn("Multi-connection download failed for {}, retrying with a single stream", url, e);
                Files.deleteIfExists(destination);
            }
        }
        downloadSingle(url, destination, Math.max(total, -1L), listener);
    }

    /** @return the total size when the server supports ranges, or -1 when it does not. */
    private static long probeTotalSize(String url) {
        try {
            HttpRequest request = request(url).header("Range", "bytes=0-0").GET().build();
            HttpResponse<InputStream> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            String contentRange = response.headers().firstValue("Content-Range").orElse("");
            closeQuietly(response);
            if (status == 206) {
                return parseContentRangeTotal(contentRange);
            }
        } catch (IOException e) {
            // The real download will surface a proper error; probing is best effort.
            LOGGER.debug("Range probe failed for {}", url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return -1L;
    }

    private static long parseContentRangeTotal(String header) {
        int slash = header.lastIndexOf('/');
        if (slash < 0) {
            return -1L;
        }
        try {
            return Long.parseLong(header.substring(slash + 1).trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static void downloadChunked(String url, Path destination, long total,
                                        @Nullable Consumer<DownloadProgress> listener) throws IOException {
        int parts = (int) Math.min(CHUNK_CONNECTIONS, total / BYTES_PER_CHUNK + 1L);
        parts = Math.max(1, parts);
        long chunkSize = total / parts;
        ProgressMeter meter = new ProgressMeter(total, listener);

        try (var file = new java.io.RandomAccessFile(destination.toFile(), "rw")) {
            file.setLength(total);
            FileChannel channel = file.getChannel();

            List<CompletableFuture<Void>> tasks = new ArrayList<>(parts);
            for (int index = 0; index < parts; index++) {
                long start = index * chunkSize;
                long end = index == parts - 1 ? total - 1 : start + chunkSize - 1;
                tasks.add(CompletableFuture.runAsync(() -> {
                    try {
                        downloadRange(url, channel, start, end, meter);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }, CHUNK_POOL));
            }

            try {
                CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new)).join();
            } catch (CompletionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof UncheckedIOException unchecked) {
                    throw unchecked.getCause();
                }
                throw new IOException("Multi-connection download failed: " + cause, cause);
            }
        }

        if (Files.size(destination) != total) {
            throw new IOException("Incomplete chunked download: " + Files.size(destination) + "/" + total);
        }
        meter.finish();
    }

    private static void downloadRange(String url, FileChannel channel, long start, long end,
                                      ProgressMeter meter) throws IOException {
        HttpRequest request = request(url).header("Range", "bytes=" + start + "-" + end).GET().build();
        HttpResponse<InputStream> response;
        try {
            response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while downloading " + url, e);
        }
        if (response.statusCode() != 206) {
            closeQuietly(response);
            throw new IOException("Server ignored the range request (HTTP " + response.statusCode() + ")");
        }

        long expected = end - start + 1;
        long written = 0;
        try (InputStream in = response.body()) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                channel.write(ByteBuffer.wrap(buffer, 0, read), start + written);
                written += read;
                meter.add(read);
            }
        }
        if (written != expected) {
            throw new IOException("Short chunk: expected " + expected + " bytes, got " + written);
        }
    }

    private static void downloadSingle(String url, Path destination, long knownTotal,
                                       @Nullable Consumer<DownloadProgress> listener) throws IOException {
        HttpRequest request = request(url).GET().build();
        HttpResponse<InputStream> response;
        try {
            response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while downloading " + url, e);
        }

        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            closeQuietly(response);
            throw new IOException("HTTP " + status + " while downloading " + url);
        }

        long total = knownTotal > 0 ? knownTotal
                : response.headers().firstValueAsLong("Content-Length").orElse(-1L);
        ProgressMeter meter = new ProgressMeter(total, listener);

        try (InputStream in = response.body();
             OutputStream out = Files.newOutputStream(destination,
                     StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                meter.add(read);
            }
        }
        meter.finish();
    }

    private static HttpRequest.Builder request(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .timeout(DOWNLOAD_TIMEOUT)
                .header("User-Agent", USER_AGENT);
    }

    private static void closeQuietly(HttpResponse<InputStream> response) {
        try {
            response.body().close();
        } catch (IOException ignored) {
            // nothing useful to do while failing
        }
    }

    /* ------------------------------------------------------------------ progress */

    /** Accumulates bytes across chunk threads and emits a smoothed speed a few times per second. */
    private static final class ProgressMeter {
        private final long total;
        @Nullable
        private final Consumer<DownloadProgress> listener;
        private final AtomicLong done = new AtomicLong();
        // Start one interval in the past so the very first sample is reported immediately; without
        // it a small jar finishing in <150ms would only ever show the final 100% event.
        private long lastEmitNanos = System.nanoTime() - PROGRESS_INTERVAL_NANOS;
        private long lastSampleBytes;
        private long lastSampleNanos = System.nanoTime();
        private double speed;

        ProgressMeter(long total, @Nullable Consumer<DownloadProgress> listener) {
            this.total = total;
            this.listener = listener;
        }

        void add(long bytes) {
            long now = this.done.addAndGet(bytes);
            if (this.listener == null) {
                return;
            }
            long nanos = System.nanoTime();
            if (nanos - this.lastEmitNanos < PROGRESS_INTERVAL_NANOS) {
                return;
            }
            synchronized (this) {
                if (nanos - this.lastEmitNanos < PROGRESS_INTERVAL_NANOS) {
                    return;
                }
                this.lastEmitNanos = nanos;
                long deltaBytes = now - this.lastSampleBytes;
                long deltaNanos = nanos - this.lastSampleNanos;
                if (deltaNanos > 0) {
                    double instant = deltaBytes * 1_000_000_000.0 / deltaNanos;
                    this.speed = this.speed <= 0 ? instant : this.speed * 0.6 + instant * 0.4;
                }
                this.lastSampleBytes = now;
                this.lastSampleNanos = nanos;
            }
            this.listener.accept(new DownloadProgress(now, this.total, this.speed));
        }

        void finish() {
            if (this.listener == null) {
                return;
            }
            long done = this.total > 0 ? this.total : this.done.get();
            this.listener.accept(new DownloadProgress(done, this.total, 0.0));
        }
    }

    /* ------------------------------------------------------------------ helpers */

    /** Same-directory rename, which is atomic on every file system used for a game directory. */
    private static void moveIntoPlace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            // Exotic file systems (some network shares) cannot do it atomically; a plain replace
            // is still better than leaving a half written target behind.
            LOGGER.warn("Atomic move unsupported for {}, falling back to a normal replace", target);
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Rejects path tricks in a pack supplied path.
     *
     * <p>Only a relative, forward slashed path is accepted: no drive letters, no absolute roots and
     * no {@code ..} segment, so a download can never land outside the staging directory.</p>
     */
    private static String requireSafeRelativePath(String path) throws IOException {
        if (path == null || path.isBlank()) {
            throw new IOException("Pack entry has an empty path");
        }
        String slashed = path.replace('\\', '/').trim();
        while (slashed.startsWith("./")) {
            slashed = slashed.substring(2);
        }
        if (slashed.startsWith("/") || slashed.indexOf(':') >= 0) {
            throw new IOException("Refusing absolute path in the pack: " + path);
        }
        for (String segment : slashed.split("/")) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IOException("Refusing unsafe path in the pack: " + path);
            }
        }
        return slashed;
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOGGER.warn("Could not delete temporary file {}", path, e);
        }
    }

    private static ThreadFactory daemonFactory() {
        var counter = new java.util.concurrent.atomic.AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, "updatepack-chunk-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}

package com.example.updatepack.network;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.example.updatepack.util.Hashing;
import com.example.updatepack.util.ModVersion;
import com.mojang.logging.LogUtils;

/**
 * Talks to GitHub to obtain the modpack's {@code .mrpack} and reads its index.
 *
 * <p>The pack comes from a GitHub Release asset, never from a mod loader API: the latest release is
 * queried, the first {@code *.mrpack} asset is downloaded to a temporary file, and
 * {@code modrinth.index.json} is read out of the zip with a streaming {@link ZipInputStream} (no
 * random access, so it works on every platform).</p>
 *
 * <p>Every entry whose client environment is not {@code unsupported} survives parsing, whatever
 * its folder: the screen groups them into mods, resource packs, shaders and configs. Entries with a
 * suspicious path, without a SHA-512 and a download URL, or that the game itself owns
 * ({@code options.txt}, {@code saves/}, …) are dropped because they cannot be installed safely. Files stored in {@code overrides/} and {@code client-overrides/} are added
 * afterwards as {@link PackSource#OVERRIDE} entries, so they show up in the same tabs.</p>
 */
public final class GitHubClient {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final String LATEST_RELEASE_URL = "https://api.github.com/repos/%s/%s/releases/latest";
    /** Derived from the built version so it cannot drift from {@code gradle.properties}. */
    private static final String USER_AGENT = ModVersion.userAgent();
    private static final String MRPACK_SUFFIX = ".mrpack";
    /** Entry read from the zip root. */
    private static final String INDEX_NAME = "modrinth.index.json";
    /** Files shared by client and server. */
    private static final String OVERRIDES_DIR = "overrides/";
    /** Client only files; they win over {@link #OVERRIDES_DIR} on the same path. */
    private static final String CLIENT_OVERRIDES_DIR = "client-overrides/";

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofMinutes(2);
    /** A pack is a few megabytes on a possibly slow line; the API call above stays short. */
    private static final Duration ASSET_TIMEOUT = Duration.ofMinutes(10);
    private static final long PROGRESS_INTERVAL_NANOS = 200_000_000L;
    /** Picking a mirror must never delay the transfer noticeably. */
    private static final long MIRROR_PROBE_TIMEOUT_SECONDS = 6L;

    private static final Gson GSON = new Gson();

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            // Release assets redirect to objects.githubusercontent.com.
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final ExecutorService WORKER = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "updatepack-pack-fetch");
        thread.setDaemon(true);
        return thread;
    });

    private GitHubClient() {}

    /**
     * Fetches and parses the index of the newest release's {@code .mrpack}.
     *
     * @return the parsed index, or {@code null} when the release, the asset or the index is missing
     *         or unreadable; callers show the regular "check failed" state in that case
     */
    public static CompletableFuture<PackIndex> fetchLatestPackIndex(String owner, String repo) {
        return fetchLatestPackIndex(owner, repo, PackProgressListener.NONE);
    }

    /**
     * Same as {@link #fetchLatestPackIndex(String, String)}, reporting the archive transfer.
     *
     * @param listener receives throttled progress for the {@code .mrpack} download itself
     */
    public static CompletableFuture<PackIndex> fetchLatestPackIndex(String owner, String repo,
                                                                   PackProgressListener listener) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return fetchBlocking(owner, repo, listener);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                LOGGER.warn("Interrupted while fetching the pack index from {}/{}", owner, repo);
                return null;
            } catch (Exception e) {
                LOGGER.warn("Could not fetch the pack index from {}/{}", owner, repo, e);
                return null;
            }
        }, WORKER);
    }

    @Nullable
    private static PackIndex fetchBlocking(String owner, String repo, PackProgressListener listener)
            throws IOException, InterruptedException {
        Asset asset = findLatestMrpackAsset(owner, repo);
        if (asset == null) {
            LOGGER.warn("Latest release of {}/{} has no {} asset", owner, repo, MRPACK_SUFFIX);
            return null;
        }
        LOGGER.info("Downloading pack asset {} ({} bytes)", asset.name(), asset.size());

        GitHubMirror mirror = chooseSource(asset.url());
        Path tempFile = Files.createTempFile("updatepack-", MRPACK_SUFFIX);
        boolean parsed = false;
        try {
            try {
                download(mirror.apply(asset.url()), tempFile, asset.size(), listener);
            } catch (IOException e) {
                if (mirror.isDirect()) {
                    throw e;
                }
                // A proxy that answered the probe can still fail on the real body; the direct
                // connection is the safe fallback.
                LOGGER.warn("Download through {} failed, falling back to the direct connection",
                        mirror.label(), e);
                download(asset.url(), tempFile, asset.size(), listener);
            }

            PackIndex index = readIndex(tempFile);
            if (index == null) {
                return null;
            }
            parsed = true;
            LOGGER.info("Read pack index {} with {} client entr(es) via {}", index.versionId(),
                    index.files().size(), mirror.label());
            return index.withTempMrpack(tempFile);
        } finally {
            if (!parsed) {
                deleteQuietly(tempFile);
            }
        }
    }

    /**
     * Picks the fastest reachable source for a release asset.
     *
     * <p>The {@code .mrpack} is several megabytes; on networks where github.com is slow a proxy
     * mirror makes the difference between a few seconds and a timeout. Only {@code github.com}
     * URLs can be proxied, so anything else stays direct.</p>
     */
    private static GitHubMirror chooseSource(String assetUrl) {
        if (assetUrl == null || !assetUrl.startsWith("https://github.com/")) {
            return GitHubMirror.DIRECT;
        }
        try {
            var results = MirrorProbe.probeAll(GitHubMirror.DEFAULTS, assetUrl)
                    .get(MIRROR_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            MirrorProbe.Result best = MirrorProbe.fastest(results);
            if (best != null) {
                LOGGER.info("Pack asset source: {} ({} ms)", best.mirror().label(), best.millis());
                return best.mirror();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            LOGGER.debug("Pack asset source probe failed; using the direct connection", e);
        }
        return GitHubMirror.DIRECT;
    }

    /** @return the first {@code *.mrpack} asset of the latest release, or {@code null}. */
    @Nullable
    private static Asset findLatestMrpackAsset(String owner, String repo) throws IOException, InterruptedException {
        String endpoint = String.format(Locale.ROOT, LATEST_RELEASE_URL, owner, repo);
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(REQUEST_TIMEOUT)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/vnd.github+json")
                .GET()
                .build();
        HttpResponse<String> response =
                HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            LOGGER.warn("GitHub release request for {}/{} returned HTTP {}", owner, repo, response.statusCode());
            return null;
        }

        JsonElement root = JsonParser.parseString(response.body());
        if (!root.isJsonObject()) {
            return null;
        }
        JsonElement assetsElement = root.getAsJsonObject().get("assets");
        if (assetsElement == null || !assetsElement.isJsonArray()) {
            return null;
        }

        JsonArray assets = assetsElement.getAsJsonArray();
        for (JsonElement assetElement : assets) {
            if (!assetElement.isJsonObject()) {
                continue;
            }
            JsonObject asset = assetElement.getAsJsonObject();
            String name = asString(asset.get("name"));
            if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(MRPACK_SUFFIX)) {
                continue;
            }
            String url = asString(asset.get("browser_download_url"));
            if (url != null) {
                LOGGER.info("Using pack asset {}", name);
                return new Asset(url, name, assetSize(asset));
            }
        }
        return null;
    }

    /**
     * Streams {@code url} into {@code destination}, reporting progress on the way.
     *
     * <p>A streaming body is used instead of {@code BodyHandlers.ofFile} so the transfer can be
     * measured; a 7 MB pack on a slow line otherwise gives no sign of life for a minute.</p>
     */
    private static void download(String url, Path destination, long expectedSize,
                                 PackProgressListener listener) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(ASSET_TIMEOUT)
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();
        HttpResponse<InputStream> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            response.body().close();
            throw new IOException("HTTP " + status + " while downloading " + url);
        }

        long total = expectedSize > 0 ? expectedSize
                : response.headers().firstValueAsLong("Content-Length").orElse(-1L);
        PackMeter meter = new PackMeter(total, listener);
        try (InputStream in = response.body();
             OutputStream out = Files.newOutputStream(destination,
                     StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                meter.add(read);
            }
        }
        meter.finish();
        if (total > 0 && Files.size(destination) != total) {
            throw new IOException("Incomplete pack download: " + Files.size(destination) + "/" + total);
        }
    }

    /** Streams the zip and parses {@code modrinth.index.json} from it. */
    @Nullable
    private static PackIndex readIndex(Path mrpack) throws IOException {
        String json = null;
        try (InputStream in = Files.newInputStream(mrpack);
             ZipInputStream zip = new ZipInputStream(in)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (INDEX_NAME.equals(name) || name.endsWith("/" + INDEX_NAME)) {
                    json = new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                    break;
                }
            }
        }
        if (json == null) {
            LOGGER.warn("{} is not a valid modpack: {} missing", mrpack.getFileName(), INDEX_NAME);
            return null;
        }

        PackIndex parsed;
        try {
            parsed = GSON.fromJson(json, PackIndex.class);
        } catch (RuntimeException e) {
            LOGGER.warn("Could not parse {} in {}", INDEX_NAME, mrpack.getFileName(), e);
            return null;
        }
        if (parsed == null) {
            return null;
        }
        List<PackFile> entries = keepClientEntries(parsed.files());
        List<PackFile> overrides = readOverrides(mrpack, pathsOf(entries));
        if (!overrides.isEmpty()) {
            List<PackFile> merged = new ArrayList<>(entries.size() + overrides.size());
            merged.addAll(entries);
            merged.addAll(overrides);
            entries = merged;
        }
        return new PackIndex(parsed.formatVersion(), parsed.versionId(), parsed.dependencies(),
                entries, null);
    }

    /**
     * Collects {@code overrides/} and {@code client-overrides/} from the archive.
     *
     * <p>{@code files[]} entries always win: a path already declared there is skipped. Between the
     * two override folders {@code client-overrides/} wins, so it is collected last and replaces any
     * entry of the same path. Each file is hashed while it is read, which gives overrides the same
     * SHA-512 comparison as remote entries and lets the extraction verify itself.</p>
     *
     * @return the override entries, one per path, or an empty list when the archive has none
     */
    private static List<PackFile> readOverrides(Path mrpack, Set<String> indexPaths) {
        Map<String, PackFile> byPath = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(mrpack.toFile(), StandardCharsets.UTF_8)) {
            collectOverrides(zip, OVERRIDES_DIR, indexPaths, byPath);
            collectOverrides(zip, CLIENT_OVERRIDES_DIR, indexPaths, byPath);
        } catch (IOException e) {
            // A broken archive must not hide the files[] part: those can still be installed.
            LOGGER.warn("Could not read overrides from {}", mrpack.getFileName(), e);
            return List.of();
        }
        return List.copyOf(byPath.values());
    }

    private static void collectOverrides(ZipFile zip, String prefix, Set<String> indexPaths,
                                         Map<String, PackFile> byPath) {
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (entry.isDirectory()) {
                continue;
            }
            String name = entry.getName();
            if (!name.startsWith(prefix)) {
                continue;
            }
            String relative = name.substring(prefix.length());
            if (relative.isBlank() || relative.endsWith("/")) {
                continue;
            }
            if (indexPaths.contains(relative)) {
                // files[] wins; the index entry has a download URL and an authoritative hash.
                continue;
            }
            if (!isSafeRelativePath(relative)) {
                LOGGER.warn("Ignoring override with a suspicious path: {}", name);
                continue;
            }
            if (GameFiles.isOwnedByTheGame(relative)) {
                LOGGER.debug("Ignoring game-owned override: {}", relative);
                continue;
            }
            String hash = hashOf(zip, entry);
            if (hash == null) {
                continue;
            }
            byPath.put(relative, new PackFile(relative, Map.of(PackFile.SHA512, hash),
                    new PackEnv("required", PackEnv.UNSUPPORTED), List.of(), entry.getSize(),
                    PackSource.OVERRIDE));
        }
    }

    /** @return the SHA-512 of one zip entry, or {@code null} when it cannot be read. */
    @Nullable
    private static String hashOf(ZipFile zip, ZipEntry entry) {
        try (InputStream in = zip.getInputStream(entry)) {
            return Hashing.sha512(in);
        } catch (IOException e) {
            LOGGER.warn("Could not hash override {} in {}", entry.getName(), zip.getName(), e);
            return null;
        }
    }

    private static Set<String> pathsOf(List<PackFile> files) {
        Set<String> paths = new LinkedHashSet<>(files.size());
        for (PackFile file : files) {
            paths.add(file.path());
        }
        return paths;
    }

    /** @return {@code true} for a relative path that cannot leave the game directory. */
    private static boolean isSafeRelativePath(String path) {
        String slashed = path.replace('\\', '/');
        if (slashed.startsWith("/") || slashed.indexOf(':') >= 0) {
            return false;
        }
        for (String segment : slashed.split("/")) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                return false;
            }
        }
        return true;
    }

    /**
     * Keeps every entry that can be installed on a client, whatever folder it lives in.
     *
     * <p>Server-only entries ({@code env.client == "unsupported"}) are dropped, as are entries whose
     * path could escape the game directory, files the game itself owns ({@link GameFiles}) and
     * entries without the hash/URL needed to verify and fetch them.</p>
     */
    private static List<PackFile> keepClientEntries(List<PackFile> files) {
        List<PackFile> kept = new ArrayList<>();
        int skippedGameOwned = 0;
        for (PackFile file : files) {
            if (file == null || file.path() == null || file.path().isBlank()) {
                continue;
            }
            String safePath = file.path().replace('\\', '/');
            if (safePath.startsWith("/") || safePath.contains("..")) {
                LOGGER.warn("Ignoring pack entry with a suspicious path: {}", file.path());
                continue;
            }
            if (GameFiles.isOwnedByTheGame(safePath)) {
                // options.txt, saves/, logs/… belong to the player; an update must not ship them.
                LOGGER.debug("Ignoring game-owned file from the pack: {}", safePath);
                skippedGameOwned++;
                continue;
            }
            if (file.env() != null && !file.env().isClientSupported()) {
                continue;
            }
            if (file.sha512() == null || file.firstDownload() == null) {
                LOGGER.warn("Skipping pack entry {} without sha512 or download url", file.path());
                continue;
            }
            kept.add(file);
        }
        if (skippedGameOwned > 0) {
            LOGGER.info("Ignored {} game-owned file(s) from the pack (options.txt, saves/, logs/, ...)",
                    skippedGameOwned);
        }
        return kept;
    }

    private static long assetSize(JsonObject asset) {
        JsonElement size = asset.get("size");
        if (size == null || size.isJsonNull() || !size.isJsonPrimitive()) {
            return -1L;
        }
        try {
            return size.getAsLong();
        } catch (RuntimeException e) {
            return -1L;
        }
    }

    /**
     * Accumulates bytes of the pack transfer and emits a smoothed speed a few times per second.
     */
    private static final class PackMeter {
        private final long total;
        private final PackProgressListener listener;
        private long done;
        private long lastEmitNanos = System.nanoTime() - PROGRESS_INTERVAL_NANOS;
        private long lastSampleBytes;
        private long lastSampleNanos = System.nanoTime();
        private double speed;

        PackMeter(long total, PackProgressListener listener) {
            this.total = total;
            this.listener = listener;
        }

        void add(long bytes) {
            this.done += bytes;
            long nanos = System.nanoTime();
            if (nanos - this.lastEmitNanos < PROGRESS_INTERVAL_NANOS) {
                return;
            }
            this.lastEmitNanos = nanos;
            long deltaBytes = this.done - this.lastSampleBytes;
            long deltaNanos = nanos - this.lastSampleNanos;
            if (deltaNanos > 0) {
                double instant = deltaBytes * 1_000_000_000.0 / deltaNanos;
                this.speed = this.speed <= 0 ? instant : this.speed * 0.6 + instant * 0.4;
            }
            this.lastSampleBytes = this.done;
            this.lastSampleNanos = nanos;
            this.listener.onProgress(this.done, this.total, this.speed);
        }

        void finish() {
            this.listener.onProgress(this.total > 0 ? this.total : this.done, this.total, 0.0);
        }
    }

    /** One release asset: what to fetch, what it is called, how big it is. */
    private record Asset(String url, String name, long size) {}

    @Nullable
    private static String asString(@Nullable JsonElement element) {
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return null;
        }
        String value = element.getAsString();
        return value == null || value.isBlank() ? null : value;
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOGGER.warn("Could not delete temporary pack {}", path, e);
        }
    }
}

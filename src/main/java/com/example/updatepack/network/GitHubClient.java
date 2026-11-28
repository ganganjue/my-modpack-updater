package com.example.updatepack.network;

import java.io.IOException;
import java.io.InputStream;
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
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
 * suspicious path, or without a SHA-512 and a download URL, are dropped because they cannot be
 * installed safely.</p>
 */
public final class GitHubClient {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final String LATEST_RELEASE_URL = "https://api.github.com/repos/%s/%s/releases/latest";
    private static final String USER_AGENT = "Updatepack/1.0.0 (NeoForge 1.21.1)";
    private static final String MRPACK_SUFFIX = ".mrpack";
    /** Entry read from the zip root. */
    private static final String INDEX_NAME = "modrinth.index.json";

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofMinutes(2);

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
        return CompletableFuture.supplyAsync(() -> {
            try {
                return fetchBlocking(owner, repo);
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
    private static PackIndex fetchBlocking(String owner, String repo) throws IOException, InterruptedException {
        String assetUrl = findLatestMrpackUrl(owner, repo);
        if (assetUrl == null) {
            LOGGER.warn("Latest release of {}/{} has no {} asset", owner, repo, MRPACK_SUFFIX);
            return null;
        }

        Path tempFile = Files.createTempFile("updatepack-", MRPACK_SUFFIX);
        boolean parsed = false;
        try {
            download(assetUrl, tempFile);
            PackIndex index = readIndex(tempFile);
            if (index == null) {
                return null;
            }
            parsed = true;
            LOGGER.info("Read pack index {} with {} client entr(ies)", index.versionId(), index.files().size());
            return index.withTempMrpack(tempFile);
        } finally {
            if (!parsed) {
                deleteQuietly(tempFile);
            }
        }
    }

    /** @return the download URL of the first {@code *.mrpack} asset, or {@code null}. */
    @Nullable
    private static String findLatestMrpackUrl(String owner, String repo) throws IOException, InterruptedException {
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
                return url;
            }
        }
        return null;
    }

    private static void download(String url, Path destination) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();
        HttpResponse<Path> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofFile(destination,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("HTTP " + response.statusCode() + " while downloading " + url);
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
        return new PackIndex(parsed.formatVersion(), parsed.versionId(), parsed.dependencies(),
                keepClientEntries(parsed.files()), null);
    }

    /**
     * Keeps every entry that can be installed on a client, whatever folder it lives in.
     *
     * <p>Server-only entries ({@code env.client == "unsupported"}) are dropped, as are entries whose
     * path could escape the game directory or that lack the hash/URL needed to verify and fetch
     * them.</p>
     */
    private static List<PackFile> keepClientEntries(List<PackFile> files) {
        List<PackFile> kept = new ArrayList<>();
        for (PackFile file : files) {
            if (file == null || file.path() == null || file.path().isBlank()) {
                continue;
            }
            String safePath = file.path().replace('\\', '/');
            if (safePath.startsWith("/") || safePath.contains("..")) {
                LOGGER.warn("Ignoring pack entry with a suspicious path: {}", file.path());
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
        return kept;
    }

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

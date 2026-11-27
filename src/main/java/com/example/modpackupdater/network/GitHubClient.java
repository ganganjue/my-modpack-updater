package com.example.modpackupdater.network;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;

/**
 * Read-only GitHub Release access.
 *
 * <p>Two requests are needed: the latest release metadata (to locate the {@code manifest.json}
 * asset) and then the asset itself. Everything is asynchronous, and every failure is turned
 * into a {@code null} result so callers never have to handle exceptional futures.</p>
 *
 * <p>No file system access happens here.</p>
 */
public final class GitHubClient {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final String LATEST_RELEASE_URL = "https://api.github.com/repos/%s/%s/releases/latest";
    private static final String MANIFEST_ASSET_NAME = "manifest.json";
    private static final String USER_AGENT = "ModpackUpdater/1.0.0 (NeoForge 1.21.1)";

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    private static final Gson GSON = new Gson();

    /** Single shared client: creating one per request would leak connection pools. */
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            // Release assets redirect to objects.githubusercontent.com; without this the client
            // would hand us a bodyless 302.
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private GitHubClient() {}

    /**
     * Resolves {@code manifest.json} from the latest release of {@code owner/repo}.
     *
     * @return a future that completes with the parsed manifest, or with {@code null} when the
     *         release, the asset or the network is unavailable. Never completes exceptionally.
     */
    public static CompletableFuture<Manifest> fetchLatestManifest(String owner, String repo) {
        String releaseUrl = String.format(LATEST_RELEASE_URL, owner, repo);
        return getAsync(releaseUrl)
                .thenCompose(GitHubClient::findManifestAssetUrl)
                .thenCompose(url -> url == null ? CompletableFuture.completedFuture(null) : getAsync(url))
                .thenApply(GitHubClient::parseManifest)
                .exceptionally(throwable -> {
                    LOGGER.warn("Failed to fetch modpack manifest from {}/{}", owner, repo, throwable);
                    return null;
                });
    }

    private static CompletableFuture<String> getAsync(String url) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .GET()
                .build();

        return HTTP_CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(response -> {
                    int status = response.statusCode();
                    if (status < 200 || status >= 300) {
                        throw new CompletionException(new IOException("HTTP " + status + " for " + url));
                    }
                    return response.body();
                });
    }

    /**
     * Reads the release JSON and returns the download URL of the {@code manifest.json} asset.
     * Completes with {@code null} when the asset is missing or has no download URL.
     */
    private static CompletableFuture<String> findManifestAssetUrl(String releaseJson) {
        try {
            JsonElement rootElement = JsonParser.parseString(releaseJson);
            if (!rootElement.isJsonObject()) {
                LOGGER.warn("Unexpected GitHub release payload (not an object)");
                return CompletableFuture.completedFuture(null);
            }

            JsonElement assetsElement = rootElement.getAsJsonObject().get("assets");
            if (assetsElement == null || !assetsElement.isJsonArray()) {
                LOGGER.warn("GitHub release has no assets array");
                return CompletableFuture.completedFuture(null);
            }

            JsonArray assets = assetsElement.getAsJsonArray();
            for (JsonElement assetElement : assets) {
                if (!assetElement.isJsonObject()) {
                    continue;
                }
                JsonObject asset = assetElement.getAsJsonObject();
                JsonElement name = asset.get("name");
                if (name == null || name.isJsonNull() || !MANIFEST_ASSET_NAME.equals(name.getAsString())) {
                    continue;
                }

                JsonElement downloadUrl = asset.get("browser_download_url");
                if (downloadUrl == null || downloadUrl.isJsonNull()) {
                    LOGGER.warn("Asset {} has no browser_download_url", MANIFEST_ASSET_NAME);
                    return CompletableFuture.completedFuture(null);
                }
                String url = downloadUrl.getAsString();
                if (url == null || url.isBlank()) {
                    LOGGER.warn("Asset {} has an empty browser_download_url", MANIFEST_ASSET_NAME);
                    return CompletableFuture.completedFuture(null);
                }
                return CompletableFuture.completedFuture(url);
            }

            LOGGER.warn("Latest release does not contain a {} asset", MANIFEST_ASSET_NAME);
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException e) {
            LOGGER.warn("Malformed GitHub release payload", e);
            return CompletableFuture.completedFuture(null);
        }
    }

    @Nullable
    private static Manifest parseManifest(@Nullable String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            Manifest manifest = GSON.fromJson(body, Manifest.class);
            if (manifest == null) {
                LOGGER.warn("manifest.json is empty");
                return null;
            }

            List<ManifestMod> usable = manifest.mods().stream().filter(GitHubClient::isUsable).toList();
            if (usable.size() != manifest.mods().size()) {
                LOGGER.warn("Ignored {} incomplete entries in manifest.json", manifest.mods().size() - usable.size());
            }
            return new Manifest(manifest.modpackVersion(), usable);
        } catch (RuntimeException e) {
            LOGGER.warn("Malformed manifest.json", e);
            return null;
        }
    }

    private static boolean isUsable(@Nullable ManifestMod mod) {
        return mod != null
                && !isBlank(mod.fileName())
                && !isBlank(mod.remoteVersion())
                && !isBlank(mod.downloadUrl());
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.isBlank();
    }
}

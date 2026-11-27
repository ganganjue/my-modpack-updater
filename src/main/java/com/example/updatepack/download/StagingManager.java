package com.example.updatepack.download;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

import org.slf4j.Logger;

import com.example.updatepack.network.GitHubMirror;
import com.example.updatepack.network.ManifestMod;
import com.example.updatepack.util.LocalModsScanner;
import com.mojang.logging.LogUtils;

import net.neoforged.fml.loading.FMLPaths;

/**
 * Downloads release assets into a staging folder next to the game directory.
 *
 * <p>Nothing is written into {@code mods/} here: the staged jar and the update plan are applied by
 * the early service on the next launch. All methods are blocking and are meant to run on a worker
 * thread.</p>
 */
public final class StagingManager {
    private static final Logger LOGGER = LogUtils.getLogger();

    public static final String STAGING_DIR_NAME = "modpack-update-staging";
    public static final String BACKUP_DIR_NAME = "modpack-update-backup";
    private static final String TEMP_SUFFIX = ".tmp";

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    /** Generous: a single jar can be several megabytes on a slow line. */
    private static final Duration DOWNLOAD_TIMEOUT = Duration.ofMinutes(2);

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
     * Downloads {@code mod} into the staging directory and verifies its SHA-256.
     *
     * @return the staged jar (inside {@link #getStagingDir()})
     * @throws IOException on a failed transfer, a missing/blank hash, a hash mismatch, or an
     *                     unusable file name. The temporary file is always removed on failure.
     */
    public Path downloadToStaging(ManifestMod mod) throws IOException {
        return this.downloadToStaging(mod, GitHubMirror.DIRECT);
    }

    /**
     * Downloads through {@code mirror} instead of hitting github.com directly.
     *
     * <p>The mirror only changes where the bytes come from; the SHA-256 check below still runs, so a
     * mirror that serves tampered content fails the update instead of installing it.</p>
     */
    public Path downloadToStaging(ManifestMod mod, GitHubMirror mirror) throws IOException {
        String fileName = requireSafeFileName(mod.fileName());
        String expectedHash = mod.sha256();
        if (expectedHash == null || expectedHash.isBlank()) {
            throw new IOException("Manifest entry for " + fileName + " has no sha256; refusing to stage an unverified jar");
        }
        String url = mod.downloadUrl();
        if (url == null || url.isBlank()) {
            throw new IOException("Manifest entry for " + fileName + " has no download url");
        }
        url = mirror.apply(url);

        Path staging = this.getStagingDir();
        Files.createDirectories(staging);
        Path target = staging.resolve(fileName);
        Path temp = staging.resolve(fileName + TEMP_SUFFIX);

        boolean staged = false;
        try {
            download(url, temp);

            String actualHash = sha256(temp);
            if (!actualHash.equalsIgnoreCase(expectedHash.trim())) {
                throw new IOException("SHA-256 mismatch for " + fileName
                        + ": expected " + expectedHash + " but got " + actualHash);
            }

            if (!LocalModsScanner.isModJar(temp)) {
                // Service jars and other non-mod files must never be staged: the updater only
                // manages mods, and replacing a service jar with itself can never be applied.
                throw new IOException("Downloaded jar is not a mod (no META-INF/neoforge.mods.toml): " + fileName);
            }

            moveIntoPlace(temp, target);
            staged = true;
            LOGGER.info("Staged {} ({} bytes)", fileName, Files.size(target));
            return target;
        } finally {
            if (!staged) {
                deleteQuietly(temp);
            }
        }
    }

    private static void download(String url, Path destination) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(DOWNLOAD_TIMEOUT)
                .header("User-Agent", "Updatepack/1.0.0 (NeoForge 1.21.1)")
                .GET()
                .build();

        HttpResponse<Path> response;
        try {
            response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofFile(destination,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while downloading " + url, e);
        }

        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw new IOException("HTTP " + status + " while downloading " + url);
        }
    }

    /**
     * Streams the file through SHA-256; never loads the whole jar into memory.
     *
     * @return lower case hex digest
     */
    public static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the JVM spec but is missing", e);
        }

        try (InputStream in = Files.newInputStream(file);
             DigestInputStream digesting = new DigestInputStream(in, digest)) {
            byte[] buffer = new byte[8 * 1024];
            while (digesting.read(buffer) != -1) {
                // digest is updated as a side effect of reading
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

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
     * Rejects path tricks in a manifest supplied file name: only a bare file name is allowed, so
     * nothing can be written outside the staging directory.
     */
    private static String requireSafeFileName(String fileName) throws IOException {
        if (fileName == null || fileName.isBlank()) {
            throw new IOException("Manifest entry has an empty file name");
        }
        if (fileName.indexOf('/') >= 0 || fileName.indexOf('\\') >= 0
                || fileName.equals(".") || fileName.equals("..")) {
            throw new IOException("Refusing unsafe file name in manifest: " + fileName);
        }
        return fileName;
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOGGER.warn("Could not delete temporary file {}", path, e);
        }
    }
}

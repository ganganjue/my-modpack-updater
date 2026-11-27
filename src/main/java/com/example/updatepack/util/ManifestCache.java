package com.example.updatepack.util;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.example.updatepack.network.Manifest;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;

import net.neoforged.fml.loading.FMLPaths;

/**
 * Stores the last successfully fetched manifest so the screen can show something instantly and keep
 * working while offline.
 *
 * <p>The cache is bound to one repository: changing owner or repo invalidates it, so a stale entry
 * from a previous configuration can never be shown.</p>
 */
public final class ManifestCache {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "updatepack-manifest-cache.json";
    private static final String TEMP_NAME = FILE_NAME + ".tmp";

    /**
     * @param owner     repository owner the data belongs to
     * @param repo      repository name the data belongs to
     * @param fetchedAt epoch millis of the successful fetch
     * @param manifest  the manifest as it was received
     */
    public record Snapshot(String owner, String repo, long fetchedAt, Manifest manifest) {
    }

    public Path getPath() {
        return FMLPaths.GAMEDIR.get().resolve(FILE_NAME);
    }

    /** @return the cached snapshot, or {@code null} when it is missing, corrupt or for another repo. */
    @Nullable
    public Snapshot load(String owner, String repo) {
        Path path = this.getPath();
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            Snapshot snapshot = GSON.fromJson(reader, Snapshot.class);
            if (snapshot == null || snapshot.manifest() == null) {
                return null;
            }
            if (!owner.equals(snapshot.owner()) || !repo.equals(snapshot.repo())) {
                return null;
            }
            return snapshot;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not read the manifest cache {}; ignoring it", path, e);
            return null;
        }
    }

    /** Writes the cache atomically; failures are logged and otherwise ignored. */
    public void save(String owner, String repo, Manifest manifest) {
        Path path = this.getPath();
        Path temp = path.resolveSibling(TEMP_NAME);
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(temp, GSON.toJson(new Snapshot(owner, repo, System.currentTimeMillis(), manifest)),
                    StandardCharsets.UTF_8);
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LOGGER.warn("Could not write the manifest cache {}", path, e);
        }
    }

    /** @return how long ago the snapshot was taken, never negative. */
    public static long ageMillis(Snapshot snapshot) {
        return Math.max(0L, System.currentTimeMillis() - snapshot.fetchedAt());
    }
}

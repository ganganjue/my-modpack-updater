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

import com.example.updatepack.network.PackIndex;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;

import net.neoforged.fml.loading.FMLPaths;

/**
 * Stores the last successfully parsed pack index, so the screen can show something before the
 * {@code .mrpack} finishes downloading and keeps working while offline.
 *
 * <p>The cache is bound to one repository: changing owner or repo invalidates it.</p>
 */
public final class PackIndexCache {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "updatepack-pack-cache.json";
    private static final String TEMP_NAME = FILE_NAME + ".tmp";

    public record Snapshot(String owner, String repo, long fetchedAt, PackIndex index) {
    }

    public Path getPath() {
        return FMLPaths.GAMEDIR.get().resolve(FILE_NAME);
    }

    /** @return the cached snapshot, or {@code null} when missing, corrupt, or for another repository. */
    @Nullable
    public Snapshot load(String owner, String repo) {
        Path path = this.getPath();
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            Snapshot snapshot = GSON.fromJson(reader, Snapshot.class);
            if (snapshot == null || snapshot.index() == null) {
                return null;
            }
            if (!owner.equals(snapshot.owner()) || !repo.equals(snapshot.repo())) {
                return null;
            }
            return snapshot;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not read the pack cache {}; ignoring it", path, e);
            return null;
        }
    }

    /** Writes the cache atomically; failures are logged and otherwise ignored. */
    public void save(String owner, String repo, PackIndex index) {
        Path path = this.getPath();
        Path temp = path.resolveSibling(TEMP_NAME);
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Snapshot snapshot = new Snapshot(owner, repo, System.currentTimeMillis(), index.withoutTemp());
            Files.writeString(temp, GSON.toJson(snapshot), StandardCharsets.UTF_8);
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LOGGER.warn("Could not write the pack cache {}", path, e);
        }
    }
}

package com.example.updatepack.util;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;

import net.neoforged.fml.loading.FMLPaths;

/**
 * Mods and files the player does not want the updater to touch.
 *
 * <p>Stored at {@code <gamedir>/updatepack-blacklist.json}, next to the pack cache rather than in
 * {@code config/}: the pack itself can ship files below {@code config/}, and those would overwrite
 * the list.</p>
 *
 * <p>Entries are matched by pack path ({@code mods/xxx.jar}, {@code config/foo.toml}). The index
 * carries no mod id, so a pack that renames its jars also loses the match — documented, not
 * worked around.</p>
 */
public final class BlacklistStore {
    private static final Logger LOGGER = LogUtils.getLogger();

    public static final String FILE_NAME = "updatepack-blacklist.json";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path file;

    public BlacklistStore() {
        this(FMLPaths.GAMEDIR.get().resolve(FILE_NAME));
    }

    /** Test seam: point the store at any file. */
    public BlacklistStore(Path file) {
        this.file = file;
    }

    public Path getPath() {
        return this.file;
    }

    /** @return every ignored path; an empty set when the file is missing or unreadable. */
    public Set<String> paths() {
        Set<String> paths = new LinkedHashSet<>();
        for (Entry entry : this.read()) {
            paths.add(entry.path());
        }
        return paths;
    }

    public boolean contains(String path) {
        for (Entry entry : this.read()) {
            if (entry.path().equals(path)) {
                return true;
            }
        }
        return false;
    }

    /** Adds {@code path} (or refreshes its timestamp when it is already listed). */
    public synchronized void add(String path, @Nullable String fileName) throws IOException {
        List<Entry> entries = new ArrayList<>(this.read());
        entries.removeIf(entry -> entry.path().equals(path));
        entries.add(new Entry(path, fileName, System.currentTimeMillis()));
        this.write(entries);
    }

    /** Removes {@code path}; a no-op when it is not listed. */
    public synchronized void remove(String path) throws IOException {
        List<Entry> entries = new ArrayList<>(this.read());
        if (!entries.removeIf(entry -> entry.path().equals(path))) {
            return;
        }
        this.write(entries);
    }

    private List<Entry> read() {
        if (!Files.isRegularFile(this.file)) {
            return List.of();
        }
        try (Reader reader = Files.newBufferedReader(this.file, StandardCharsets.UTF_8)) {
            Document document = GSON.fromJson(reader, Document.class);
            if (document == null || document.entries() == null) {
                return List.of();
            }
            List<Entry> entries = new ArrayList<>();
            for (Entry entry : document.entries()) {
                if (entry != null && entry.path() != null && !entry.path().isBlank()) {
                    entries.add(entry);
                }
            }
            return entries;
        } catch (IOException | RuntimeException e) {
            // A broken list must not break the update screen: behave as "nothing ignored".
            LOGGER.warn("Could not read {}; treating it as empty", this.file, e);
            return List.of();
        }
    }

    private void write(List<Entry> entries) throws IOException {
        Path parent = this.file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = this.file.resolveSibling(this.file.getFileName() + ".tmp");
        Files.writeString(temp, GSON.toJson(new Document(entries)), StandardCharsets.UTF_8);
        try {
            Files.move(temp, this.file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, this.file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** On-disk shape of one entry; {@code addedAt} is informational only. */
    public record Entry(String path, @Nullable String fileName, long addedAt) {}

    private record Document(@Nullable List<Entry> entries) {}
}

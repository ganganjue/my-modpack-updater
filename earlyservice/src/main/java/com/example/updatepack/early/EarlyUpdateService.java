package com.example.updatepack.early;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import cpw.mods.modlauncher.api.IEnvironment;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;

/**
 * Applies the pending update plan before FML scans the {@code mods} folder.
 *
 * <p>This class lives in its own jar next to the mod and is discovered by
 * {@code ModDirTransformerDiscoverer}: FML loads every jar in {@code mods/} that declares one of the
 * {@code TransformerDiscovererConstants.SERVICES} providers into its service layer, which happens at
 * launch stage 0, long before mod discovery. The provider is registered through
 * {@code META-INF/services/net.neoforged.neoforgespi.locating.IModFileCandidateLocator}.</p>
 *
 * <p>It is intentionally <b>not</b> a mod: no {@code @Mod}, no {@code neoforge.mods.toml}. Anything
 * that goes wrong is logged and swallowed - a broken update must never block the game from
 * starting.</p>
 */
public final class EarlyUpdateService implements IModFileCandidateLocator {
    private static final Logger LOGGER = LoggerFactory.getLogger("Updatepack/EarlyService");
    /** Prefix kept on every message so users can grep their log for this mod. */
    private static final String TAG = "[updatepack]";

    private static final String PLAN_FILE = "update-plan.json";
    private static final String MODS_DIR = "mods";
    private static final String STAGING_DIR = "modpack-update-staging";
    private static final String BACKUP_DIR = "modpack-update-backup";

    /**
     * Runs after system locators (priority 1000, explicit paths) but before the default mods folder
     * locator (priority 0), so the replaced jars are picked up in this very launch.
     */
    private static final int PRIORITY = 500;

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public void findCandidates(ILaunchContext context, IDiscoveryPipeline pipeline) {
        try {
            applyPendingUpdate(resolveGameDirectory(context));
        } catch (Throwable t) {
            // Never let an update problem take the game down: log and continue with the old jars.
            LOGGER.error("{} early service failed; starting without applying updates", TAG, t);
        }
    }

    private static Path resolveGameDirectory(ILaunchContext context) {
        try {
            var fromLaunchContext = context.environment().getProperty(IEnvironment.Keys.GAMEDIR.get());
            if (fromLaunchContext != null && fromLaunchContext.isPresent()) {
                return fromLaunchContext.get();
            }
        } catch (Throwable t) {
            LOGGER.warn("{} could not read the game directory from the launch context", TAG, t);
        }
        return Path.of(System.getProperty("user.dir", "."));
    }

    /** Applies and consumes {@code update-plan.json}, if present. Never throws. */
    static void applyPendingUpdate(Path gameDir) {
        Path planFile = gameDir.resolve(PLAN_FILE);
        if (!Files.isRegularFile(planFile)) {
            // One line per launch: the only way for a player to confirm the SPI jar is installed
            // and running, since a silent early service looks exactly like a missing one.
            LOGGER.info("{} early service active in {}, no pending update plan", TAG, gameDir);
            return;
        }

        List<Entry> entries = readPlan(planFile);
        if (entries == null) {
            // Corrupt or unreadable plan: leave it alone and let the game start normally.
            LOGGER.warn("{} ignoring unreadable update plan {}", TAG, planFile);
            return;
        }
        if (entries.isEmpty()) {
            deleteQuietly(planFile);
            return;
        }

        Path stagingDir = gameDir.resolve(STAGING_DIR);
        Path backupDir = gameDir.resolve(BACKUP_DIR);

        boolean allApplied = true;
        for (Entry entry : entries) {
            allApplied &= applyEntry(entry, gameDir, stagingDir, backupDir);
        }

        // Leave no empty folder behind once everything has been moved out of it.
        deleteIfEmpty(stagingDir);

        if (allApplied) {
            deleteQuietly(planFile);
            LOGGER.info("{} applied {} mod update(s) from {}", TAG, entries.size(), PLAN_FILE);
        } else {
            LOGGER.warn("{} some updates could not be applied; keeping {} for the next launch", TAG, planFile);
        }
    }

    /** @return {@code true} when the entry no longer needs to be retried. Never throws. */
    private static boolean applyEntry(Entry entry, Path gameDir, Path stagingDir, Path backupDir) {
        try {
            if (!isSafeFileName(entry.oldFile()) || !isSafeFileName(entry.newFile())) {
                LOGGER.error("{} refusing plan entry with an unsafe file name: {}", TAG, entry);
                return true; // drop it, retrying will not help
            }

            String relativePath = entry.path() != null ? entry.path() : MODS_DIR + "/" + entry.oldFile();
            Path target = gameDir.resolve(relativePath).normalize();
            if (!isSafeRelativePath(relativePath) || !target.startsWith(gameDir)) {
                LOGGER.error("{} refusing plan entry outside the game directory: {}", TAG, entry);
                return true;
            }

            Path stagedJar = stagingDir.resolve(entry.newFile());
            Path backupJar = backupDir.resolve(entry.oldFile());

            if (!Files.isRegularFile(stagedJar)) {
                LOGGER.warn("{} staged jar {} is missing; skipping {}", TAG, stagedJar, entry);
                return false; // keep the entry so a later download can still apply it
            }

            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.createDirectories(backupDir);

            if (Files.isRegularFile(target)) {
                Files.move(target, backupJar, StandardCopyOption.REPLACE_EXISTING);
                LOGGER.debug("{} backed up {} to {}", TAG, entry.oldFile(), backupJar);
            }

            Files.move(stagedJar, target, StandardCopyOption.REPLACE_EXISTING);
            LOGGER.info("{} replaced {} with staged {}", TAG, relativePath, entry.newFile());
            return true;
        } catch (Exception e) {
            LOGGER.error("{} apply update failed for {}", TAG, entry, e);
            return false;
        }
    }

    /** A pack relative path must stay inside the game directory. */
    private static boolean isSafeRelativePath(String path) {
        if (path.isBlank() || path.startsWith("/") || path.startsWith("\\")) {
            return false;
        }
        String normalised = path.replace('\\', '/');
        return !normalised.contains("../") && !normalised.endsWith("/..") && !normalised.equals("..");
    }

    /** @return the entries, an empty list for a plan without entries, or {@code null} if unparsable. */
    private static List<Entry> readPlan(Path planFile) {
        try {
            String json = Files.readString(planFile, StandardCharsets.UTF_8);
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonObject()) {
                return null;
            }

            JsonElement entriesElement = root.getAsJsonObject().get("entries");
            if (entriesElement == null || !entriesElement.isJsonArray()) {
                return List.of();
            }

            List<Entry> entries = new ArrayList<>();
            for (JsonElement element : entriesElement.getAsJsonArray()) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject object = element.getAsJsonObject();
                String oldFile = stringField(object, "oldFile");
                String newFile = stringField(object, "newFile");
                if (oldFile == null || newFile == null) {
                    LOGGER.warn("{} skipping malformed plan entry: {}", TAG, object);
                    continue;
                }
                entries.add(new Entry(oldFile, newFile, stringField(object, "path")));
            }
            return entries;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("{} could not read update plan {}", TAG, planFile, e);
            return null;
        }
    }

    private static String stringField(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return null;
        }
        String value = element.getAsString();
        return value == null || value.isBlank() ? null : value;
    }

    /** Only bare file names are allowed, so a plan can never move files outside of the game dir. */
    private static boolean isSafeFileName(String fileName) {
        return !fileName.isEmpty()
                && fileName.indexOf('/') < 0
                && fileName.indexOf('\\') < 0
                && !fileName.equals(".")
                && !fileName.equals("..");
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOGGER.warn("{} could not delete {}", TAG, path, e);
        }
    }

    /** Removes {@code dir} when it exists and holds no entries; an in-use folder is left alone. */
    private static void deleteIfEmpty(Path dir) {
        try {
            if (!Files.isDirectory(dir)) {
                return;
            }
            try (var entries = Files.list(dir)) {
                if (entries.findAny().isPresent()) {
                    LOGGER.debug("{} staging folder {} still has content, keeping it", TAG, dir);
                    return;
                }
            }
            Files.delete(dir);
            LOGGER.info("{} removed empty staging folder {}", TAG, dir);
        } catch (IOException e) {
            LOGGER.warn("{} could not remove the staging folder {}", TAG, dir, e);
        }
    }

    private record Entry(String oldFile, String newFile, String path) {
        @Override
        public String toString() {
            return this.oldFile + " -> " + this.newFile;
        }
    }
}

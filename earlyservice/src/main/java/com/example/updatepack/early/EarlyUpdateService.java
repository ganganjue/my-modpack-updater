package com.example.updatepack.early;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipFile;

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
 * <p>Besides mods it also applies resource packs, shaders and config files: every entry carries the
 * path it targets, so the service never has to guess. Config entries are backed up by copying, the
 * rest by moving. Entries with {@code action: DELETE} remove their file instead of installing one,
 * again by moving it into the backup folder.</p>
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
    /** Used only as the fallback target of legacy plans that carry no {@code path}. */
    private static final String MODS_DIR = "mods";
    private static final String STAGING_DIR = "modpack-update-staging";
    private static final String BACKUP_DIR = "modpack-update-backup";
    /** Plan action that removes the local file instead of installing a staged one. */
    private static final String ACTION_DELETE = "DELETE";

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

        UpdatePlan plan = readPlan(planFile);
        if (plan == null) {
            // Corrupt or unreadable plan: leave it alone and let the game start normally.
            LOGGER.warn("{} ignoring unreadable update plan {}", TAG, planFile);
            return;
        }
        if (plan.entries().isEmpty()) {
            // A plan that only carried the archive path still has to release that archive.
            deleteTempPack(plan.tempMrpackPath());
            deleteQuietly(planFile);
            return;
        }
        List<Entry> entries = plan.entries();

        Path stagingDir = gameDir.resolve(STAGING_DIR);
        Path backupDir = gameDir.resolve(BACKUP_DIR);

        int applied = 0;
        int dropped = 0;
        int deferred = 0;
        for (Entry entry : entries) {
            switch (applyEntry(entry, gameDir, stagingDir, backupDir)) {
                case APPLIED -> applied++;
                case DROPPED -> dropped++;
                case DEFERRED -> deferred++;
            }
        }
        if (dropped > 0) {
            // Those entries can never be applied: the plan only records files already staged.
            LOGGER.warn("{} dropped {} plan entr(ies) whose staged file was missing", TAG, dropped);
        }
        boolean allApplied = deferred == 0;

        // Leave no empty folders behind once everything has been moved out of them. Staging now
        // mirrors the pack layout, so a single empty check on the root would almost never fire.
        deleteEmptyDirectories(stagingDir);

        if (allApplied) {
            // The archive is only released once every entry that may need it has been applied.
            deleteTempPack(plan.tempMrpackPath());
            deleteQuietly(planFile);
            LOGGER.info("{} applied {} of {} update(s) from {}", TAG, applied, entries.size(), PLAN_FILE);
        } else {
            LOGGER.warn("{} some updates could not be applied; keeping {} for the next launch", TAG, planFile);
        }
    }

    /**
     * Applies one plan entry.
     *
     * <p>Two strategies, chosen by {@code backupBeforeReplace}:</p>
     * <ul>
     *   <li><b>configs</b> - the local file is <em>copied</em> into the backup folder and stays in
     *       place until the staged file replaced it successfully. A player's own settings are never
     *       lost, even if the move to the target fails halfway.</li>
     *   <li><b>everything else</b> - the local file is <em>moved</em> into the backup folder, which
     *       also frees the file handle on Windows before the new one lands.</li>
     * </ul>
     *
     * @return what happened to the entry; never throws
     */
    private static ApplyResult applyEntry(Entry entry, Path gameDir, Path stagingDir, Path backupDir) {
        try {
            if (!isSafeFileName(entry.oldFile()) || !isSafeFileName(entry.newFile())) {
                LOGGER.error("{} refusing plan entry with an unsafe file name: {}", TAG, entry);
                return ApplyResult.DROPPED; // retrying will not help
            }

            String relativePath = entry.path() != null ? entry.path() : MODS_DIR + "/" + entry.oldFile();
            Path target = gameDir.resolve(relativePath).normalize();
            if (!isSafeRelativePath(relativePath) || !target.startsWith(gameDir) || target.equals(gameDir)) {
                LOGGER.error("{} refusing plan entry outside the game directory: {}", TAG, entry);
                return ApplyResult.DROPPED;
            }

            Path backup = backupDir.resolve(relativePath).normalize();
            if (!backup.startsWith(backupDir)) {
                LOGGER.error("{} refusing backup path outside the backup directory: {}", TAG, entry);
                return ApplyResult.DROPPED;
            }

            if (ACTION_DELETE.equalsIgnoreCase(entry.action())) {
                // Requested from the update screen: move the file into the backup folder so it stays
                // recoverable. Nothing is staged for this entry.
                if (!Files.isRegularFile(target)) {
                    LOGGER.info("{} nothing to delete at {}", TAG, relativePath);
                    return ApplyResult.APPLIED;
                }
                Files.createDirectories(backup.getParent());
                Files.move(target, backup, StandardCopyOption.REPLACE_EXISTING);
                LOGGER.info("{} removed {} (kept as {})", TAG, relativePath, backup.getFileName());
                return ApplyResult.APPLIED;
            }

            // Staged files keep the pack layout; plans written before that change kept them flat,
            // so the bare file name is still accepted as a fallback.
            Path staged = stagingDir.resolve(relativePath).normalize();
            if (!Files.isRegularFile(staged)) {
                Path flat = stagingDir.resolve(entry.newFile()).normalize();
                if (Files.isRegularFile(flat) && flat.startsWith(stagingDir)) {
                    staged = flat;
                }
            }
            if (!staged.startsWith(stagingDir) || !Files.isRegularFile(staged)) {
                // A plan entry is only written after its file was staged, so a missing file means
                // the entry can never be applied. Keeping it made the plan (and one warning per
                // entry, every launch) permanent, which is what a stale plan used to look like.
                LOGGER.debug("{} dropping {} because its staged file {} is gone", TAG, relativePath, staged);
                return ApplyResult.DROPPED;
            }

            Files.createDirectories(backup.getParent());
            Files.createDirectories(target.getParent());

            if (entry.backupBeforeReplace()) {
                if (Files.isRegularFile(target)) {
                    Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
                    LOGGER.debug("{} copied {} to {} before replacing it", TAG, relativePath, backup);
                }
            } else if (Files.isRegularFile(target)) {
                Files.move(target, backup, StandardCopyOption.REPLACE_EXISTING);
                LOGGER.debug("{} moved {} to {}", TAG, relativePath, backup);
            }

            Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING);
            LOGGER.info("{} applied {} ({}) from staged {}", TAG, relativePath,
                    entry.kind() == null ? "UNKNOWN" : entry.kind(), entry.newFile());
            warnIfServiceProvider(relativePath, target);
            return ApplyResult.APPLIED;
        } catch (Exception e) {
            LOGGER.error("{} apply update failed for {}", TAG, entry, e);
            return ApplyResult.DEFERRED;
        }
    }

    /** What {@link #applyEntry} did, which decides whether the plan has to be kept. */
    private enum ApplyResult {
        /** The file was put in place; the entry is done. */
        APPLIED,
        /** The entry can never succeed (unsafe path, staged file gone); drop it. */
        DROPPED,
        /** A transient I/O problem; keep the entry for the next launch. */
        DEFERRED
    }

    /**
     * Warns when a freshly installed jar declares a FancyModLoader startup service.
     *
     * <p>FML decides which jars go into its SERVICE layer during stage 0, which happens before this
     * service runs. A jar installed here is therefore only seen as an ordinary jar this launch:
     * mods that ship themselves as a {@code LIBRARY} wrapper plus a nested real mod (Sodium 0.8.x,
     * and this mod's own early service jar) do not register until the next launch. One clear line
     * avoids a "pack is broken" bug report when the dependency check fails instead.</p>
     */
    private static void warnIfServiceProvider(String relativePath, Path jar) {
        if (!relativePath.endsWith(".jar")) {
            return;
        }
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.startsWith("META-INF/services/net.neoforged.neoforgespi.")) {
                    LOGGER.warn("{} {} provides a FancyModLoader startup service; it only takes effect "
                            + "from the next launch (restart once more if a dependency is reported missing)",
                            TAG, relativePath);
                    return;
                }
            }
        } catch (Exception e) {
            LOGGER.debug("{} could not inspect {} for startup services", TAG, relativePath, e);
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

    /**
     * @return the parsed plan, possibly without entries, or {@code null} when it is unparsable
     */
    private static UpdatePlan readPlan(Path planFile) {
        try {
            String json = Files.readString(planFile, StandardCharsets.UTF_8);
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonObject()) {
                return null;
            }

            String tempMrpackPath = stringField(root.getAsJsonObject(), "tempMrpackPath");
            JsonElement entriesElement = root.getAsJsonObject().get("entries");
            if (entriesElement == null || !entriesElement.isJsonArray()) {
                return new UpdatePlan(tempMrpackPath, List.of());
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
                entries.add(new Entry(oldFile, newFile, stringField(object, "path"),
                        stringField(object, "kind"), stringField(object, "source"),
                        booleanField(object, "backupBeforeReplace"), stringField(object, "action")));
            }
            return new UpdatePlan(tempMrpackPath, entries);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("{} could not read update plan {}", TAG, planFile, e);
            return null;
        }
    }

    /**
     * Deletes the pack archive recorded by the plan.
     *
     * <p>The value comes from a file a user could edit, so it is only honoured when it looks like
     * one of our own temp files (<code>updatepack-*.mrpack</code>) directly inside the JVM temp
     * directory. Anything else is ignored instead of deleting an arbitrary path.</p>
     */
    private static void deleteTempPack(String tempMrpackPath) {
        if (tempMrpackPath == null || tempMrpackPath.isBlank()) {
            return;
        }
        try {
            Path candidate = Path.of(tempMrpackPath).toAbsolutePath().normalize();
            Path parent = candidate.getParent();
            Path tempRoot = Path.of(System.getProperty("java.io.tmpdir", ".")).toAbsolutePath().normalize();
            String name = candidate.getFileName() == null ? "" : candidate.getFileName().toString();
            boolean looksLikeOurs = name.startsWith("updatepack-") && name.endsWith(".mrpack");
            if (!looksLikeOurs || parent == null || !parent.equals(tempRoot)) {
                LOGGER.warn("{} refusing to delete unexpected temporary pack {}", TAG, candidate);
                return;
            }
            if (Files.deleteIfExists(candidate)) {
                LOGGER.info("{} removed temporary pack {}", TAG, candidate);
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("{} could not delete temporary pack {}", TAG, tempMrpackPath, e);
        }
    }

    /** Missing or non-boolean values default to {@code false}, i.e. the move strategy. */
    private static boolean booleanField(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return false;
        }
        try {
            return element.getAsBoolean();
        } catch (RuntimeException e) {
            return false;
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

    /**
     * Deletes {@code root} and every empty subtree below it, deepest first.
     *
     * <p>A folder that still holds something is kept, so a partially applied plan never loses the
     * files it still needs.</p>
     */
    private static void deleteEmptyDirectories(Path root) {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            // Deepest first: deleting a child may make its parent empty in the same pass.
            for (Path dir : walk.filter(Files::isDirectory).sorted(java.util.Comparator.reverseOrder()).toList()) {
                try (var entries = Files.list(dir)) {
                    if (entries.findAny().isPresent()) {
                        continue;
                    }
                }
                Files.delete(dir);
                LOGGER.debug("{} removed empty staging folder {}", TAG, dir);
            }
        } catch (IOException e) {
            LOGGER.warn("{} could not clean up the staging folder {}", TAG, root, e);
        }
    }

    private record Entry(String oldFile, String newFile, String path, String kind, String source,
                         boolean backupBeforeReplace, String action) {
        @Override
        public String toString() {
            String relative = this.path != null ? this.path : MODS_DIR + "/" + this.oldFile;
            String action = this.action == null ? "REPLACE" : this.action;
            return relative + " <- " + this.newFile + " (" + (this.kind == null ? "?" : this.kind)
                    + "/" + (this.source == null ? "REMOTE" : this.source) + "/" + action + ")";
        }
    }

    /**
     * Content of {@code update-plan.json} as far as this service cares.
     *
     * @param tempMrpackPath archive to release after applying, or {@code null}
     * @param entries        replacements to apply
     */
    private record UpdatePlan(String tempMrpackPath, List<Entry> entries) {}
}

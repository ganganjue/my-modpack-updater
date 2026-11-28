package com.example.updatepack.plan;

import javax.annotation.Nullable;

/**
 * One pending file replacement, applied on the next launch.
 *
 * <p>Serialized into {@code update-plan.json}. Example:</p>
 *
 * <pre>{@code
 * {
 *   "path": "config/foo.toml",
 *   "oldFile": "foo.toml",
 *   "newFile": "foo.toml",
 *   "kind": "CONFIG",
 *   "backupBeforeReplace": true
 * }
 * }</pre>
 *
 * @param path                target path relative to the game directory, always forward slashed,
 *                            e.g. {@code mods/create.jar} or {@code resourcepacks/bar.zip}
 * @param oldFile             bare name of the file being replaced; also the name recorded in the log
 * @param newFile             bare name of the staged file
 * @param kind                {@code MOD} / {@code RESOURCE_PACK} / {@code SHADER} / {@code CONFIG};
 *                            the early service uses it only for logging, the strategy is driven by
 *                            {@link #backupBeforeReplace()}
 * @param backupBeforeReplace when {@code true} the local file is <em>copied</em> to the backup folder
 *                            and stays in place until the replacement succeeds; when {@code false}
 *                            it is moved away first
 */
public record PlanEntry(String path, String oldFile, String newFile, @Nullable String kind,
                        boolean backupBeforeReplace) {

    public PlanEntry {
        if (oldFile == null || oldFile.isBlank() || newFile == null || newFile.isBlank()) {
            throw new IllegalArgumentException("PlanEntry needs both file names");
        }
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("PlanEntry needs a target path");
        }
        path = normalize(path);
        if (kind != null && kind.isBlank()) {
            kind = null;
        }
    }

    /** Legacy shape, targeting {@code mods/<oldFile>} and moving the old file to the backup folder. */
    public PlanEntry(String oldFile, String newFile) {
        this("mods/" + oldFile, oldFile, newFile, "MOD", false);
    }

    /** Stage A shape: an explicit path, but always with the move strategy. */
    public PlanEntry(String oldFile, String newFile, @Nullable String path) {
        this(path == null || path.isBlank() ? "mods/" + oldFile : path, oldFile, newFile, "MOD", false);
    }

    private static String normalize(String path) {
        String slashed = path.replace('\\', '/');
        while (slashed.startsWith("./")) {
            slashed = slashed.substring(2);
        }
        return slashed;
    }
}

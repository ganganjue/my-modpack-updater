package com.example.updatepack.plan;

import javax.annotation.Nullable;

import com.example.updatepack.network.PackSource;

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
 *   "source": "OVERRIDE",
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
 * @param source              {@link PackSource#REMOTE} for downloaded files, {@link
 *                            PackSource#OVERRIDE} for files unzipped from the pack
 * @param backupBeforeReplace when {@code true} the local file is <em>copied</em> to the backup folder
 *                            and stays in place until the replacement succeeds; when {@code false}
 *                            it is moved away first
 */
public record PlanEntry(String path, String oldFile, String newFile, @Nullable String kind,
                        @Nullable PackSource source, boolean backupBeforeReplace) {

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
        source = source == null ? PackSource.REMOTE : source;
    }

    private static String normalize(String path) {
        String slashed = path.replace('\\', '/');
        while (slashed.startsWith("./")) {
            slashed = slashed.substring(2);
        }
        return slashed;
    }
}

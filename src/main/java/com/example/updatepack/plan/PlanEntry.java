package com.example.updatepack.plan;

import javax.annotation.Nullable;

/**
 * One pending file replacement, applied on the next launch.
 *
 * @param oldFile file to replace; also the backup name, so it must be a bare file name
 * @param newFile staged file inside the staging directory, bare file name
 * @param path    pack relative target, e.g. {@code mods/create.jar}; when {@code null} the early
 *                service falls back to {@code mods/<oldFile>}
 */
public record PlanEntry(String oldFile, String newFile, @Nullable String path) {
    public PlanEntry {
        if (oldFile == null || oldFile.isBlank() || newFile == null || newFile.isBlank()) {
            throw new IllegalArgumentException("PlanEntry needs both file names");
        }
        if (path != null && path.isBlank()) {
            path = null;
        }
    }

    /** Legacy shape, targeting {@code mods/<oldFile>}. */
    public PlanEntry(String oldFile, String newFile) {
        this(oldFile, newFile, null);
    }

    /** @return the path the new file should land at, relative to the game directory. */
    public String targetPath() {
        return this.path != null ? this.path : "mods/" + this.oldFile;
    }
}

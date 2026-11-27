package com.example.modpackupdater.plan;

/**
 * One pending replacement, applied on the next launch.
 *
 * @param oldFile jar to replace inside {@code mods/}, file name only
 * @param newFile staged jar inside the staging directory, file name only
 */
public record PlanEntry(String oldFile, String newFile) {
    public PlanEntry {
        if (oldFile == null || oldFile.isBlank() || newFile == null || newFile.isBlank()) {
            throw new IllegalArgumentException("PlanEntry needs both file names");
        }
    }
}

package com.example.updatepack.client.ui;

import java.util.List;

import javax.annotation.Nullable;

/**
 * One row of the update screen: a pack file and what the installer would do with it.
 *
 * <p>A {@code .mrpack} carries no per-mod version number, so the row is identified by the pack path
 * and compared by SHA-512 instead of by version strings.</p>
 *
 * @param path      pack relative path, e.g. {@code mods/create.jar}; unique per row
 * @param fileName  bare file name, derived from {@code path}
 * @param sha512    expected SHA-512 from the pack index, lower case hex
 * @param downloads candidate URLs, the first one is used
 * @param fileSize  expected size in bytes, 0 when the index has none
 * @param installed whether the local {@code mods/} folder already holds this file
 * @param status    current UI state
 * @param errorMsg  failure detail, only meaningful when {@code status == FAILED}; may be {@code null}
 */
public record ModUpdateItem(
        String path,
        String fileName,
        String sha512,
        @Nullable List<String> downloads,
        long fileSize,
        boolean installed,
        UpdateStatus status,
        @Nullable String errorMsg) {

    public ModUpdateItem {
        downloads = downloads == null ? List.of() : List.copyOf(downloads);
    }

    /** Same entry with another status, keeping the pack data untouched. */
    public ModUpdateItem withStatus(UpdateStatus newStatus, @Nullable String newErrorMsg) {
        return new ModUpdateItem(this.path, this.fileName, this.sha512, this.downloads,
                this.fileSize, this.installed, newStatus, newErrorMsg);
    }
}

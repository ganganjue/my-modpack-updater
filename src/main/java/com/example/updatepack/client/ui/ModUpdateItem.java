package com.example.updatepack.client.ui;

import java.util.List;

import javax.annotation.Nullable;

import com.example.updatepack.network.PackCategory;
import com.example.updatepack.network.PackSource;

/**
 * One row of the update screen: a pack file and what the installer would do with it.
 *
 * <p>A {@code .mrpack} carries no per-mod version number, so the row is identified by the pack path
 * and compared by SHA-512 instead of by version strings.</p>
 *
 * @param path      pack relative path, e.g. {@code mods/create.jar} or {@code config/foo.toml};
 *                  unique per row and also the path the early service writes to
 * @param fileName  bare file name, derived from {@code path}
 * @param category  tab this row belongs to, which also decides how it is installed
 * @param source    whether the bytes come from the internet or from the pack archive
 * @param sha512    expected SHA-512 from the pack index, lower case hex
 * @param downloads candidate URLs, the first one is used
 * @param fileSize  expected size in bytes, 0 when the index has none
 * @param installed whether the local game directory already holds this file
 * @param status    current UI state
 * @param errorMsg  failure detail, only meaningful when {@code status == FAILED}; may be {@code null}
 */
public record ModUpdateItem(
        String path,
        String fileName,
        PackCategory category,
        PackSource source,
        String sha512,
        @Nullable List<String> downloads,
        long fileSize,
        boolean installed,
        UpdateStatus status,
        @Nullable String errorMsg) {

    public ModUpdateItem {
        downloads = downloads == null ? List.of() : List.copyOf(downloads);
        source = source == null ? PackSource.REMOTE : source;
    }

    /** @return {@code true} when the file has to be unzipped from the pack instead of downloaded. */
    public boolean isOverride() {
        return this.source == PackSource.OVERRIDE;
    }

    /** Same entry with another status, keeping the pack data untouched. */
    public ModUpdateItem withStatus(UpdateStatus newStatus, @Nullable String newErrorMsg) {
        return new ModUpdateItem(this.path, this.fileName, this.category, this.source, this.sha512,
                this.downloads, this.fileSize, this.installed, newStatus, newErrorMsg);
    }
}

package com.example.modpackupdater.client.ui;

import javax.annotation.Nullable;

/**
 * One row of the update screen: the local mod jar and the version offered by the manifest.
 *
 * @param fileName      jar file name, matched against the local {@code mods/} directory
 * @param modId         mod id from the manifest, used for the version lookup; may be {@code null}
 * @param localVersion  version currently installed, or {@code unknown} when it could not be read
 * @param remoteVersion version advertised by the manifest
 * @param downloadUrl   release asset URL
 * @param sha256        expected hash of the downloaded jar (hex, lower case)
 * @param status        current UI state
 * @param errorMsg      failure detail, only meaningful when {@code status == FAILED}; may be {@code null}
 */
public record ModUpdateItem(
        String fileName,
        @Nullable String modId,
        String localVersion,
        String remoteVersion,
        String downloadUrl,
        String sha256,
        UpdateStatus status,
        @Nullable String errorMsg) {

    /** Same entry with another status, keeping the manifest data untouched. */
    public ModUpdateItem withStatus(UpdateStatus newStatus, @Nullable String newErrorMsg) {
        return new ModUpdateItem(this.fileName, this.modId, this.localVersion, this.remoteVersion,
                this.downloadUrl, this.sha256, newStatus, newErrorMsg);
    }
}

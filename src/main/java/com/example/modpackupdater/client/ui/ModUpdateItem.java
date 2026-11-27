package com.example.modpackupdater.client.ui;

/**
 * One row of the update screen: the local mod jar and the version offered by the manifest.
 *
 * @param fileName      jar file name, matched against the local {@code mods/} directory
 * @param localVersion  version currently installed
 * @param remoteVersion version advertised by the manifest
 * @param downloadUrl   release asset URL
 * @param sha256        expected hash of the downloaded jar (hex, lower case)
 * @param status        current UI state
 * @param errorMsg      failure detail, only meaningful when {@code status == FAILED}; may be {@code null}
 */
public record ModUpdateItem(
        String fileName,
        String localVersion,
        String remoteVersion,
        String downloadUrl,
        String sha256,
        UpdateStatus status,
        String errorMsg) {

    /** Same entry with another status, keeping the manifest data untouched. */
    public ModUpdateItem withStatus(UpdateStatus newStatus, String newErrorMsg) {
        return new ModUpdateItem(this.fileName, this.localVersion, this.remoteVersion,
                this.downloadUrl, this.sha256, newStatus, newErrorMsg);
    }
}

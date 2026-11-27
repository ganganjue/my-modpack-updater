package com.example.modpackupdater.network;

import javax.annotation.Nullable;

/**
 * One mod entry of {@link Manifest}.
 *
 * @param fileName      jar file name inside {@code mods/}
 * @param remoteVersion version advertised for that jar
 * @param downloadUrl   absolute release asset URL
 * @param sha256        expected SHA-256 of the jar, lower case hex
 * @param modId         mod id the jar registers, used to look up the installed version; optional,
 *                      older manifests only carry the file name
 */
public record ManifestMod(String fileName, String remoteVersion, String downloadUrl, String sha256,
                          @Nullable String modId) {
    public ManifestMod {
        if (modId != null && modId.isBlank()) {
            modId = null;
        }
    }
}

package com.example.updatepack.util;

import com.example.updatepack.network.Manifest;
import com.example.updatepack.network.ManifestMod;

/**
 * The single place that decides whether a manifest entry needs action, so the screen and the
 * start-up check can never disagree.
 */
public final class ManifestStatus {
    private ManifestStatus() {}

    /**
     * @return {@code true} when the installed version is older than the advertised one, or when the
     *         installed version is unknown (a missing version must never hide an update)
     */
    public static boolean needsUpdate(String localVersion, String remoteVersion) {
        return LocalModsScanner.UNKNOWN_VERSION.equals(localVersion)
                || !VersionUtil.isAtLeast(localVersion, remoteVersion);
    }

    /** @return how many entries of {@code manifest} need an update against the installed jars. */
    public static int countUpdates(Manifest manifest, LocalModsScanner.Index index) {
        int count = 0;
        for (ManifestMod mod : manifest.mods()) {
            String localVersion = index.versionOf(mod.modId(), mod.fileName());
            if (needsUpdate(localVersion, mod.remoteVersion())) {
                count++;
            }
        }
        return count;
    }
}

package com.example.updatepack.util;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.VersionInfo;

/**
 * Reads the NeoForge version this client was actually launched with.
 *
 * <p>Used to compare against {@code dependencies.neoforge} of a pack. The value comes from the
 * loader itself ({@link FMLLoader#versionInfo()}) instead of a build time constant, so a player who
 * updates NeoForge without reinstalling the mod gets the right answer.</p>
 */
public final class LoaderVersion {
    private static final Logger LOGGER = LogUtils.getLogger();

    private LoaderVersion() {}

    /** @return the running NeoForge version, or {@code null} when the loader cannot report it. */
    @Nullable
    public static String neoForge() {
        try {
            VersionInfo info = FMLLoader.versionInfo();
            if (info != null) {
                String version = info.neoForgeVersion();
                if (version != null && !version.isBlank()) {
                    return version.trim();
                }
            }
        } catch (Throwable t) {
            // A missing or changed loader API must never break the update screen.
            LOGGER.debug("Could not read the NeoForge version from the loader", t);
        }
        return null;
    }
}

package com.example.updatepack.util;

import net.neoforged.fml.ModList;

/**
 * The version this jar was built as, read from the mod container.
 *
 * <p>Reading it at runtime keeps the {@code User-Agent} of the network calls in step with
 * {@code gradle.properties} instead of drifting from a hard coded string.</p>
 */
public final class ModVersion {
    /** The mod id is fixed; a rename would have to touch this too. */
    private static final String MOD_ID = "updatepack";
    /** Used before the mod list exists, e.g. in a unit test harness. */
    private static final String UNKNOWN = "dev";

    private static volatile String cached;

    private ModVersion() {}

    /** @return the build version, e.g. {@code 1.0.1}, or {@code dev} when it cannot be read. */
    public static String current() {
        String version = cached;
        if (version != null) {
            return version;
        }
        version = UNKNOWN;
        try {
            version = ModList.get()
                    .getModContainerById(MOD_ID)
                    .map(container -> container.getModInfo().getVersion().toString())
                    .filter(text -> !text.isBlank())
                    .orElse(UNKNOWN);
        } catch (Throwable ignored) {
            // No mod list yet: the caller only uses this for a User-Agent header.
        }
        cached = version;
        return version;
    }

    /** @return {@code Updatepack/<version> (NeoForge 1.21.1)}, the User-Agent used by all requests. */
    public static String userAgent() {
        return "Updatepack/" + current() + " (NeoForge 1.21.1)";
    }
}

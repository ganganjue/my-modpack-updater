package com.example.updatepack.network;

/**
 * Where a {@link PackFile} belongs in the update screen, and how it has to be installed.
 *
 * <p>Mirrors the top level folders of a modpack; everything that is not one of the three known
 * prefixes falls into {@link #CONFIGS}, which also covers {@code config/} and {@code overrides/}
 * style entries.</p>
 *
 * <p>{@link #planKind()} is written into {@code update-plan.json} so the early service can pick the
 * right strategy without knowing about categories: mods, resource packs and shaders are moved into
 * the backup folder, while configs are copied first (the player's local file stays intact until the
 * new one is in place).</p>
 */
public enum PackCategory {
    MODS("mods/", "MOD"),
    RESOURCE_PACKS("resourcepacks/", "RESOURCE_PACK"),
    SHADERS("shaderpacks/", "SHADER"),
    CONFIGS("", "CONFIG");

    private final String prefix;
    private final String planKind;

    PackCategory(String prefix, String planKind) {
        this.prefix = prefix;
        this.planKind = planKind;
    }

    public String prefix() {
        return this.prefix;
    }

    /** @return the {@code kind} value used in the update plan and understood by the early service. */
    public String planKind() {
        return this.planKind;
    }

    /**
     * @return {@code true} when the current file must be copied to the backup folder instead of
     *         being moved, so the player keeps the original until the replacement succeeded
     */
    public boolean backupByCopy() {
        return this == CONFIGS;
    }

    /** @return the category a pack path belongs to; unknown prefixes fall back to {@link #CONFIGS}. */
    public static PackCategory of(String path) {
        if (path.startsWith(MODS.prefix)) {
            return MODS;
        }
        if (path.startsWith(RESOURCE_PACKS.prefix)) {
            return RESOURCE_PACKS;
        }
        if (path.startsWith(SHADERS.prefix)) {
            return SHADERS;
        }
        return CONFIGS;
    }
}

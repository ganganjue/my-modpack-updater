package com.example.updatepack.network;

/**
 * Where a {@link PackFile} belongs in the update screen.
 *
 * <p>Mirrors the top level folders of a modpack; everything that is not one of the three known
 * prefixes falls into {@link #CONFIGS}, which also covers {@code config/} and {@code overrides/}
 * style entries.</p>
 */
public enum PackCategory {
    MODS("mods/"),
    RESOURCE_PACKS("resourcepacks/"),
    SHADERS("shaderpacks/"),
    CONFIGS("");

    private final String prefix;

    PackCategory(String prefix) {
        this.prefix = prefix;
    }

    public String prefix() {
        return this.prefix;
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

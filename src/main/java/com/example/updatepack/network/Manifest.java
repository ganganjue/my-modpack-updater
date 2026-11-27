package com.example.modpackupdater.network;

import java.util.List;

/**
 * Content of {@code manifest.json}, published as a GitHub Release asset.
 *
 * @param modpackVersion human readable modpack version, informational only for now
 * @param mods           one entry per managed mod jar
 */
public record Manifest(String modpackVersion, List<ManifestMod> mods) {
    public Manifest {
        // Gson may hand us null here when the field is missing; never expose a null list.
        mods = mods == null ? List.of() : List.copyOf(mods);
    }
}

package com.example.updatepack.network;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Files that belong to the game or the launcher rather than to the modpack.
 *
 * <p>A pack can list anything in {@code files[]} or ship it under {@code overrides/}, including
 * {@code options.txt} and {@code saves/…}. Installing those would overwrite the player's own
 * settings, keybinds and worlds, so they are ignored by default: the updater only manages the files
 * a modpack is supposed to own (mods, resource packs, shaders, mod configs).</p>
 *
 * <p>This is a fixed default, not a user blacklist: pack authors who really want to ship one of
 * these files have to ship it with the pack itself instead of through an update.</p>
 */
public final class GameFiles {
    /** Exact paths (relative to the game directory, lower case) that the game writes itself. */
    private static final Set<String> OWNED_FILES = Set.of(
            "options.txt",
            "optionsof.txt",
            "optionsshaders.txt",
            "servers.dat",
            "servers.dat_old",
            "usercache.json",
            "usernamecache.json",
            "realms_persistence.json",
            "command_history.txt",
            "hotbar.nbt",
            "debug-profile.json",
            "launcher_profiles.json",
            "launcher_accounts.json");

    /** Directories the game or the launcher owns; anything below them is never updated. */
    private static final List<String> OWNED_DIRS = List.of(
            "saves/",
            "logs/",
            "crash-reports/",
            "screenshots/",
            "backups/",
            "downloads/",
            ".mixin.out/");

    private GameFiles() {}

    /**
     * @param path pack relative path, e.g. {@code options.txt} or {@code saves/New World/level.dat}
     * @return {@code true} when the game owns this path and an update must not touch it
     */
    public static boolean isOwnedByTheGame(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String lower = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        while (lower.startsWith("./")) {
            lower = lower.substring(2);
        }
        if (OWNED_FILES.contains(lower)) {
            return true;
        }
        for (String directory : OWNED_DIRS) {
            if (lower.startsWith(directory)) {
                return true;
            }
        }
        return false;
    }
}

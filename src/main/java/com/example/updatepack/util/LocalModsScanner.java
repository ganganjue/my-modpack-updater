package com.example.updatepack.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;
import com.mojang.logging.LogUtils;

import net.neoforged.fml.loading.FMLPaths;

/**
 * Reads the versions of the jars currently installed in {@code mods/}.
 *
 * <p>Only the mod metadata file is opened per jar, nothing is loaded or locked beyond the duration
 * of the scan. The scan is blocking, so callers run it off the client thread.</p>
 */
public final class LocalModsScanner {
    /** Version marker used when the local jar cannot be identified or read. */
    public static final String UNKNOWN_VERSION = "unknown";

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final List<String> METADATA_ENTRIES = List.of("META-INF/neoforge.mods.toml", "META-INF/mods.toml");

    private LocalModsScanner() {}

    /**
     * Lookup tables produced by a scan.
     *
     * @param byModId     mod id to installed version, from the jar metadata
     * @param byFileName  jar file name to installed version, used when the manifest has no mod id
     * @param nonModFiles jars that carry no readable mod metadata, e.g. the early service jar; they
     *                    must never be offered as an update target
     */
    public record Index(Map<String, String> byModId, Map<String, String> byFileName, Set<String> nonModFiles) {
        public static final Index EMPTY = new Index(Map.of(), Map.of(), Set.of());

        /** @return {@code true} when the jar exists in {@code mods/} but is not a mod. */
        public boolean isNonModJar(String fileName) {
            return this.nonModFiles.contains(fileName);
        }

        /**
         * Resolves the installed version, preferring the mod id and falling back to the file name.
         *
         * @return the installed version, or {@link #UNKNOWN_VERSION} when the jar is not installed or
         *         its metadata could not be read
         */
        public String versionOf(@Nullable String modId, String fileName) {
            if (modId != null && !modId.isBlank()) {
                String byId = this.byModId.get(modId);
                if (byId != null) {
                    return byId;
                }
            }
            String byName = this.byFileName.get(fileName);
            return byName != null ? byName : UNKNOWN_VERSION;
        }
    }

    /** Scans the game's own {@code mods/} folder. */
    public static Index scan() {
        return scan(FMLPaths.MODSDIR.get());
    }

    public static Index scan(Path modsDir) {
        if (!Files.isDirectory(modsDir)) {
            return Index.EMPTY;
        }

        List<Path> jarFiles;
        try (Stream<Path> entries = Files.list(modsDir)) {
            jarFiles = entries
                    .filter(Files::isRegularFile)
                    .filter(LocalModsScanner::isJar)
                    .sorted()
                    .toList();
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not list the mods folder {}", modsDir, e);
            return Index.EMPTY;
        }

        Map<String, String> byModId = new HashMap<>();
        Map<String, String> byFileName = new LinkedHashMap<>();
        Set<String> nonModFiles = new LinkedHashSet<>();
        for (Path jarFile : jarFiles) {
            String fileName = jarFile.getFileName().toString();
            try {
                JarMods metadata = readJar(jarFile);
                metadata.byModId().forEach(byModId::putIfAbsent);
                if (metadata.primaryVersion() != null) {
                    byFileName.put(fileName, metadata.primaryVersion());
                } else {
                    // Jar without usable mod metadata: the early service jar or something broken.
                    nonModFiles.add(fileName);
                }
            } catch (IOException | RuntimeException e) {
                // A broken or exotic jar must not break the whole screen.
                LOGGER.warn("Could not read mod metadata from {}; its version stays unknown", fileName, e);
            }
        }
        return new Index(Map.copyOf(byModId), Map.copyOf(byFileName), Set.copyOf(nonModFiles));
    }

    /**
     * Checks that a jar really is a mod, by looking for its metadata file.
     *
     * <p>Used after a download to refuse service jars and other non-mod files before they are
     * staged.</p>
     */
    public static boolean isModJar(Path jarFile) throws IOException {
        try (JarFile jar = new JarFile(jarFile.toFile())) {
            for (String candidate : METADATA_ENTRIES) {
                if (jar.getJarEntry(candidate) != null) {
                    return true;
                }
            }
            return false;
        }
    }

    private static JarMods readJar(Path jarFile) throws IOException {
        try (JarFile jar = new JarFile(jarFile.toFile())) {
            JarEntry metadataEntry = null;
            for (String candidate : METADATA_ENTRIES) {
                metadataEntry = jar.getJarEntry(candidate);
                if (metadataEntry != null) {
                    break;
                }
            }
            if (metadataEntry == null) {
                return JarMods.EMPTY;
            }

            CommentedConfig config;
            try (InputStream in = jar.getInputStream(metadataEntry);
                 Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                config = new TomlParser().parse(reader);
            }

            Map<String, String> byModId = new LinkedHashMap<>();
            String primaryVersion = null;
            for (Config mod : modTables(config)) {
                String modId = asString(mod.get("modId"));
                String version = asString(mod.get("version"));
                if (version == null) {
                    continue;
                }
                if (primaryVersion == null) {
                    primaryVersion = version;
                }
                if (modId != null) {
                    byModId.putIfAbsent(modId, version);
                }
            }
            return new JarMods(Map.copyOf(byModId), primaryVersion);
        }
    }

    /** {@code [[mods]]} is an array of tables, but a single table is tolerated as well. */
    private static List<Config> modTables(CommentedConfig config) {
        Object value = config.get("mods");
        if (value instanceof List<?> list) {
            return list.stream().filter(Config.class::isInstance).map(Config.class::cast).toList();
        }
        if (value instanceof Config single) {
            return List.of(single);
        }
        return List.of();
    }

    @Nullable
    private static String asString(@Nullable Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static boolean isJar(Path path) {
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    private record JarMods(Map<String, String> byModId, @Nullable String primaryVersion) {
        static final JarMods EMPTY = new JarMods(Map.of(), null);
    }
}

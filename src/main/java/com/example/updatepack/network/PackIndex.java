package com.example.updatepack.network;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

/**
 * The parsed {@code modrinth.index.json} of one {@code .mrpack}.
 *
 * <p>{@code tempMrpackPath} is not part of the pack format: it records where the downloaded pack
 * was unpacked from, so later stages can extract {@code overrides/} from the same file. It is a
 * string, not a {@link Path}, so the whole record survives a Gson round trip.</p>
 *
 * @param formatVersion  index format, 1 for current packs
 * @param versionId      pack version id from the index
 * @param dependencies   e.g. {@code minecraft -> 1.21.1}, {@code neoforge -> 21.1.267}
 * @param files          only the entries this mod handles are kept, see {@link PackCategory}
 * @param tempMrpackPath absolute path of the downloaded {@code .mrpack}, or {@code null}
 */
public record PackIndex(int formatVersion, @Nullable String versionId,
                        @Nullable Map<String, String> dependencies, @Nullable List<PackFile> files,
                        @Nullable String tempMrpackPath) {
    public PackIndex {
        dependencies = dependencies == null ? Map.of() : Map.copyOf(dependencies);
        files = files == null ? List.of() : List.copyOf(files);
    }

    /** @return the downloaded {@code .mrpack}, or {@code null} for an index that came from cache. */
    @Nullable
    public Path tempMrpack() {
        return this.tempMrpackPath == null || this.tempMrpackPath.isBlank()
                ? null
                : Path.of(this.tempMrpackPath);
    }

    /** Same index without the temporary file reference, used before writing it to the cache. */
    public PackIndex withoutTemp() {
        return new PackIndex(this.formatVersion, this.versionId, this.dependencies, this.files, null);
    }

    public PackIndex withTempMrpack(Path path) {
        return new PackIndex(this.formatVersion, this.versionId, this.dependencies, this.files,
                path.toAbsolutePath().toString());
    }
}

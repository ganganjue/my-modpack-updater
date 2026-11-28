package com.example.updatepack.network;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.annotation.Nullable;

/**
 * One entry of {@code files[]} in {@code modrinth.index.json}.
 *
 * @param path      relative path inside the pack, e.g. {@code mods/create.jar}
 * @param hashes    hash map from the index, {@code sha512} / {@code sha1}
 * @param env       side support; may be absent in hand written packs
 * @param downloads candidate URLs, the first one is used
 * @param fileSize  expected size in bytes, 0 when unknown
 */
public record PackFile(String path, @Nullable Map<String, String> hashes, @Nullable PackEnv env,
                       @Nullable List<String> downloads, long fileSize) {
    public static final String SHA512 = "sha512";

    /** @return the bare file name, i.e. everything after the last {@code /}. */
    public String fileName() {
        int slash = this.path.lastIndexOf('/');
        return slash < 0 ? this.path : this.path.substring(slash + 1);
    }

    /** @return the lower case SHA-512 from the index, or {@code null} when the index has none. */
    @Nullable
    public String sha512() {
        if (this.hashes == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : this.hashes.entrySet()) {
            if (SHA512.equalsIgnoreCase(entry.getKey()) && entry.getValue() != null) {
                String value = entry.getValue().trim().toLowerCase(Locale.ROOT);
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }

    /** @return the first download URL, or {@code null} when the entry lists none. */
    @Nullable
    public String firstDownload() {
        if (this.downloads == null || this.downloads.isEmpty()) {
            return null;
        }
        String url = this.downloads.get(0);
        return url == null || url.isBlank() ? null : url.trim();
    }
}

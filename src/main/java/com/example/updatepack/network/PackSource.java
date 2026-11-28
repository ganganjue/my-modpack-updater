package com.example.updatepack.network;

/**
 * Where a pack entry's bytes come from.
 *
 * <p>It matters at install time: {@link #REMOTE} files are fetched over HTTP from the index's
 * {@code downloads[]}, while {@link #OVERRIDE} files are already inside the downloaded
 * {@code .mrpack} and only have to be unzipped into the staging folder.</p>
 */
public enum PackSource {
    /** Listed in {@code modrinth.index.json} with a download URL and a hash. */
    REMOTE,
    /** Extracted from {@code overrides/} or {@code client-overrides/} inside the {@code .mrpack}. */
    OVERRIDE;
}

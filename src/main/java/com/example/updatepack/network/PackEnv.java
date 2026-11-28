package com.example.updatepack.network;

import javax.annotation.Nullable;

/**
 * The {@code env} block of one {@code modrinth.index.json} entry.
 *
 * @param client {@code required} / {@code optional} / {@code unsupported}
 * @param server same, for the server side
 */
public record PackEnv(@Nullable String client, @Nullable String server) {
    public static final String UNSUPPORTED = "unsupported";

    /** @return whether the file is allowed on a client; a missing block counts as required. */
    public boolean isClientSupported() {
        return this.client == null || !UNSUPPORTED.equalsIgnoreCase(this.client.trim());
    }
}

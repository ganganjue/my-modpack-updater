package com.example.updatepack.network;

import java.util.List;

/**
 * A way to reach GitHub release assets: either direct or through a proxy mirror.
 *
 * <p>Mirrors only rewrite {@code https://github.com/...} URLs; the GitHub API endpoint
 * ({@code api.github.com}) is not proxied by them and is always contacted directly.</p>
 *
 * @param id     stable identifier, used for logging
 * @param label  short human readable name shown in the UI
 * @param prefix URL prefix, empty for the direct connection
 */
public record GitHubMirror(String id, String label, String prefix) {
    private static final String GITHUB_PREFIX = "https://github.com/";

    /** Direct connection first: mirrors are a fallback for slow or blocked networks. */
    public static final GitHubMirror DIRECT = new GitHubMirror("direct", "GitHub", "");

    public static final List<GitHubMirror> DEFAULTS = List.of(
            DIRECT,
            new GitHubMirror("ghfast", "ghfast.top", "https://ghfast.top/"),
            new GitHubMirror("ghproxy", "gh-proxy.com", "https://gh-proxy.com/"),
            new GitHubMirror("gitmirror", "gitmirror", "https://hub.gitmirror.com/"));

    public boolean isDirect() {
        return this.prefix.isEmpty();
    }

    /** Rewrites a release asset URL so it goes through this mirror. */
    public String apply(String url) {
        if (this.isDirect() || url == null || !url.startsWith(GITHUB_PREFIX)) {
            return url;
        }
        return this.prefix + url;
    }
}

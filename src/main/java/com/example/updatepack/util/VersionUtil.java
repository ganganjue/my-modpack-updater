package com.example.modpackupdater.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Version comparison for the versions found in mod metadata and in {@code manifest.json}.
 *
 * <p>It follows the ordering ideas of Maven's {@code ComparableVersion} in a deliberately small
 * form:</p>
 * <ul>
 *     <li>the string is split on {@code .}, {@code -} and {@code _}; build metadata after {@code +}
 *     is ignored (semver rules);</li>
 *     <li>numeric tokens compare numerically, so {@code 1.10.0} is newer than {@code 1.9.0};</li>
 *     <li>a numeric token is newer than a qualifier at the same position;</li>
 *     <li>qualifiers rank {@code snapshot < alpha < beta < milestone < rc < (release) < sp};
 *     a missing token counts as release, so {@code 1.0.0-rc1} is older than {@code 1.0.0};</li>
 *     <li>trailing zeros do not matter, {@code 1.0.0} equals {@code 1.0}.</li>
 * </ul>
 *
 * <p>Unknown qualifiers sort below every known one and are then compared alphabetically.</p>
 */
public final class VersionUtil {
    private static final int RANK_UNKNOWN = 0;
    private static final int RANK_SNAPSHOT = 1;
    private static final int RANK_ALPHA = 2;
    private static final int RANK_BETA = 3;
    private static final int RANK_MILESTONE = 4;
    private static final int RANK_RC = 5;
    private static final int RANK_RELEASE = 6;
    private static final int RANK_SERVICE_PACK = 7;

    private VersionUtil() {}

    /**
     * Compares two version strings.
     *
     * @return a negative number when {@code left} is older, zero when both are equivalent, a
     *         positive number when {@code left} is newer
     */
    public static int compare(String left, String right) {
        List<String> leftTokens = tokenize(left);
        List<String> rightTokens = tokenize(right);
        int length = Math.max(leftTokens.size(), rightTokens.size());

        for (int i = 0; i < length; i++) {
            String leftToken = i < leftTokens.size() ? leftTokens.get(i) : null;
            String rightToken = i < rightTokens.size() ? rightTokens.get(i) : null;
            int result = compareTokens(leftToken, rightToken);
            if (result != 0) {
                return result;
            }
        }
        return 0;
    }

    /** @return {@code true} when {@code candidate} is not older than {@code reference}. */
    public static boolean isAtLeast(String candidate, String reference) {
        return compare(candidate, reference) >= 0;
    }

    private static int compareTokens(String left, String right) {
        if (left == null && right == null) {
            return 0;
        }
        if (left == null) {
            return -compareTokens(right, null);
        }
        if (right == null) {
            // A missing token is a zero for numbers, and "release" for qualifiers.
            if (isNumeric(left)) {
                return Long.compare(parseNumber(left), 0L);
            }
            return Integer.compare(rank(left), RANK_RELEASE);
        }

        boolean leftNumeric = isNumeric(left);
        boolean rightNumeric = isNumeric(right);
        if (leftNumeric && rightNumeric) {
            return Long.compare(parseNumber(left), parseNumber(right));
        }
        if (leftNumeric != rightNumeric) {
            return leftNumeric ? 1 : -1;
        }

        int byRank = Integer.compare(rank(left), rank(right));
        return byRank != 0 ? byRank : left.compareToIgnoreCase(right);
    }

    private static List<String> tokenize(String version) {
        if (version == null) {
            return List.of();
        }
        String value = version.trim();

        // Semver build metadata does not participate in ordering.
        int buildMetadata = value.indexOf('+');
        if (buildMetadata >= 0) {
            value = value.substring(0, buildMetadata);
        }

        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                current.append(c);
            } else if (current.length() > 0) {
                tokens.add(current.toString());
                current.setLength(0);
            }
        }
        if (current.length() > 0) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    private static boolean isNumeric(String token) {
        if (token.isEmpty()) {
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            if (!Character.isDigit(token.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static long parseNumber(String token) {
        try {
            return Long.parseLong(token);
        } catch (NumberFormatException e) {
            // Absurdly long digit runs: fall back to a stable value instead of failing a comparison.
            return Long.MAX_VALUE;
        }
    }

    private static int rank(String token) {
        String lower = token.toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) {
            return RANK_RELEASE;
        }
        if (lower.startsWith("snapshot")) {
            return RANK_SNAPSHOT;
        }
        if (lower.startsWith("alpha") || lower.equals("a")) {
            return RANK_ALPHA;
        }
        if (lower.startsWith("beta") || lower.equals("b")) {
            return RANK_BETA;
        }
        if (lower.startsWith("milestone") || lower.equals("m")) {
            return RANK_MILESTONE;
        }
        if (lower.startsWith("rc") || lower.equals("cr")) {
            return RANK_RC;
        }
        if (lower.startsWith("sp")) {
            return RANK_SERVICE_PACK;
        }
        return RANK_UNKNOWN;
    }
}

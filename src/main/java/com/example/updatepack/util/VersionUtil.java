package com.example.updatepack.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.annotation.Nullable;

/**
 * Minimal version comparison, enough for {@code dependencies.neoforge} checks.
 *
 * <p>Versions are split into number and word tokens on {@code . - _ +} and on digit/letter
 * boundaries, so {@code 21.1.267}, {@code 1.0.0-rc1} and {@code 9.0.1+1.21.1} all compare
 * sensibly. Numbers compare numerically, pre-release words ({@code alpha}, {@code beta},
 * {@code rc}, …) sort before a release, and a missing trailing token counts as {@code 0} or as a
 * plain release, which makes {@code 1.0} equal to {@code 1.0.0}.</p>
 */
public final class VersionUtil {
    /** Qualifier ordering; anything unknown is treated as neutral, i.e. comparable to a release. */
    private static final List<String> QUALIFIERS = List.of("snapshot", "alpha", "beta", "milestone",
            "rc", "pre", "preview", "sp");

    private VersionUtil() {}

    /**
     * Compares two version strings.
     *
     * @return a negative number when {@code a} is older, zero when both are equal, positive when
     *         {@code a} is newer
     */
    public static int compare(@Nullable String a, @Nullable String b) {
        List<Object> left = tokenize(a);
        List<Object> right = tokenize(b);
        int length = Math.max(left.size(), right.size());
        for (int index = 0; index < length; index++) {
            Object leftToken = index < left.size() ? left.get(index) : null;
            Object rightToken = index < right.size() ? right.get(index) : null;
            int result = compareToken(leftToken, rightToken);
            if (result != 0) {
                return result;
            }
        }
        return 0;
    }

    /** @return {@code true} when {@code actual} is at least {@code required}. */
    public static boolean isAtLeast(@Nullable String actual, @Nullable String required) {
        return compare(actual, required) >= 0;
    }

    private static int compareToken(@Nullable Object left, @Nullable Object right) {
        if (left == null && right == null) {
            return 0;
        }
        if (left == null) {
            // A missing token behaves like the neutral value of the other side's type.
            return right instanceof Integer number
                    ? Integer.compare(0, number)
                    : -Integer.signum(rank((String) right));
        }
        if (right == null) {
            return left instanceof Integer number
                    ? Integer.compare(number, 0)
                    : Integer.signum(rank((String) left));
        }
        if (left instanceof Integer leftNumber && right instanceof Integer rightNumber) {
            return Integer.compare(leftNumber, rightNumber);
        }
        if (left instanceof Integer) {
            // "1.0" vs "1.0-rc1": a number ranks above any pre-release qualifier.
            return -Integer.signum(rank((String) right));
        }
        if (right instanceof Integer) {
            return Integer.signum(rank((String) left));
        }
        return Integer.compare(rank((String) left), rank((String) right));
    }

    /** @return the qualifier position; pre-releases are negative, {@code sp} is positive. */
    private static int rank(String qualifier) {
        String lower = qualifier.toLowerCase(Locale.ROOT);
        int index = QUALIFIERS.indexOf(lower);
        if (index < 0) {
            return 0;
        }
        if ("sp".equals(lower)) {
            return 1;
        }
        // snapshot..preview all sort before the release, in the order of the list.
        return index - QUALIFIERS.size() + 1;
    }

    private static List<Object> tokenize(@Nullable String version) {
        List<Object> tokens = new ArrayList<>();
        if (version == null || version.isBlank()) {
            return tokens;
        }
        StringBuilder current = new StringBuilder();
        Boolean currentIsDigit = null;
        for (int index = 0; index < version.length(); index++) {
            char character = version.charAt(index);
            if (character == '.' || character == '-' || character == '_' || character == '+') {
                flush(tokens, current, currentIsDigit);
                currentIsDigit = null;
                continue;
            }
            boolean digit = Character.isDigit(character);
            if (currentIsDigit != null && currentIsDigit != digit) {
                flush(tokens, current, currentIsDigit);
            }
            current.append(character);
            currentIsDigit = digit;
        }
        flush(tokens, current, currentIsDigit);
        return tokens;
    }

    private static void flush(List<Object> tokens, StringBuilder current, @Nullable Boolean digit) {
        if (current.isEmpty()) {
            return;
        }
        String text = current.toString();
        current.setLength(0);
        if (Boolean.TRUE.equals(digit)) {
            try {
                tokens.add(Integer.valueOf(text));
                return;
            } catch (NumberFormatException e) {
                // A number too long for an int still has to compare somehow: fall through as text.
            }
        }
        tokens.add(text);
    }
}

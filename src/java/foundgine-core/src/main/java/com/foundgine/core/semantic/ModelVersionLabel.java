package com.foundgine.core.semantic;

/**
 * The single rule for model version labels (for example {@code v1} or {@code 2026-12}). Labels select a registered
 * model and are used in lookups, logs and distributed lifecycle keys, so they are restricted to a small ASCII
 * alphabet: that makes case-insensitive comparison identical in every SDK and keeps them safe inside keys and paths.
 *
 * <p>A label is 1 to {@link #MAX_LENGTH} characters: ASCII letters, digits, {@code .}, {@code _} and {@code -},
 * starting with a letter or digit. Leading and trailing spaces (U+0020) are removed; no other whitespace is accepted.
 */
public final class ModelVersionLabel {
    public static final int MAX_LENGTH = 128;

    public static final String RULE_DESCRIPTION =
            "A model version label must be 1 to 128 ASCII characters: letters, digits, '.', '_' and '-', starting with a letter or digit.";

    private ModelVersionLabel() {}

    /** Returns the normalized label or throws {@link IllegalArgumentException} (also for {@code null}). */
    public static String normalize(String label) {
        String value = tryNormalize(label);
        if (value == null) throw new IllegalArgumentException(RULE_DESCRIPTION);
        return value;
    }

    /** Returns the normalized label, or {@code null} when the label does not satisfy the rule. */
    public static String tryNormalize(String label) {
        if (label == null) return null;
        int start = 0;
        int end = label.length();
        while (start < end && label.charAt(start) == ' ') start++;
        while (end > start && label.charAt(end - 1) == ' ') end--;
        if (start == end || end - start > MAX_LENGTH || !isAsciiLetterOrDigit(label.charAt(start))) return null;
        for (int i = start; i < end; i++) {
            char c = label.charAt(i);
            if (!isAsciiLetterOrDigit(c) && c != '.' && c != '_' && c != '-') return null;
        }
        return label.substring(start, end);
    }

    private static boolean isAsciiLetterOrDigit(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }
}

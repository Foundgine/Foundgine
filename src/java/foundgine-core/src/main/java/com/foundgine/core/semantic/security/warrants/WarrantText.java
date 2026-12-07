package com.foundgine.core.semantic.security.warrants;

/**
 * The single definition of "blank" for warrant fields that feed the canonical form. Runtimes disagree on Unicode
 * whitespace, which would make the same input normalize differently. Blank here means empty or made only of
 * U+0009-U+000D and U+0020.
 */
final class WarrantText {
    private WarrantText() {}

    static boolean isBlank(String value) {
        if (value == null || value.isEmpty()) return true;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != ' ' && (c < '\t' || c > '\r')) return false;
        }
        return true;
    }
}

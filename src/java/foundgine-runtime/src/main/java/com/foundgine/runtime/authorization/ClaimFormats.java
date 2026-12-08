package com.foundgine.runtime.authorization;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Claim-value format matching shared by authorization decisions and host-side claim validation. */
final class ClaimFormats {
    private ClaimFormats() {}

    private static final long BUDGET_NANOS = 100_000_000L;

    /** Invalid or over-budget patterns fail closed. */
    static boolean matches(String pattern, String value) {
        try {
            return Pattern.compile(pattern).matcher(new Deadline(value, System.nanoTime() + BUDGET_NANOS)).find();
        } catch (PatternSyntaxException | BudgetExceeded invalid) {
            return false;
        }
    }

    private static final class BudgetExceeded extends RuntimeException {
        private BudgetExceeded() { super(null, null, false, false); }
    }

    private record Deadline(CharSequence text, long deadline) implements CharSequence {
        @Override public int length() { return text.length(); }
        @Override public char charAt(int index) {
            if (System.nanoTime() > deadline) throw new BudgetExceeded();
            return text.charAt(index);
        }
        @Override public CharSequence subSequence(int start, int end) {
            return new Deadline(text.subSequence(start, end), deadline);
        }
        @Override public String toString() { return text.toString(); }
    }
}

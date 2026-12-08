package com.foundgine.runtime.authorization;

import java.time.*;
import java.util.*;
import java.util.function.Function;

public final class ClientClaimsValidator {
    private ClientClaimsValidator() {}

    public enum Severity {
        NONE,
        SUSPICIOUS,
        HOSTILE
    }

    public record RejectedClaim(String key, String value, String reason, Severity severity) {
        public RejectedClaim(String k, String v, String r) {
            this(k, v, r, Severity.NONE);
        }
    }

    public record ValidationResult(
            Map<String, String> accepted,
            List<RejectedClaim> rejected,
            Severity spoofingSeverity,
            Map<String, Object> typedAccepted) {
        public boolean isSpoofingAttempt() {
            return spoofingSeverity != Severity.NONE;
        }

        public static ValidationResult empty() {
            return new ValidationResult(Map.of(), List.of(), Severity.NONE, Map.of());
        }
    }

    public interface Validator {
        String key();

        Parsed parse(String raw);
    }

    public record Parsed(boolean ok, String reason, Object value) {}

    public record Schema(
            String verticalName,
            Set<String> reserved,
            Set<String> hostile,
            Map<String, Validator> validators,
            String expiryKey,
            Duration maxExpiryHorizon,
            Set<String> evidenceKeys) {
        public Schema {
            reserved = Set.copyOf(reserved);
            hostile = Set.copyOf(hostile);
            validators = Map.copyOf(validators);
            evidenceKeys = Set.copyOf(evidenceKeys);
        }
    }

    public static ValidationResult validate(Map<String, String> raw, Instant now, Schema s) {
        if (raw == null || raw.isEmpty()) return ValidationResult.empty();
        List<RejectedClaim> rejected = new ArrayList<>();
        Severity severity = Severity.NONE;
        for (String k : raw.keySet())
            if (s.reserved().contains(k.toLowerCase(Locale.ROOT))) {
                severity =
                        s.hostile().contains(k.toLowerCase(Locale.ROOT))
                                ? Severity.HOSTILE
                                : Severity.SUSPICIOUS;
                rejected.add(
                        new RejectedClaim(
                                k,
                                raw.get(k),
                                "Reserved identity key cannot be supplied by the client.",
                                severity));
            }
        if (severity != Severity.NONE)
            return new ValidationResult(Map.of(), List.copyOf(rejected), severity, Map.of());
        Map<String, String> accepted = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, Object> typed = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (var e : raw.entrySet()) {
            Validator validator = s.validators().get(e.getKey().toLowerCase(Locale.ROOT));
            if (validator == null) {
                rejected.add(
                        new RejectedClaim(
                                e.getKey(), e.getValue(), "Unrecognized claim key; ignored."));
                continue;
            }
            if (e.getValue() == null || e.getValue().isBlank()) {
                rejected.add(new RejectedClaim(e.getKey(), e.getValue(), "Value is empty."));
                continue;
            }
            Parsed p = validator.parse(e.getValue());
            if (!p.ok()) {
                rejected.add(new RejectedClaim(e.getKey(), e.getValue(), p.reason()));
                continue;
            }
            String normalizedKey = e.getKey().toLowerCase(Locale.ROOT);
            accepted.put(normalizedKey, e.getValue());
            typed.put(normalizedKey, p.value());
        }
        if (accepted.containsKey(s.expiryKey())) {
            String rawExpiry = accepted.get(s.expiryKey());
            Instant expiry = toInstant(typed.get(s.expiryKey()));
            if (expiry != null
                    && (expiry.isBefore(now) || expiry.isAfter(now.plus(s.maxExpiryHorizon())))) {
                String reason =
                        expiry.isBefore(now)
                                ? "Associated 'not_after' claim has expired; evidence is stale."
                                : "Associated 'not_after' claim exceeds the maximum evidence"
                                        + " validity horizon.";
                accepted.remove(s.expiryKey());
                typed.remove(s.expiryKey());
                for (String k : s.evidenceKeys())
                    if (accepted.remove(k) != null) {
                        typed.remove(k);
                        rejected.add(new RejectedClaim(k, raw.get(k), reason));
                    }
                rejected.add(new RejectedClaim(s.expiryKey(), rawExpiry, reason));
            }
        }
        return new ValidationResult(
                Map.copyOf(accepted), List.copyOf(rejected), Severity.NONE, Map.copyOf(typed));
    }

    private static Validator val(String key, Function<String, Parsed> f) {
        return new Validator() {
            public String key() {
                return key;
            }

            public Parsed parse(String raw) {
                return f.apply(raw);
            }
        };
    }

    private static boolean positiveInt(String x) {
        try {
            return x.matches("[0-9]+") && Integer.parseInt(x) > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean intRange(String x, int a, int b) {
        try {
            return x.matches("[0-9]+") && Integer.parseInt(x) >= a && Integer.parseInt(x) <= b;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static Instant toInstant(Object o) {
        if (o instanceof Instant i) return i;
        if (o instanceof OffsetDateTime d) return d.toInstant();
        return null;
    }
}

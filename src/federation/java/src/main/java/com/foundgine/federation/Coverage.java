package com.foundgine.federation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Checks that a requirement says no more and no less than the capability it grounds to, using only the owning domain's
 * published vocabulary. Mirrors the C# {@code FederationCoverage} class.
 */
final class Coverage {
    private Coverage() {}

    private static final Pattern RAW_WORD = Pattern.compile("[a-z0-9]+");
    private static final Pattern CAMEL = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])");

    // Connecting words that narrow nothing.
    private static final Set<String> CONNECTORS = Set.of("across", "within");

    /**
     * True when the phrase is only an alias for two or more records and is part of one of their names: "account" is an
     * alias of Customer and of BillingAccount. A phrase that is a record's own name ("customer") is not ambiguous.
     */
    static boolean isAmbiguousSubject(String phrase, List<Definitions.Domain> domains) {
        var said = Lexicon.normalize(phrase);
        var named = domains.stream().flatMap(d -> d.models().stream()).filter(m -> Lexicon.normalize(m.name()).equals(said)
                || m.aliases().stream().anyMatch(a -> Lexicon.normalize(a.value()).equals(said))).toList();
        return named.size() > 1 && named.stream().noneMatch(m -> Lexicon.normalize(m.name()).equals(said))
                && named.stream().anyMatch(m -> split(words(m.name())).contains(said));
    }

    /** The first word of the requirement that the capability's vocabulary never mentions, or null. */
    static String unknownWord(String normalized, Definitions.Domain domain, Definitions.Capability capability) {
        var model = domain.model(capability.model());
        var vocabulary = new HashSet<String>();
        Stream.of(
                Stream.of(words(capability.name()), capability.description(), model.name(), model.description()),
                capability.aliases().stream().map(Definitions.Alias::value),
                capability.intentExamples().stream(),
                model.aliases().stream().map(Definitions.Alias::value),
                model.properties().stream().map(p -> words(p.name())),
                capability.where().stream().flatMap(p -> Stream.concat(
                        p.values() == null ? Stream.<String>empty() : p.values().stream(), Stream.ofNullable(p.value()))))
                .flatMap(s -> s).forEach(text -> split(text).forEach(word -> vocabulary.add(stem(word))));
        return split(normalized).stream().filter(word -> !CONNECTORS.contains(word) && !vocabulary.contains(stem(word)))
                .findFirst().orElse(null);
    }

    /**
     * True when the requirement contains no whole capability phrase and is not simply the record's own name: "balance",
     * "risk" or "purchase order". Only part of it matched, so running the capability would add a condition nobody asked for.
     */
    static boolean isFragment(String text, Definitions.Domain domain, Definitions.Capability capability) {
        // Stop words stay in the phrase comparison: "at risk" is a whole phrase, "risk" is not.
        var said = new HashSet<>(rawWords(text).stream().map(Coverage::stem).toList());
        if (hasWholePhrase(text, capability)) return false;
        // Compared word for word: normalization drops "return" as filler, which would make "product" equal "product return".
        var model = domain.model(capability.model());
        return Stream.concat(model.aliases().stream().map(Definitions.Alias::value), Stream.of(model.name()))
                .noneMatch(n -> said.equals(new HashSet<>(rawWords(n).stream().map(Coverage::stem).toList())));
    }

    /** True when every word of one of the capability's phrases was said. */
    static boolean hasWholePhrase(String text, Definitions.Capability capability) {
        var said = new HashSet<>(rawWords(text).stream().map(Coverage::stem).toList());
        return capability.aliases().stream().anyMatch(a -> said.containsAll(rawWords(a.value()).stream().map(Coverage::stem).toList()));
    }

    // "leaving" and "leave", "owing" and "owe" are the same word.
    private static String stem(String word) {
        if (word.length() > 4 && word.endsWith("ing")) return word.substring(0, word.length() - 3);
        return word.length() > 2 && word.endsWith("e") ? word.substring(0, word.length() - 1) : word;
    }

    private static List<String> split(String text) {
        var normalized = Lexicon.normalize(text);
        return normalized.isEmpty() ? List.of() : Arrays.asList(normalized.split(" "));
    }

    private static List<String> rawWords(String text) {
        var out = new ArrayList<String>();
        var m = RAW_WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) out.add(Lexicon.singular(m.group()));
        return out;
    }

    private static String words(String identifier) {
        return String.join(" ", CAMEL.split(identifier));
    }
}

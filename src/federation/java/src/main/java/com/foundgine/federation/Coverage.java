package com.foundgine.federation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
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

    // Nouns that ask for the record itself and narrow nothing.
    private static final Set<String> RECORD_NOUNS = Set.of("record", "information", "detail", "data");

    /** Drops a leading "records for" / "details of", leaving the record they are about. */
    static List<Lexicon.Token> withoutRecordPrefix(List<Lexicon.Token> clause) {
        if (clause.size() > 2 && RECORD_NOUNS.contains(Lexicon.singular(clause.get(0).lower()))
                && (clause.get(1).lower().equals("for") || clause.get(1).lower().equals("of")))
            return clause.subList(2, clause.size());
        return clause;
    }

    /** True when the clause only says "records" or "details", or repeats the subject's own noun. */
    static boolean addsNothing(List<Lexicon.Token> clause, String subject) {
        var said = Lexicon.normalize(String.join(" ", clause.stream().map(Lexicon.Token::raw).toList()));
        return said.equals(subject) || (!said.isEmpty() && Arrays.stream(said.split(" ")).allMatch(RECORD_NOUNS::contains));
    }

    /**
     * The published word one of the first three words most likely meant: one typing slip away ("custmers", "ordres") or
     * an abbreviation of it ("cust"). Null when every word is published or nothing is close.
     */
    static String suggestion(List<Lexicon.Token> clause, List<Definitions.Domain> domains) {
        var vocabulary = new TreeSet<String>();
        for (var d : domains) {
            vocabulary.addAll(split(d.name()));
            for (var m : d.models()) {
                vocabulary.addAll(split(words(m.name())));
                m.aliases().forEach(a -> vocabulary.addAll(split(a.value())));
            }
        }
        for (var token : clause.subList(0, Math.min(3, clause.size()))) {
            var word = Lexicon.singular(token.lower());
            if (word.length() < 4 || vocabulary.contains(word)) continue;
            for (var known : vocabulary)
                if (known.startsWith(word) || (word.length() >= 5 && !word.startsWith(known) && oneSlip(word, known))) return known;
        }
        return null;
    }

    /** One inserted, dropped or changed character, or two neighbours swapped. */
    private static boolean oneSlip(String a, String b) {
        if (Math.abs(a.length() - b.length()) > 1) return false;
        int i = 0;
        while (i < a.length() && i < b.length() && a.charAt(i) == b.charAt(i)) i++;
        if (a.length() > b.length()) return a.substring(i + 1).equals(b.substring(i));
        if (a.length() < b.length()) return a.substring(i).equals(b.substring(i + 1));
        if (i == a.length()) return false;
        if (a.substring(i + 1).equals(b.substring(i + 1))) return true;
        return i + 1 < a.length() && a.charAt(i) == b.charAt(i + 1) && a.charAt(i + 1) == b.charAt(i)
                && a.substring(i + 2).equals(b.substring(i + 2));
    }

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
        // A capability with no predicate answers only to its record's names: "due invoices" must not mean all invoices.
        if (capability.where().isEmpty())
            Stream.of(Stream.of(model.name()), capability.aliases().stream().map(Definitions.Alias::value),
                    capability.intentExamples().stream(), model.aliases().stream().map(Definitions.Alias::value))
                    .flatMap(s -> s).forEach(text -> split(text).forEach(word -> vocabulary.add(stem(word))));
        else Stream.of(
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

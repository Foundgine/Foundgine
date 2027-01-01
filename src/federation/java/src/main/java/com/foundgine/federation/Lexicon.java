package com.foundgine.federation;

import com.foundgine.workflow.IntentComposition;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Deterministic lexical helpers: text normalization for grounding and a span-preserving clause interpreter.
 * The interpreter is a provider boundary: its proposal is untrusted and is validated by IntentComposition.validate.
 * An AI interpreter can replace it as long as it returns the same proposal shape.
 */
public final class Lexicon {
    private Lexicon() {}

    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9]+(?:['-][A-Za-z0-9]+)*");
    private static final Pattern NORMAL_TOKEN = Pattern.compile("[a-z0-9]+");
    /** Clause punctuation. Searched with find(): String.matches(".*[,;.?!].*") misses it when the gap contains a line break. */
    private static final Pattern PUNCTUATION = Pattern.compile("[,;.?!]");
    /** Words that separate requirement clauses. */
    static final Set<String> SEPARATORS = Set.of("who", "that", "which", "with", "and", "having", "have", "has", "had",
            "are", "is", "also", "but", "plus", "where", "whose", "or");
    /** Words skipped at the start of a clause. */
    static final Set<String> FILLER = Set.of("show", "me", "list", "find", "get", "give", "all", "the", "any", "please",
            "display", "return", "our", "my", "i", "want", "to", "see", "a", "an", "us", "do", "does", "there");
    /** Words ignored by lexical grounding. */
    static final Set<String> STOP;
    static {
        var s = new java.util.HashSet<String>(SEPARATORS);
        s.addAll(FILLER);
        s.addAll(Set.of("of", "at", "in", "on", "for", "by", "from", "their", "them", "those", "these", "some"));
        s.remove("or");
        STOP = Set.copyOf(s);
    }

    public record Token(String raw, String lower, int start, int end) {}

    public static List<Token> tokens(String text) {
        var result = new ArrayList<Token>();
        var m = WORD.matcher(text);
        while (m.find()) result.add(new Token(m.group(), m.group().toLowerCase(Locale.ROOT), m.start(), m.end()));
        return result;
    }

    /** Lowercase, drop stop words, singularize. Used identically for requirement text and declared vocabulary. */
    public static String normalize(String text) {
        if (text == null) return "";
        var m = NORMAL_TOKEN.matcher(text.toLowerCase(Locale.ROOT));
        var out = new ArrayList<String>();
        while (m.find()) {
            var t = m.group();
            if (STOP.contains(t)) continue;
            out.add(singular(t));
        }
        return String.join(" ", out);
    }

    static String singular(String t) {
        if (t.length() > 4 && t.endsWith("ies")) return t.substring(0, t.length() - 3) + "y";
        if (t.length() > 3 && t.endsWith("s") && !t.endsWith("ss") && !t.endsWith("us")) return t.substring(0, t.length() - 1);
        return t;
    }

    /** Clause segmentation result before subject resolution. */
    public record Segments(List<List<Token>> clauses, boolean disjunctive) {}

    private static final Set<String> NEGATORS = Set.of("without", "no", "not", "never", "neither", "nor", "none",
            "except", "excluding", "exclude", "excluded", "lack", "lacks", "lacking", "zero", "nothing", "nobody", "minus",
            "unless", "cannot");

    /**
     * The first word that negates part of the request, or null. No published capability is negated and grounding
     * ignores these words, so a negated request would run as its opposite. It is therefore refused.
     */
    public static String negation(String intent) {
        var tokens = tokens(intent.replace('\u2019', '\''));
        for (int i = 0; i < tokens.size(); i++) {
            var word = tokens.get(i).lower();
            if (NEGATORS.contains(word) || word.endsWith("n't") || word.startsWith("non-")) return tokens.get(i).raw();
            if (word.equals("other") && i + 1 < tokens.size() && tokens.get(i + 1).lower().equals("than")) return "other than";
        }
        return null;
    }

    public static Segments segment(String intent) {
        return segment(intent, Set.of());
    }

    private static Segments segment(String intent, Set<String> alsoSeparators) {
        var tokens = tokens(intent);
        var clauses = new ArrayList<List<Token>>();
        var current = new ArrayList<Token>();
        boolean disjunctive = false;
        Token previous = null;
        for (var t : tokens) {
            boolean punctuation = previous != null && PUNCTUATION.matcher(intent.substring(previous.end(), t.start())).find();
            boolean separator = SEPARATORS.contains(t.lower()) || alsoSeparators.contains(t.lower());
            if (punctuation || separator) {
                if (!current.isEmpty()) clauses.add(List.copyOf(current));
                current.clear();
            }
            if (t.lower().equals("or")) disjunctive = true;
            if (!separator && !(current.isEmpty() && FILLER.contains(t.lower()))) current.add(t);
            previous = t;
        }
        if (!current.isEmpty()) clauses.add(List.copyOf(current));
        return new Segments(List.copyOf(clauses), disjunctive);
    }

    private static final Set<String> CONJUNCTIONS = Set.of("and", "plus", "also", "but");

    /** True when "or", and nothing that means "and", joins every pair of conditions and appears nowhere else. */
    static boolean onlyAlternatives(String intent, List<List<Token>> conditions) {
        if (conditions.size() < 2) return false;
        var all = tokens(intent);
        if (all.stream().filter(t -> t.lower().equals("or")).count() != conditions.size() - 1) return false;
        for (int i = 1; i < conditions.size(); i++) {
            int from = conditions.get(i - 1).get(conditions.get(i - 1).size() - 1).end();
            int to = conditions.get(i).get(0).start();
            var gap = tokens(intent.substring(from, to));
            if (gap.stream().noneMatch(t -> t.lower().equals("or")) || gap.stream().anyMatch(t -> CONJUNCTIONS.contains(t.lower()))
                    || PUNCTUATION.matcher(intent.substring(from, to)).find()) return false;
        }
        return true;
    }

    /** The negations that can exclude a whole condition. Every other negator is refused. */
    private static final Set<String> EXCLUDERS = Set.of("without", "no", "not", "neither");
    /** Everything that may stand between two conditions of a negated request; "all", "only" and the like change its meaning. */
    private static final Set<String> LINKS = Set.of("who", "that", "which", "with", "have", "has", "had", "are", "is",
            "and", "but", "or", "nor", "without", "no", "not", "neither", "any", "a", "an", "the");
    /** "no less than" and "not both" qualify a value or a pair; they do not exclude a condition. */
    private static final Set<String> QUALIFIED = Set.of("less", "more", "fewer", "greater", "equal", "both", "all", "every", "only", "just");
    private static final Set<String> DETERMINERS = Set.of("any", "a", "an", "the");

    /**
     * A negated request read as conditions to include and to exclude. {@code status} is null when it was understood, and
     * {@code excluded} then holds the start offset of every clause whose records rule a subject out.
     */
    record Exclusions(Segments segments, Set<Integer> excluded, String status, String message) {}

    private static Exclusions refuse(String status, String message) {
        return new Exclusions(null, Set.of(), status, message);
    }

    /**
     * Reads "without a or b", "neither a nor b", "with a but no b" and "who are not a". A negation applies to a whole
     * condition of the subject. Wording with a second reading is asked about, and anything else is refused.
     */
    static Exclusions exclusions(String intent) {
        var text = intent.replace('\u2019', '\'');
        var unsupported = refuse("UNSUPPORTED", "This negation is not supported ('" + negation(intent) + "').");
        var unclear = refuse("NEEDS_CLARIFICATION",
                "It is unclear what the negation covers; say it as 'with ... but without ...' or 'neither ... nor ...'.");
        var all = tokens(text);
        for (int i = 0; i < all.size(); i++) {
            var word = all.get(i).lower();
            if (!EXCLUDERS.contains(word) && !word.equals("nor") && (NEGATORS.contains(word) || word.endsWith("n't")
                    || word.startsWith("non-") || (word.equals("other") && i + 1 < all.size() && all.get(i + 1).lower().equals("than"))))
                return unsupported;
            if (word.equals("not") && i + 1 < all.size() && all.get(i + 1).lower().equals("both")) return unsupported;
        }
        var separators = new java.util.HashSet<>(EXCLUDERS);
        separators.add("nor");
        var segments = segment(intent, separators);
        var clauses = segments.clauses();
        if (clauses.size() < 2) return unsupported;

        var excluded = new java.util.LinkedHashSet<Integer>();
        boolean previous = false, openNeither = false, neitherList = false, alternative = false, badOr = false;
        int used = 0;
        for (int i = 1; i < clauses.size(); i++) {
            var before = clauses.get(i - 1);
            int from = before.get(before.size() - 1).end(), to = clauses.get(i).get(0).start();
            var gap = tokens(intent.substring(from, to)).stream().map(Token::lower).toList();
            if (gap.stream().anyMatch(w -> !LINKS.contains(w))) return unsupported;
            if (PUNCTUATION.matcher(intent.substring(from, to)).find()) return unclear;
            var negators = gap.stream().filter(EXCLUDERS::contains).toList();
            used += negators.size() + (int) gap.stream().filter("nor"::equals).count();
            var core = gap.stream().filter(w -> !DETERMINERS.contains(w)).toList();
            boolean negated;
            if (negators.size() > 1) return unsupported;
            if (negators.size() == 1) {
                var negator = negators.get(0);
                if (QUALIFIED.contains(clauses.get(i).get(0).lower())) return unsupported;
                // "with not overdue invoices" may ask for an invoice that is not overdue.
                if (negator.equals("not") && (gap.contains("with")
                        || gap.stream().noneMatch(Set.of("and", "but", "who", "that", "are", "is")::contains))) return unsupported;
                if (gap.contains("or") || gap.contains("nor") || openNeither) return unclear;
                // A negation inside a negation ("without an invoice that has no payment") is about records, not subjects.
                if (i > 1 && !gap.contains("and") && !gap.contains("but")) return previous ? unsupported : unclear;
                openNeither = negator.equals("neither");
                neitherList = openNeither;
                negated = true;
            } else if (core.equals(List.of("nor"))) {
                if (!previous) return unsupported;
                openNeither = false;
                negated = true;
            } else if (previous && core.equals(List.of("or"))) {
                if (neitherList) return unclear;
                negated = true;
                alternative = true;
            } else {
                if (gap.contains("or") || gap.contains("nor")) badOr = true;
                if (openNeither) return unclear;
                boolean resumes = gap.contains("but") || (gap.contains("and")
                        && gap.stream().anyMatch(Set.of("with", "have", "has", "had", "who", "are", "is")::contains));
                if (previous && !resumes) return unclear;
                negated = false;
                neitherList = false;
            }
            if (negated) excluded.add(clauses.get(i).get(0).start());
            previous = negated;
        }
        // A negator before the subject or after the last condition excludes nothing that can be named.
        long written = all.stream().filter(t -> EXCLUDERS.contains(t.lower()) || t.lower().equals("nor")).count();
        if (written != used || excluded.isEmpty()) return unsupported;
        if (badOr) return unsupported;
        if (openNeither) return unclear;
        return new Exclusions(new Segments(segments.clauses(), segments.disjunctive() && !alternative), Set.copyOf(excluded), null, null);
    }

    public static IntentComposition.Requirement requirement(String id, String intent, List<Token> tokens, List<String> dependsOn) {
        int start = tokens.get(0).start(), end = tokens.get(tokens.size() - 1).end();
        return new IntentComposition.Requirement(id, intent.substring(start, end), start, end, List.copyOf(dependsOn));
    }
}

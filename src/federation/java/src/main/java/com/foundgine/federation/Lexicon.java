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
        var tokens = tokens(intent);
        var clauses = new ArrayList<List<Token>>();
        var current = new ArrayList<Token>();
        boolean disjunctive = false;
        Token previous = null;
        for (var t : tokens) {
            boolean punctuation = previous != null && PUNCTUATION.matcher(intent.substring(previous.end(), t.start())).find();
            if (punctuation || SEPARATORS.contains(t.lower())) {
                if (!current.isEmpty()) clauses.add(List.copyOf(current));
                current.clear();
            }
            if (t.lower().equals("or")) disjunctive = true;
            if (!SEPARATORS.contains(t.lower()) && !(current.isEmpty() && FILLER.contains(t.lower()))) current.add(t);
            previous = t;
        }
        if (!current.isEmpty()) clauses.add(List.copyOf(current));
        return new Segments(List.copyOf(clauses), disjunctive);
    }

    public static IntentComposition.Requirement requirement(String id, String intent, List<Token> tokens, List<String> dependsOn) {
        int start = tokens.get(0).start(), end = tokens.get(tokens.size() - 1).end();
        return new IntentComposition.Requirement(id, intent.substring(start, end), start, end, List.copyOf(dependsOn));
    }
}

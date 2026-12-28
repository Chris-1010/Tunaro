package com.ca.tunaro.search;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Text normalisation shared by the search index and the Spotify cache: lower case,
 * accents stripped, apostrophes dropped (so "dont" finds "Don't"), and words split on
 * anything that is not a letter or digit.
 */
public final class SearchText {
    private SearchText() {}

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern APOSTROPHES = Pattern.compile("['‘’ʼ`´]");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{Nd}]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final String[] NO_WORDS = new String[0];

    /** Lower-cased, accent-free form of {@code text}; null becomes "". Spacing is collapsed. */
    public static String normalise(String text) {
        if (text == null || text.isEmpty()) return "";
        String decomposed = Normalizer.normalize(text, Normalizer.Form.NFD);
        String stripped = COMBINING_MARKS.matcher(decomposed).replaceAll("");
        stripped = APOSTROPHES.matcher(stripped).replaceAll("");
        return WHITESPACE.matcher(stripped.toLowerCase(Locale.ROOT)).replaceAll(" ").trim();
    }

    /** Normalised words of {@code text}, split on non-alphanumeric characters. */
    public static String[] words(String text) {
        String norm = normalise(text);
        if (norm.isEmpty()) return NO_WORDS;
        List<String> out = new ArrayList<>();
        for (String w : NON_WORD.split(norm)) {
            if (!w.isEmpty()) out.add(w);
        }
        return out.toArray(NO_WORDS);
    }

    /**
     * Query tokens: whitespace-separated, normalised, with punctuation removed the same
     * way as {@link #words} so "AC/DC" yields "ac" and "dc".
     */
    public static String[] queryTokens(String query) {
        return words(query);
    }

    /** Title-comparable form: normalised words joined by single spaces. */
    public static String joinedWords(String text) {
        return String.join(" ", words(text));
    }
}

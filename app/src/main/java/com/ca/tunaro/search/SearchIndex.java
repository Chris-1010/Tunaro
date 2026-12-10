package com.ca.tunaro.search;

import com.ca.tunaro.models.SongModel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * In-memory index of known songs (search tiers 1 and 2). Build it off the main thread
 * (see {@code DatabaseHelper#loadSearchEntries}); {@link #search} is cheap enough to run on
 * every keystroke. Reads are lock-free: writers swap in a fresh snapshot array.
 */
public final class SearchIndex {

    private volatile SearchEntry[] entries;
    private final Map<String, Integer> positionByUri = new java.util.HashMap<>();

    public SearchIndex(Collection<SearchEntry> source) {
        Map<String, SearchEntry> byUri = new LinkedHashMap<>();
        for (SearchEntry e : source) byUri.put(e.getUri(), e);
        this.entries = byUri.values().toArray(new SearchEntry[0]);
        for (int i = 0; i < entries.length; i++) positionByUri.put(entries[i].getUri(), i);
    }

    public static SearchIndex empty() {
        return new SearchIndex(Collections.<SearchEntry>emptyList());
    }

    public int size() { return entries.length; }

    /** Entry for {@code uri}, or null when the song is not known. */
    public synchronized SearchEntry get(String uri) {
        Integer pos = positionByUri.get(uri);
        return pos != null ? entries[pos] : null;
    }

    public boolean contains(String uri) { return get(uri) != null; }

    /** Adds or replaces the entry for its URI. Searches already running keep their snapshot. */
    public synchronized void put(SearchEntry entry) {
        Integer pos = positionByUri.get(entry.getUri());
        SearchEntry[] next;
        if (pos != null) {
            next = entries.clone();
            next[pos] = entry;
        } else {
            next = java.util.Arrays.copyOf(entries, entries.length + 1);
            next[entries.length] = entry;
            positionByUri.put(entry.getUri(), entries.length);
        }
        entries = next;
    }

    /**
     * Records {@code song} as known (tier 2) unless the index already holds it. Returns the
     * entry now held for the song.
     */
    public synchronized SearchEntry markKnown(SongModel song) {
        SearchEntry existing = get(song.getId());
        if (existing != null) return existing;
        SearchEntry entry = SearchEntry.bare(song);
        put(entry);
        return entry;
    }

    /**
     * Local results for {@code query}.
     * <ul>
     *   <li>Blank query, no chip: empty.</li>
     *   <li>Blank query with a chip: songs passing the chips, most recently annotated first:
     *       by latest note when Details is on (newest snippet breaks ties), otherwise by
     *       newest snippet.</li>
     *   <li>Otherwise every query token must prefix a word of the title, an artist or the
     *       album. Order: title matches before artist/album-only matches, then tier, then
     *       match strength, latest listen, title.</li>
     * </ul>
     * Chips combine with AND: {@code requireNotes} keeps songs with notes,
     * {@code requireSnippets} songs with snippets.
     */
    public List<SearchResult> search(String query, boolean requireNotes, boolean requireSnippets) {
        SearchEntry[] snapshot = entries;
        String[] tokens = SearchText.queryTokens(query);
        List<SearchResult> out = new ArrayList<>();

        if (tokens.length == 0) {
            if (!requireNotes && !requireSnippets) return out;
            for (SearchEntry e : snapshot) {
                if (passesChips(e, requireNotes, requireSnippets)) {
                    out.add(new SearchResult(e, SearchResult.MatchClass.NONE, 0));
                }
            }
            Collections.sort(out, requireNotes ? NOTED_ORDER : SNIPPET_ORDER);
            return out;
        }

        String phrase = String.join(" ", tokens);
        for (SearchEntry e : snapshot) {
            if (!passesChips(e, requireNotes, requireSnippets)) continue;
            int titleHits = 0;
            boolean all = true;
            for (String token : tokens) {
                if (anyPrefix(e.titleWords, token)) {
                    titleHits++;
                } else if (!anyPrefix(e.otherWords, token)) {
                    all = false;
                    break;
                }
            }
            if (!all) continue;
            if (titleHits == 0) {
                out.add(new SearchResult(e, SearchResult.MatchClass.OTHER, STRENGTH_OTHER));
            } else {
                out.add(new SearchResult(e, SearchResult.MatchClass.TITLE,
                        titleStrength(e.titleJoined, phrase, titleHits == tokens.length)));
            }
        }
        Collections.sort(out, QUERY_ORDER);
        return out;
    }

    static final int STRENGTH_TITLE_STARTS = 0;
    static final int STRENGTH_TITLE_WORD_STARTS = 1;
    static final int STRENGTH_TITLE_ALL_TOKENS = 2;
    static final int STRENGTH_OTHER = 3;

    private static int titleStrength(String titleJoined, String phrase, boolean allInTitle) {
        if (titleJoined.startsWith(phrase)) return STRENGTH_TITLE_STARTS;
        if (titleJoined.contains(" " + phrase)) return STRENGTH_TITLE_WORD_STARTS;
        return allInTitle ? STRENGTH_TITLE_ALL_TOKENS : STRENGTH_OTHER;
    }

    private static boolean anyPrefix(String[] words, String token) {
        for (String w : words) {
            if (w.startsWith(token)) return true;
        }
        return false;
    }

    private static boolean passesChips(SearchEntry e, boolean notes, boolean snippets) {
        return (!notes || e.hasNotes()) && (!snippets || e.hasSnippets());
    }

    private static final Comparator<SearchResult> TIEBREAK = (a, b) -> {
        int c = PlaylistMembership.compareDesc(a.getLastListenedAt(), b.getLastListenedAt());
        if (c != 0) return c;
        c = a.getEntry().sortTitle.compareTo(b.getEntry().sortTitle);
        if (c != 0) return c;
        return a.getUri().compareTo(b.getUri());
    };

    static final Comparator<SearchResult> QUERY_ORDER = (a, b) -> {
        int c = a.getMatchClass().compareTo(b.getMatchClass());
        if (c != 0) return c;
        c = Integer.compare(a.getTier(), b.getTier());
        if (c != 0) return c;
        c = Integer.compare(a.strength, b.strength);
        if (c != 0) return c;
        return TIEBREAK.compare(a, b);
    };

    /** Details chip on (alone or with Snippet): latest note first, then newest snippet. */
    static final Comparator<SearchResult> NOTED_ORDER = (a, b) -> {
        int c = PlaylistMembership.compareDesc(a.getEntry().getAnnotatedAt(), b.getEntry().getAnnotatedAt());
        if (c != 0) return c;
        c = PlaylistMembership.compareDesc(a.getEntry().getLatestSnippetId(), b.getEntry().getLatestSnippetId());
        if (c != 0) return c;
        return TIEBREAK.compare(a, b);
    };

    /** Snippet chip alone: most recently added snippet first. */
    static final Comparator<SearchResult> SNIPPET_ORDER = (a, b) -> {
        int c = PlaylistMembership.compareDesc(a.getEntry().getLatestSnippetId(), b.getEntry().getLatestSnippetId());
        if (c != 0) return c;
        return TIEBREAK.compare(a, b);
    };
}

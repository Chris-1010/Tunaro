package com.ca.tunaro.adapters;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListUpdateCallback;

import com.ca.tunaro.models.SongModel;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Playlists can hold the same URI more than once (added twice, or two versions relinked to one
 * playable track). Replays the dispatched updates over the old list and checks they produce the
 * new list, the invariant RecyclerView relies on.
 */
public class SongListDiffDuplicatesTest {

    private static SongModel song(String id) {
        return new SongModel(id, id, "Artist", 1000, "spotify:track:" + id,
                "https://img/" + id, 50, "Album", "2020-01-01");
    }

    /** Applies updates to a list of URIs; inserted slots take the new list's URI afterwards. */
    private static final class Replay implements ListUpdateCallback {
        final List<String> items;
        Replay(List<SongModel> old) {
            items = new ArrayList<>();
            for (SongModel s : old) items.add(s.getUri());
        }
        @Override public void onInserted(int position, int count) {
            assertTrue("insert at " + position + " of " + items.size(), position <= items.size());
            for (int i = 0; i < count; i++) items.add(position, null);
        }
        @Override public void onRemoved(int position, int count) {
            assertTrue("remove " + position + "+" + count + " of " + items.size(), position + count <= items.size());
            for (int i = 0; i < count; i++) items.remove(position);
        }
        @Override public void onMoved(int from, int to) {
            assertTrue(from < items.size() && to < items.size());
            items.add(to, items.remove(from));
        }
        @Override public void onChanged(int position, int count, @Nullable Object payload) {
            assertTrue(position + count <= items.size());
        }
    }

    private static void assertReplays(List<SongModel> old, List<SongModel> next, boolean moves) {
        Replay replay = new Replay(old);
        DiffUtil.calculateDiff(new SongListDiff(old, next), moves).dispatchUpdatesTo(replay);
        assertEquals(next.size(), replay.items.size());
        for (int i = 0; i < next.size(); i++) {
            String kept = replay.items.get(i);
            if (kept != null) assertEquals("row " + i, next.get(i).getUri(), kept);
        }
    }

    @Test
    public void shuffledListsWithDuplicatesReplayCorrectly() {
        SongModel a = song("a"), b = song("b"), c = song("c"), d = song("d"), e = song("e");
        List<SongModel> base = Arrays.asList(a, b, c, d, d, c, e, e, a);
        Random random = new Random(42);
        for (int round = 0; round < 2000; round++) {
            List<SongModel> old = new ArrayList<>(base);
            List<SongModel> next = new ArrayList<>(base);
            Collections.shuffle(old, random);
            Collections.shuffle(next, random);
            assertReplays(old, next, true);
            assertReplays(old, next, false);
        }
    }
}

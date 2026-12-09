package com.ca.tunaro.search;

import android.content.Context;
import android.util.Log;

import com.ca.tunaro.database.DatabaseHelper;
import com.ca.tunaro.models.SongModel;
import com.ca.tunaro.utils.AppExecutors;

import java.util.concurrent.Executor;

import se.michaelthelin.spotify.model_objects.specification.Track;

/**
 * Makes a tier 3 result a known song once the user interacts with it (opens it in
 * SongView, plays, queues or annotates it). The in-memory index is updated straight
 * away, so the song ranks as tier 2 on the next keystroke; the database write runs on
 * the IO executor. Displayed-only results are never passed here and stay ephemeral.
 */
public final class KnownSongRecorder {

    private static final String TAG = "KnownSongRecorder";

    /** The database write, abstracted for tests. */
    public interface SongStore {
        void storeTrack(Track track, SongModel song);
    }

    private final SongStore store;
    private final Executor io;

    public KnownSongRecorder(SongStore store, Executor io) {
        this.store = store;
        this.io = io;
    }

    /** Recorder writing through {@link DatabaseHelper#upsertFullTrack} on {@link AppExecutors#io()}. */
    public static KnownSongRecorder forApp(Context context) {
        DatabaseHelper db = DatabaseHelper.getInstance(context.getApplicationContext());
        return new KnownSongRecorder(db::upsertFullTrack, AppExecutors.io());
    }

    /**
     * Records {@code result} as known if it is a tier 3 row; local rows are already known
     * and are left alone. Returns true when a tier 3 song was recorded. Safe to call more
     * than once for the same result.
     *
     * @param index the live search index, or null when none is loaded
     */
    public boolean recordInteraction(SearchResult result, SearchIndex index) {
        if (result == null || !result.isSpotify()) return false;
        final SongModel song = result.getSong();
        final Track track = result.getTrack();
        if (index != null) index.markKnown(song);
        io.execute(() -> {
            try {
                store.storeTrack(track, song);
            } catch (RuntimeException e) {
                Log.w(TAG, "Failed to store " + song.getId(), e);
            }
        });
        return true;
    }
}

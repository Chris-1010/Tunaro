package com.ca.tunaro.utils;

import com.ca.tunaro.models.PlaylistModel;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 This file is to be able to pass over an instance of PlaylistModel when clicking on a playlist in the playFragment to start a new PlaylistView activity
 */
public class SelectedPlaylistHolder {
    private static SelectedPlaylistHolder instance;
    private PlaylistModel selectedPlaylist;

    // Recently opened playlists by id. A PlaylistView that Android destroys in the background
    // saves only its playlist id (the model, with its song list, is too large for saved state)
    // and looks itself up here when recreated. In-memory only: after a real process death
    // BaseActivity.checkForRecovery() restarts from the splash anyway.
    private static final int MAX_RECENT = 10;
    private final Map<String, PlaylistModel> recentById = new LinkedHashMap<String, PlaylistModel>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, PlaylistModel> eldest) {
            return size() > MAX_RECENT;
        }
    };

    private SelectedPlaylistHolder() {}

    public static synchronized SelectedPlaylistHolder getInstance() {
        if (instance == null) {
            instance = new SelectedPlaylistHolder();
        }
        return instance;
    }

    public synchronized void setSelectedPlaylist(PlaylistModel playlist) {
        this.selectedPlaylist = playlist;
        if (playlist != null && playlist.getId() != null) {
            recentById.put(playlist.getId(), playlist);
        }
    }

    /** A playlist opened earlier in this process, or null. */
    public synchronized PlaylistModel getRecentPlaylist(String id) {
        return id != null ? recentById.get(id) : null;
    }

    public PlaylistModel getSelectedPlaylist() {
        return selectedPlaylist;
    }

    public void clearSelectedPlaylist() {
        selectedPlaylist = null;
    }
}
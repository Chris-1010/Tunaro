package com.ca.tunaro.managers;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.ca.tunaro.R;
import com.ca.tunaro.models.SongModel;
import com.ca.tunaro.database.DatabaseHelper;
import com.ca.tunaro.models.SongSnippet;
import com.ca.tunaro.services.PlaybackService;
import com.ca.tunaro.utils.DeviceChecker;
import com.ca.tunaro.utils.DeviceSelection;
import com.ca.tunaro.utils.PlaybackDevices;
import com.ca.tunaro.utils.SongCache;
import com.ca.tunaro.utils.UiFeedback;
import com.spotify.android.appremote.api.ConnectionParams;
import com.spotify.android.appremote.api.Connector;
import com.spotify.android.appremote.api.SpotifyAppRemote;
import com.spotify.android.appremote.api.error.UserNotAuthorizedException;
import com.spotify.protocol.types.PlayerState;
import com.spotify.protocol.types.Track;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public class PlaybackManager {
    private static final String TAG = "PlaybackManager";
    private static PlaybackManager instance;

    private Context applicationContext;

    // Spotify connection params
    private String clientId;
    private String redirectUri;
    private SpotifyAppRemote spotifyAppRemote;

    // Current playback state
    private SongModel currentSong;
    private boolean isPlaying = false;
    private boolean isConnecting = false;
    private boolean isConnected = false;

    // Connection retry / watchdog
    private static final int MAX_CONNECT_RETRIES = 3;
    private static final long CONNECT_TIMEOUT_MS = 12000; // give up on a single attempt after this
    private int connectRetryCount = 0;
    private final Handler connectHandler = new Handler(Looper.getMainLooper());
    private Runnable connectTimeoutRunnable;

    // Seeking state
    private long currentPositionMs = 0;
    private long durationMs = 0;
    private final Handler positionHandler = new Handler(Looper.getMainLooper());
    // Spotify is asked for the real position at SYNC_INTERVAL_MS; between syncs the
    // position is interpolated locally so the seekbar still moves every UI_TICK_MS.
    // Ticks only run while a Tunaro screen is visible (visibleUiCount > 0).
    private static final long UI_TICK_MS = 250;
    private static final long SYNC_INTERVAL_MS = 1000;
    private final PlaybackClock clock = new PlaybackClock();
    private long lastSyncRequestMs = 0;
    private int visibleUiCount = 0;
    private final Runnable positionUpdateRunnable = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.elapsedRealtime();
            if (now - lastSyncRequestMs >= SYNC_INTERVAL_MS) {
                lastSyncRequestMs = now;
                syncPlaybackPosition();
            }
            notifyPlaybackPositionChanged();
            positionHandler.postDelayed(this, UI_TICK_MS);
        }
    };
    // One-shot timer that takes a fresh position reading shortly before the end
    // of the song to drive auto-advance. Runs whether or not the UI is visible.
    private final Runnable endOfSongCheckRunnable = this::checkEndOfSong;
    private boolean isTrackingPosition = false;

    // Track Listening
    private boolean isTrackingListen = false;
    private final long LISTEN_THRESHOLD_MS = 10000; // fallback when duration unknown
    private String currentListenTrackId = null;
    private boolean hasRecordedListen = false;
    private final Handler listenHandler = new Handler(Looper.getMainLooper());
    private Runnable listenRunnable;

    // All queue + history + navigation state lives in the pure PlaybackModel:
    //  - Primary Queue: songs the user explicitly added (swipe-to-queue), FIFO.
    //  - Secondary Queue + Anchor: the playlist flow seeded by tapping a song.
    //  - Play History + Navigation Cursor: the source of truth for Previous/Next.
    // PlaybackManager translates the model's navigation decisions into Spotify
    // calls. See docs/adr/0001-cursor-based-prev-next-navigation.md.
    private final PlaybackModel<SongModel> model = new PlaybackModel<>();
    // Why the next confirmed track change started playing. Consumed by the
    // centralized history recorder in processPlayerState; defaults to FRESH so an
    // unsolicited Spotify recommendation track joins the timeline as a new play.
    private PlaybackModel.PlayReason pendingReason = PlaybackModel.PlayReason.FRESH;
    // URI of the last track recorded into Play History, so the recorder fires once
    // per real track change regardless of optimistic currentSong updates.
    private String lastRecordedUri = null;
    // URI of the track Tunaro last asked Spotify to play (after the device gate), so the
    // recorder can add it to Play History without waiting for a device check.
    private String tunaroStartedUri = null;
    // Guard: only fire an auto-advance once per song-end
    private boolean queueAdvancePending = false;
    // The delayed end-of-song advance, held so a manual transition or disconnect can drop it
    // instead of letting it fire a second skip.
    private final Runnable autoAdvanceRunnable = this::advance;
    // Bumped whenever a pending advance is cancelled, so an in-flight pre-advance device
    // check can tell its advance was dropped while it waited for the Web API.
    private int advanceGeneration = 0;
    // URI of the track whose end-of-song intercept was skipped because a non-selected
    // device was playing; stops the end check re-querying the device for the same song.
    private String dormantEndUri = null;
    // Timestamp of last advance — suppress end-of-song check for 3s after an advance
    // to avoid Spotify returning stale position data for the newly-started track.
    private long lastAdvanceTimeMs = 0;

    //#region Selected-device gating (docs/plans/playback-devices.md §3-4)
    // While a non-selected Spotify Connect device is the active one, the queue is dormant:
    // nothing is popped, end-of-song is not intercepted and Play History is not appended.
    // Starts active; a failed or inconclusive check keeps the last known answer.
    private static final long DEVICE_UI_CHECK_INTERVAL_MS = 5000;
    private static final long PRE_ADVANCE_CHECK_TIMEOUT_MS = 2500;
    private boolean queueDormant = false;
    private Boolean lastKnownDormant = null;
    private String activeDeviceName = null;
    private long lastDeviceCheckMs = -DEVICE_UI_CHECK_INTERVAL_MS;
    // Gives Spotify a moment to make this phone the active device after a transfer,
    // before App Remote is asked to play.
    private static final long TRANSFER_SETTLE_MS = 500;
    // Only the latest "play from Tunaro" request may play once its device check returns.
    private int playRequestGeneration = 0;
    //#endregion

    //#region Playback-session lifetime anchor (ADR-0002)
    // PlaybackService is a foreground service that keeps the process alive for the
    // duration of a playback session, so this playback brain keeps running while
    // backgrounded (the real fix for process death). PlaybackManager owns the
    // session lifecycle: it starts the service when a track is confirmed playing
    // and stops it on a genuine session-end. No state moves into the service.
    private boolean sessionActive = false;
    // A brief pause keeps the session alive and resumable; a long idle pause is
    // treated as a session end, since a paused session steers nothing and no longer
    // justifies pinning the process.
    private static final long PAUSED_SESSION_TIMEOUT_MS = 30 * 60 * 1000L;
    private final Handler sessionHandler = new Handler(Looper.getMainLooper());
    private Runnable pausedTimeoutRunnable;
    //#endregion

    //#region Snippet Playback Fields
    // The behaviour applied when a snippet's end-timer fires. Transient: held in
    // memory for the live session only, never persisted. See ADR 0001.
    public enum SnippetEndMode { STOP, LOOP, DETACH }

    // The persisted default mode a snippet starts in (set in SettingsActivity).
    public static final String PREFS_NAME = "TunaroPrefs";
    public static final String PREF_SNIPPET_DEFAULT_MODE = "snippet_default_end_mode";

    private boolean isSnippetMode = false;
    private boolean isSnippetPlaying = false;
    private SongSnippet currentSnippet;
    private SnippetEndMode snippetEndMode = SnippetEndMode.STOP;
    private final Handler snippetHandler = new Handler(Looper.getMainLooper());
    private Runnable snippetEndRunnable;
    private int activeSnippetTimers = 0;
    // Wall-clock bookkeeping so the end-timer can be paused with the song and
    // resumed from the time that was left, instead of firing while paused.
    private long snippetTimerDueAtMs = 0;   // when the pending timer would fire
    private long snippetTimerRemainingMs = 0; // time left while paused; 0 = running
    //#endregion

    // Listeners
    // Copy-on-write so a listener that adds/removes itself during a callback
    // can't break the fan-out with a ConcurrentModificationException.
    private final List<PlaybackListener> listeners = new CopyOnWriteArrayList<>();

    // Single background thread for DB work triggered by Spotify callbacks. One
    // thread keeps writes in submission order (song upsert before its listen)
    // and serializes the listen check-then-insert.
    private final ExecutorService dbExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PlaybackDb");
        t.setDaemon(true);
        return t;
    });
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public interface PlaybackListener {
        void onPlaybackStateChanged(boolean isPlaying, SongModel currentSong);

        void onConnectionStateChanged(boolean isConnected);

        void onPlaybackPositionChanged(long positionMs, long durationMs);

        // Called when Spotify reports the App-Remote authorization has lapsed and
        // the user must re-complete the consent flow. Default no-op so listeners
        // that don't handle re-auth need no changes.
        default void onAuthorizationRequired() {}

        // Called when the queue turns dormant (a non-selected device is playing) or active
        // again, and when the active device changes while dormant. Also sent on addListener.
        default void onQueueDormancyChanged(boolean dormant, @Nullable String activeDeviceName) {}
    }

    private PlaybackManager() {
    }

    public static synchronized PlaybackManager getInstance() {
        if (instance == null) {
            instance = new PlaybackManager();
        }
        return instance;
    }

    public void initialize(Context context, String clientId, String redirectUri) {
        this.applicationContext = context.getApplicationContext();
        this.clientId = clientId;
        this.redirectUri = redirectUri;
    }

    public void connectSpotify(Context context, Runnable onSuccess) {
        // Fresh user-initiated connection: reset the retry counter.
        connectRetryCount = 0;
        attemptConnect(onSuccess);
    }

    private void attemptConnect(Runnable onSuccess) {
        // Already connected, just run the success callback
        if (isConnected && spotifyAppRemote != null && spotifyAppRemote.isConnected()) {
            Log.d(TAG, "Already connected to Spotify remote");
            cancelConnectTimeout();
            isConnecting = false;
            if (onSuccess != null) onSuccess.run();
            return;
        }

        // Avoid multiple connection attempts while one is genuinely in progress.
        // A watchdog (cancelConnectTimeout/connectTimeoutRunnable) guarantees this
        // flag can never stay stuck true forever, which previously deadlocked all
        // future connection attempts after the app sat idle.
        if (isConnecting) {
            Log.d(TAG, "Connection attempt already in progress, ignoring request");
            return;
        }

        // Disconnect first if there's a stale connection
        if (spotifyAppRemote != null) {
            Log.d(TAG, "Disconnecting previous remote connection before reconnecting");
            SpotifyAppRemote.disconnect(spotifyAppRemote);
            spotifyAppRemote = null;
        }

        if (applicationContext == null) {
            Log.e(TAG, "Cannot connect: PlaybackManager not initialized with a context");
            return;
        }

        isConnecting = true;
        isConnected = false;
        startConnectTimeout(onSuccess);

        ConnectionParams connectionParams = new ConnectionParams.Builder(clientId)
                .setRedirectUri(redirectUri)
                .showAuthView(true)
                .build();

        Log.d(TAG, "Attempting to connect to Spotify remote (attempt " + (connectRetryCount + 1) + "/" + (MAX_CONNECT_RETRIES + 1) + ")");
        // Always connect via the application context so a destroyed Activity can't
        // leave the binding in a broken state.
        SpotifyAppRemote.connect(applicationContext, connectionParams, new Connector.ConnectionListener() {
            @Override
            public void onConnected(SpotifyAppRemote spotifyAppRemote) {
                cancelConnectTimeout();
                PlaybackManager.this.spotifyAppRemote = spotifyAppRemote;
                isConnected = true;
                isConnecting = false;
                connectRetryCount = 0;

                // Subscribe to player state to monitor playback
                subscribeToPlayerState();

                // Notify listeners
                notifyConnectionStateChanged();

                // Run success callback if provided
                if (onSuccess != null) {
                    onSuccess.run();
                }

                Log.d(TAG, "Connected to Spotify remote");
            }

            @Override
            public void onFailure(Throwable throwable) {
                cancelConnectTimeout();
                isConnected = false;
                isConnecting = false;
                spotifyAppRemote = null;

                Log.w(TAG, "Spotify remote connection failed: " + throwable.getMessage(), throwable);
                notifyConnectionStateChanged();

                // A UserNotAuthorized failure means the App-Remote grant has lapsed
                // (e.g. expired or the Spotify app was re-logged). Retrying just fails
                // identically until the user re-completes the consent flow, so skip the
                // backoff loop and signal the UI to re-authorize instead.
                if (throwable instanceof UserNotAuthorizedException) {
                    connectRetryCount = 0;
                    Log.w(TAG, "Spotify App-Remote authorization required; requesting re-auth");
                    notifyAuthorizationRequired();
                    return;
                }

                scheduleRetryOrGiveUp(onSuccess);
            }
        });
    }

    // Watchdog: if a connection attempt neither succeeds nor fails within the
    // timeout, treat it as a failure so isConnecting can never stay stuck.
    private void startConnectTimeout(Runnable onSuccess) {
        cancelConnectTimeout();
        connectTimeoutRunnable = () -> {
            if (isConnecting) {
                Log.w(TAG, "Connection attempt timed out after " + CONNECT_TIMEOUT_MS + "ms");
                isConnecting = false;
                if (spotifyAppRemote != null) {
                    SpotifyAppRemote.disconnect(spotifyAppRemote);
                    spotifyAppRemote = null;
                }
                isConnected = false;
                scheduleRetryOrGiveUp(onSuccess);
            }
        };
        connectHandler.postDelayed(connectTimeoutRunnable, CONNECT_TIMEOUT_MS);
    }

    private void cancelConnectTimeout() {
        if (connectTimeoutRunnable != null) {
            connectHandler.removeCallbacks(connectTimeoutRunnable);
            connectTimeoutRunnable = null;
        }
    }

    private void scheduleRetryOrGiveUp(Runnable onSuccess) {
        if (connectRetryCount < MAX_CONNECT_RETRIES) {
            connectRetryCount++;
            // Exponential-ish backoff: 1s, 2s, 4s. Gives the Spotify app time to
            // wake up instead of hammering it synchronously.
            long backoff = 1000L * (1L << (connectRetryCount - 1));
            Log.d(TAG, "Retrying Spotify connection in " + backoff + "ms (retry " + connectRetryCount + "/" + MAX_CONNECT_RETRIES + ")");
            connectHandler.postDelayed(() -> attemptConnect(onSuccess), backoff);
        } else {
            connectRetryCount = 0;
            Log.e(TAG, "Failed to connect to Spotify after " + (MAX_CONNECT_RETRIES + 1) + " attempts");
            showMessage("Couldn't connect to Spotify. Make sure Spotify is open, then try again.");
            notifyConnectionStateChanged();
        }
    }

    private void subscribeToPlayerState() {
        if (spotifyAppRemote != null) {
            spotifyAppRemote.getPlayerApi()
                    .subscribeToPlayerState()
                    .setEventCallback(this::processPlayerState);
        }
    }

    private void processPlayerState(PlayerState playerState) {
        Track remoteTrack = playerState.track;

        if (remoteTrack != null) {
            String[] artistNames = new String[remoteTrack.artists.size()];
            for (int i = 0; i < remoteTrack.artists.size(); i++) {
                artistNames[i] = remoteTrack.artists.get(i).name;
            }

            boolean trackChanged = false;
            if (currentSong == null || !remoteTrack.uri.equals(currentSong.getUri())) {
                currentSong = createSongModelFromRemoteTrack(remoteTrack, remoteTrack.uri, artistNames);
                trackChanged = true;
                dormantEndUri = null;
                if (applicationContext != null) {
                    final SongModel songToStore = currentSong;
                    final DatabaseHelper db = DatabaseHelper.getInstance(applicationContext);
                    dbExecutor.execute(() -> db.upsertSong(songToStore));
                }
            }

            // Centralized Play History recording (ADR-0001): every track change —
            // app-initiated or a Spotify recommendation — is recorded here. Keyed
            // on its own lastRecordedUri (not currentSong) so an optimistic
            // currentSong set by playSong() can't suppress it. The pending reason
            // distinguishes a fresh play from a navigation replay; it resets to
            // FRESH so the next unsolicited change (e.g. autoplay) records.
            //
            // Only plays on a selected device join Play History. A track Tunaro itself
            // started passed the device gate, so it records at once (navigation relies on
            // the cursor moving promptly); any other change waits for the device check.
            boolean deviceChecked = false;
            if (!remoteTrack.uri.equals(lastRecordedUri)) {
                final String uri = remoteTrack.uri;
                lastRecordedUri = uri;
                final PlaybackModel.PlayReason reason = pendingReason;
                pendingReason = PlaybackModel.PlayReason.FRESH;
                final SongModel confirmed = currentSong;
                boolean fromTunaro = uri.equals(tunaroStartedUri);
                tunaroStartedUri = null;
                if (fromTunaro) {
                    model.onTrackConfirmed(confirmed, reason);
                } else {
                    deviceChecked = true;
                    checkDevice(dormant -> {
                        if (!uri.equals(lastRecordedUri)) return; // superseded by a newer track
                        if (dormant) {
                            Log.d(TAG, "Not adding '" + confirmed.getName() + "' to Play History: non-selected device");
                        } else {
                            model.onTrackConfirmed(confirmed, reason);
                        }
                    });
                }
            }
            if (trackChanged && !deviceChecked) {
                checkDevice(null);
                deviceChecked = true;
            }

            // Set duration before listen tracking starts: the listen threshold
            // is a third of the track duration, so it must reflect the new track.
            currentPositionMs = playerState.playbackPosition;
            durationMs = remoteTrack.duration;
            clock.sync(currentPositionMs, durationMs, !playerState.isPaused,
                    SystemClock.elapsedRealtime());
            scheduleEndOfSongCheck();

            handleListenTracking(currentSong.getId(), !playerState.isPaused);

            // Update playing state
            boolean wasPlaying = isPlaying;
            isPlaying = !playerState.isPaused;

            // Session choke point (ADR-0002): a confirmed-playing state anchors the
            // process for the session; a pause keeps the anchor but arms the idle
            // timeout. This is the single place a session is started.
            updateSessionForState(isPlaying);

            // Notify if state or track changed
            if (wasPlaying != isPlaying || trackChanged) {
                notifyPlaybackStateChanged();
            }

            // Always notify position change when getting player state
            notifyPlaybackPositionChanged();

            // Keep the dormant flag fresh between track changes (e.g. a device switch
            // mid-song), throttled so frequent state events don't flood the Web API.
            if (!deviceChecked) {
                maybeCheckDevice();
            }

            // Update position tracking state when play state changes
            if (isPlaying && !isTrackingPosition) {
                startPositionTracking();
            } else if (!isPlaying && isTrackingPosition) {
                stopPositionTracking();
            }
        } else {
            // No track reported. This happens transiently during track transitions
            // (manual switch or queue auto-advance) as well as on a genuine stop.
            // The playback bar is never torn down here: a transient null would blank
            // the bar mid-transition, and on a real stop keeping the last song visible
            // (so it can be resumed) is better UX than an empty gap. The bar only
            // changes when a real track arrives to replace the current one.
            //
            // Tracking, however, should stop — there is no live track to poll.
            stopListenTracking();
            cancelEndOfSongCheck();
            clock.sync(clock.positionAt(SystemClock.elapsedRealtime()), durationMs, false,
                    SystemClock.elapsedRealtime());

            if (isPlaying) {
                isPlaying = false;
                // Keep currentSong; just reflect that nothing is actively playing so
                // the bar shows a resumable (paused) state.
                notifyPlaybackStateChanged();
            }

            if (isTrackingPosition) {
                stopPositionTracking();
            }

            // A null track is ambiguous (transient transition vs. genuine stop), so
            // the session is not torn down here; instead arm the idle timeout so a
            // real stop is eventually reaped without risking a mid-transition kill.
            updateSessionForState(false);
        }
    }

    // Helper method to create SongModel
    private SongModel createSongModelFromRemoteTrack(Track remoteTrack, String songId, String[] artistNames) {
        SongModel cachedSong = SongCache.getInstance(this.applicationContext).peekCachedSong(songId);
        if (cachedSong != null) {
            return cachedSong;
        }

        // Convert Spotify URI image format to web URL format
        String imageUrl = remoteTrack.imageUri.raw;
        if (imageUrl != null && imageUrl.startsWith("spotify:image:")) {
            // Extract the image ID (the part after the last colon)
            String imageId = imageUrl.substring(imageUrl.lastIndexOf(":") + 1);
            // Construct the proper web URL
            imageUrl = "https://i.scdn.co/image/" + imageId;
        }

        return new SongModel(
                songId,
                remoteTrack.name,
                artistNames,
                (int) remoteTrack.duration,
                remoteTrack.uri,
                imageUrl
        );
    }

    /**
     * Play a song chosen in Tunaro (tap, long-press). Goes through the device gate: when a
     * non-selected device is playing, playback moves to this phone first.
     */
    public void playSong(SongModel song) {
        if (song == null) return;
        playFromTunaro(() -> playFresh(song));
    }

    // Start a song on Spotify via App Remote, on whichever device is active.
    private void playOnSpotify(SongModel song) {
        if (spotifyAppRemote != null && isConnected) {
            tunaroStartedUri = song.getUri();
            // Starting a normal song leaves any active snippet: tear down snippet
            // state so listen-tracking, auto-advance and seekbar seeking all resume.
            if (isSnippetPlaying || isSnippetMode) {
                stopSnippetPlayback();
            }
            spotifyAppRemote.getPlayerApi().play(song.getUri())
                    .setResultCallback(empty -> {
                        currentSong = song;
                        isPlaying = true;
                        queueAdvancePending = false;
                        notifyPlaybackStateChanged();
                        Log.i(TAG, "Now playing: " + song.getName() + " by " + String.join(", ", song.getArtist()));
                    })
                    .setErrorCallback(throwable -> {
                        Log.e(TAG, "Error playing song: " + throwable.getMessage());
                        if (song.getUri().equals(tunaroStartedUri)) tunaroStartedUri = null;
                    });
        }
    }

    // Seed the secondary (playlist) queue from a tapped position and start
    // playing it. Leaves the primary (explicit) queue untouched, so explicit
    // adds survive switching playlists and still play next.
    public void playQueue(List<SongModel> songs, int startIndex) {
        if (songs == null || songs.isEmpty() || startIndex < 0 || startIndex >= songs.size())
            return;

        // Seed only once the device gate has cleared, so a failed transfer to this
        // phone leaves the queue untouched.
        playFromTunaro(() -> {
            SongModel start = model.seedSecondary(songs, startIndex);
            if (start == null) {
                Log.w(TAG, "playQueue: No playable songs in queue");
                queueAdvancePending = false;
                return;
            }

            Log.i(TAG, "Created secondary queue with " + songs.size() + " songs. Anchored at: " + start.getName());
            playFresh(start);
        });
    }

    public void skipToSong(SongModel song) {
        playFromTunaro(() -> {
            SongModel found = model.skipToSecondary(song);
            // Found in the playlist flow → anchor and play it; otherwise play
            // individually without touching the queue.
            playFresh(found != null ? found : song);
        });
    }

    public void clearQueue() {
        model.clearQueue();
        queueAdvancePending = false;
    }

    // Add a song to the primary (explicit) queue. With nothing playing, start it
    // immediately (through the device gate). No-op if the song is already current or
    // already queued. While dormant, "nothing playing" means the active device is
    // paused, since the model does not track what that device plays.
    public boolean addToQueue(SongModel song) {
        boolean nothingPlaying = queueDormant ? !isPlaying : model.getCurrentSong() == null;
        switch (model.addToQueue(song, nothingPlaying)) {
            case PLAY_NOW:
                Log.i(TAG, "addToQueue: nothing playing, starting '" + song.getName() + "'");
                playFromTunaro(() -> playFresh(song));
                return true;
            case ENQUEUED:
                Log.i(TAG, "addToQueue: '" + song.getName() + "' enqueued");
                return true;
            default:
                return false;
        }
    }

    // Remove a song from whichever queue holds it. The currently-playing song
    // cannot be removed; the Anchor is fixed up to stay anchored.
    public boolean removeFromQueue(SongModel song) {
        return model.removeFromQueue(song);
    }

    // True when the song is upcoming: queued in the primary queue, or ahead of
    // the anchor in the secondary (playlist) queue. The currently-playing song
    // is never "in queue".
    public boolean isInQueue(SongModel song) {
        return model.isInQueue(song);
    }

    public boolean hasActiveQueue() {
        return model.hasActiveQueue();
    }

    // The secondary (playlist) queue and its anchor, used by QueueLineDecoration
    // to draw the connecting line down upcoming playlist songs.
    public int getQueueIndex() {
        return model.getAnchor();
    }

    public List<SongModel> getQueue() {
        return model.getSecondaryQueue();
    }

    public void togglePlayPause() {
        if (spotifyAppRemote != null && isConnected) {
            maybeCheckDevice();
            if (isPlaying) {
                spotifyAppRemote.getPlayerApi().pause()
                        .setResultCallback(empty -> {
                            isPlaying = false;
                            // Hold the end-timer once the pause has actually taken effect,
                            // so it can't fire while paused; resuming continues from the
                            // time that was left.
                            if (isSnippetMode) {
                                holdSnippetEndTimer();
                            }
                            notifyPlaybackStateChanged();
                        });
            } else {
                spotifyAppRemote.getPlayerApi().resume()
                        .setResultCallback(empty -> {
                            isPlaying = true;
                            if (isSnippetMode) {
                                resumeSnippetEndTimer();
                            }
                            notifyPlaybackStateChanged();
                        });
            }
        }
    }

    //#region Selected-device detection

    /** True while a non-selected device is playing and the Tunaro queue is on hold. */
    public boolean isQueueDormant() {
        return queueDormant;
    }

    /** Name of the active Spotify Connect device from the last check, or null if unknown. */
    @Nullable
    public String getActiveDeviceName() {
        return activeDeviceName;
    }

    /** Re-checks the active device now (e.g. at launch or after a manual transfer). */
    public void refreshDeviceState() {
        mainHandler.post(() -> checkDevice(null));
    }

    // Throttled check driven by player-state events.
    private void maybeCheckDevice() {
        if (SystemClock.elapsedRealtime() - lastDeviceCheckMs >= DEVICE_UI_CHECK_INTERVAL_MS) {
            checkDevice(null);
        }
    }

    // Query the active device and update the dormant flag. {@code onDone} (main thread)
    // receives the resulting dormancy; a failed check falls back to the last known state,
    // else active.
    private void checkDevice(@Nullable Consumer<Boolean> onDone) {
        lastDeviceCheckMs = SystemClock.elapsedRealtime();
        if (applicationContext == null) {
            if (onDone != null) onDone.accept(queueDormant);
            return;
        }
        DeviceChecker.check(applicationContext, result -> {
            applyDeviceResult(result);
            if (onDone != null) onDone.accept(queueDormant);
        });
    }

    private void applyDeviceResult(@Nullable DeviceChecker.Result result) {
        DeviceSelection.ActiveState state = result != null ? result.state : null;
        boolean dormant = DeviceSelection.isDormant(state, lastKnownDormant);
        if (state != null && state != DeviceSelection.ActiveState.UNKNOWN) {
            lastKnownDormant = dormant;
        }
        setQueueDormant(dormant, result != null ? result.activeName() : activeDeviceName);
    }

    private void setQueueDormant(boolean dormant, @Nullable String deviceName) {
        boolean changed = dormant != queueDormant
                || (dormant && deviceName != null && !deviceName.equals(activeDeviceName));
        queueDormant = dormant;
        activeDeviceName = deviceName;
        if (!dormant) dormantEndUri = null;
        if (!changed) return;
        Log.i(TAG, "Queue " + (dormant ? "dormant (playing on " + deviceName + ")" : "active"));
        for (PlaybackListener listener : listeners) {
            listener.onQueueDormancyChanged(dormant, deviceName);
        }
    }

    //#endregion

    // Advance forward over Play History. Manual swipe-next and natural
    // end-of-song share this one operation (ADR-0001): behind the Live Edge it
    // replays history, at the Live Edge it consumes the queues, and at the end of
    // the queue it follows the boundary policy (ADR-0002).
    //#region Play from Tunaro (device gate)

    // Every playback Tunaro starts (song tap, long-press, snippet, swipe-to-queue with
    // nothing playing) runs through here. A selected or no active device plays at once;
    // a non-selected one has playback moved to this phone first. If that fails nothing
    // plays and the queue is left as it was.
    private void playFromTunaro(Runnable play) {
        final int request = ++playRequestGeneration;
        if (applicationContext == null) {
            play.run();
            return;
        }
        DeviceChecker.check(applicationContext, result -> {
            if (request != playRequestGeneration) return;
            applyDeviceResult(result);
            if (result == null) {
                // Check failed: trust the last known state.
                if (queueDormant) {
                    showTransferFailure(play);
                } else {
                    play.run();
                }
                return;
            }
            switch (DeviceSelection.playRoute(result.state, result.thisPhone)) {
                case PLAY_HERE:
                    play.run();
                    break;
                case TRANSFER:
                    transferToThisPhone(result.thisPhone.device, request, play);
                    break;
                case PICK_THIS_PHONE:
                    pickThisPhone(result, request, play);
                    break;
                default:
                    Log.w(TAG, "play: this phone is not among the online devices");
                    showTransferFailure(play);
                    break;
            }
        });
    }

    // This phone is not yet identified: ask once. Picking the device that is already
    // active plays straight away; any other choice moves playback there first.
    private void pickThisPhone(DeviceChecker.Result result, int request, Runnable play) {
        Activity activity = UiFeedback.foregroundActivity();
        if (activity == null) {
            showTransferFailure(play);
            return;
        }
        PlaybackDevices.showThisPhonePicker(activity, result.thisPhone.candidates, picked -> {
            if (request != playRequestGeneration) return;
            DeviceSelection.DeviceRef active = PlaybackDevices.toRef(result.active);
            if (active != null && DeviceSelection.matches(picked, active)) {
                lastKnownDormant = false;
                setQueueDormant(false, active.name);
                play.run();
            } else {
                transferToThisPhone(picked, request, play);
            }
        }, null);
    }

    private void transferToThisPhone(DeviceSelection.DeviceRef phone, int request, Runnable play) {
        if (phone == null || phone.id == null || phone.id.isEmpty()) {
            showTransferFailure(play);
            return;
        }
        Log.i(TAG, "play: moving playback to this phone (" + phone.name + ") first");
        DeviceChecker.transferPlayback(phone.id, false, new DeviceChecker.TransferCallback() {
            @Override
            public void onTransferred() {
                if (request != playRequestGeneration) return;
                lastKnownDormant = false;
                setQueueDormant(false, phone.name);
                mainHandler.postDelayed(() -> {
                    if (request == playRequestGeneration) play.run();
                }, TRANSFER_SETTLE_MS);
            }

            @Override
            public void onFailed(@Nullable Throwable error) {
                if (request != playRequestGeneration) return;
                Log.e(TAG, "play: transfer to this phone failed", error);
                showTransferFailure(play);
            }
        });
    }

    private void showTransferFailure(Runnable play) {
        if (applicationContext == null) return;
        UiFeedback.show(applicationContext, "Couldn't move playback to this phone", R.string.retry,
                () -> playFromTunaro(play));
    }

    //#endregion

    // While the queue is dormant, a manual next/previous is passed to Spotify on the
    // active device and leaves the queue and Play History alone.
    public void next() {
        if (queueDormant) {
            if (isSnippetMode) stopSnippetPlayback();
            Log.i(TAG, "nav: queue dormant, Spotify skipNext on " + activeDeviceName);
            cancelPendingAdvance();
            skipToNextOnSpotify();
            return;
        }
        advance();
    }

    // The queue-driven forward step, also used by the end-of-song auto-advance once the
    // pre-advance device check has confirmed a selected device is playing.
    private void advance() {
        if (isSnippetMode) stopSnippetPlayback();
        applyDecision(model.next(currentBoundaryMode()));
    }

    // Move back over Play History (non-destructive); at the start, restart the
    // current song.
    public void previous() {
        if (isSnippetMode) stopSnippetPlayback();
        if (queueDormant) {
            Log.i(TAG, "nav: queue dormant, Spotify skipPrevious on " + activeDeviceName);
            cancelPendingAdvance();
            if (spotifyAppRemote != null && isConnected) {
                spotifyAppRemote.getPlayerApi().skipPrevious();
            }
            return;
        }
        applyDecision(model.previous());
    }

    // --- Carousel lookahead (view layer) ---
    // Whether a right-swipe would replay an earlier song (vs. restart the current
    // one). The carousel rubber-bands when this is false.
    public boolean hasPrevious() {
        return queueDormant || model.hasPrevious();
    }

    // Whether a left-swipe would advance to another track under the current
    // boundary policy. False only in Stop mode at the end of the queue, where the
    // carousel rubber-bands.
    public boolean hasNext() {
        return queueDormant || model.hasNext(currentBoundaryMode());
    }

    // The song a right-swipe would land on, or null at the start of Play History.
    // Lets the carousel show the incoming panel before the commit.
    public SongModel peekPreviousSong() {
        return queueDormant ? null : model.peekPrevious();
    }

    // The song a left-swipe would land on, or null when the incoming track is
    // unknown (end of queue in Recommendations mode → show a neutral placeholder).
    public SongModel peekNextSong() {
        return queueDormant ? null : model.peekNext();
    }

    // Translate a navigation decision into the matching Spotify action. Every
    // transition arms the end-of-song grace window and clears any stale pending
    // auto-advance so the position poller can't double-fire mid-transition.
    private void applyDecision(PlaybackModel.NavDecision<SongModel> decision) {
        lastAdvanceTimeMs = System.currentTimeMillis();
        cancelPendingAdvance();
        switch (decision.action) {
            case PLAY:
                pendingReason = decision.reason;
                Log.i(TAG, "nav: playing '" + decision.song.getName() + "' (" + decision.reason + ")");
                playOnSpotify(decision.song);
                break;
            case SEEK_TO_START:
                Log.i(TAG, "nav: at start of history, restarting current song");
                seekTo(0);
                break;
            case SKIP_TO_NEXT:
                Log.i(TAG, "nav: end of queue, delegating to Spotify (recommendations)");
                skipToNextOnSpotify();
                break;
            case PAUSE:
                Log.i(TAG, "nav: end of queue, pausing (stop mode)");
                pauseAtBoundary();
                break;
        }
    }

    // Play a brand-new selection: tag it FRESH so the centralized recorder
    // appends it at the Live Edge (truncating any forward history).
    private void playFresh(SongModel song) {
        cancelPendingAdvance();
        pendingReason = PlaybackModel.PlayReason.FRESH;
        playOnSpotify(song);
    }

    private void skipToNextOnSpotify() {
        if (spotifyAppRemote != null && isConnected) {
            spotifyAppRemote.getPlayerApi().skipNext();
        }
    }

    private void pauseAtBoundary() {
        if (spotifyAppRemote != null && isConnected) {
            spotifyAppRemote.getPlayerApi().pause()
                    .setResultCallback(empty -> {
                        isPlaying = false;
                        notifyPlaybackStateChanged();
                    });
        }
    }

    // The end-of-queue boundary policy, mirroring SettingsActivity's prefs file.
    // Default = Recommendations (delegate forward to Spotify).
    private PlaybackModel.BoundaryMode currentBoundaryMode() {
        if (applicationContext != null
                && applicationContext.getSharedPreferences("TunaroPrefs", Context.MODE_PRIVATE)
                .getBoolean("stop_at_queue_end", false)) {
            return PlaybackModel.BoundaryMode.STOP;
        }
        return PlaybackModel.BoundaryMode.RECOMMENDATIONS;
    }

    public List<SongModel> getHistory() {
        return model.getHistory();
    }

    //#region Listeners

    public void addListener(PlaybackListener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);

            // Update new listener with current state
            if (listener != null) {
                listener.onConnectionStateChanged(isConnected);
                listener.onPlaybackStateChanged(isPlaying, currentSong);

                if (currentSong != null && durationMs > 0) {
                    listener.onPlaybackPositionChanged(getCurrentPositionMs(), durationMs);
                }

                listener.onQueueDormancyChanged(queueDormant, activeDeviceName);
            }
        }
    }

    public void removeListener(PlaybackListener listener) {
        listeners.remove(listener);
    }

    //#endregion

    //#region Listen Tracking Methods

    private void handleListenTracking(String trackId, boolean isPlaying) {
        if (isSnippetMode) {
            return; // Don't track during snippet playback
        }

        // Check if this is a different track
        if (currentListenTrackId != null && !trackId.equals(currentListenTrackId)) {
            // New track started - reset listen state for the previous track
            resetListenState();
        }

        if (isPlaying) {
            if (!isTrackingListen || !trackId.equals(currentListenTrackId)) {
                // New track or resuming tracking
                startListenTracking(trackId);
            }
        } else {
            // Paused - stop tracking but don't reset the recorded state
            stopListenTracking();
        }
    }

    private void startListenTracking(String trackId) {
        // If it's a different track, reset
        if (!trackId.equals(currentListenTrackId)) {
            resetListenState();
            currentListenTrackId = trackId;
        }

        // Only start tracking if a listen for this track hasn't already been recorded
        if (!hasRecordedListen && !isTrackingListen) {
            isTrackingListen = true;

            listenRunnable = () -> {
                if (isTrackingListen && !hasRecordedListen && !isSnippetMode) {
                    recordListen();
                    hasRecordedListen = true;
                }
            };

            // Register a listen once a third of the song has played. This scales
            // with the track and avoids counting accidental skim-throughs. Fall
            // back to a fixed threshold when the duration isn't known yet.
            long thresholdMs = durationMs > 0 ? durationMs / 3 : LISTEN_THRESHOLD_MS;
            listenHandler.postDelayed(listenRunnable, thresholdMs);
        }
    }

    private void stopListenTracking() {
        isTrackingListen = false;
        if (listenRunnable != null) {
            listenHandler.removeCallbacks(listenRunnable);
            listenRunnable = null;
        }
    }

    private void resetListenState() {
        stopListenTracking();
        hasRecordedListen = false;
        currentListenTrackId = null;
    }

    private void recordListen() {
        if (applicationContext != null && currentSong != null) {
            DatabaseHelper dbHelper = DatabaseHelper.getInstance(applicationContext);
            // Snapshot on the main thread so a track change while the write is
            // queued can't redirect it to the next song.
            final String songId = currentSong.getId();
            final String songName = currentSong.getName();
            final String songArtist = currentSong.getArtist();
            final int songDuration = currentSong.getDuration();
            final long nowMs = System.currentTimeMillis();

            dbExecutor.execute(() -> {
                if (dbHelper.hasListenWithinDuration(songId, nowMs, songDuration)) {
                    Log.d(TAG, "Recent listen found for song '" + songName + "'. Skipping recording.");
                } else {
                    dbHelper.addListenRecord(songId);
                    Log.d(TAG, "Recorded listen for song: " + songName + " (" + songArtist + ")");
                }
            });
        }
    }

    //#endregion

    //#region Snippet Playback Methods
    public void playSnippet(SongSnippet snippet) {
        if (!isConnected || spotifyAppRemote == null) {
            showMessage("Connecting to Spotify…");
            connectSpotify(applicationContext, () -> playSnippet(snippet));
            return;
        }
        playFromTunaro(() -> startSnippet(snippet));
    }

    private void startSnippet(SongSnippet snippet) {
        if (!isConnected || spotifyAppRemote == null) return;

        // Cancel any existing snippet timer
        cancelCurrentSnippetTimer();

        // Starting a (different) snippet resets the end-mode to the user's
        // configured default. Replaying the same snippet — e.g. resuming after a
        // pause — preserves the mode the user had selected.
        if (currentSnippet == null || snippet != currentSnippet) {
            snippetEndMode = getDefaultSnippetEndMode(applicationContext);
        }

        isSnippetPlaying = true;
        currentSnippet = snippet;
        setSnippetMode(true);

        // Check if correct song is playing
        if (currentSong == null || !snippet.getSongId().equals(currentSong.getId())) {
            // Need to play the correct song first
            playSongForSnippet(snippet);
        } else {
            // Correct song is already playing, just seek and set timer
            seekToSnippetStart(snippet);
        }
    }

    private void playSongForSnippet(SongSnippet snippet) {
        DatabaseHelper dbHelper = DatabaseHelper.getInstance(applicationContext);
        dbExecutor.execute(() -> {
            SongModel song = dbHelper.getLeanSong(snippet.getSongId());
            String uri = song != null ? song.getUri() : null;
            mainHandler.post(() -> playResolvedSnippetSong(snippet, uri));
        });
    }

    private void playResolvedSnippetSong(SongSnippet snippet, String uri) {
        // Drop the result if the snippet was stopped or replaced while the
        // lookup ran, or the remote went away.
        if (snippet != currentSnippet || !isSnippetPlaying) return;
        if (!isConnected || spotifyAppRemote == null) {
            stopSnippetPlayback();
            return;
        }
        if (uri == null) {
            Log.w(TAG, "No URI for snippet song " + snippet.getSongId());
            showMessage("Couldn't play this snippet");
            stopSnippetPlayback();
            return;
        }
        tunaroStartedUri = uri;
        spotifyAppRemote.getPlayerApi().play(uri)
                .setResultCallback(empty -> {
                    // Add delay to ensure song loads
                    new Handler(Looper.getMainLooper()).postDelayed(() ->
                            spotifyAppRemote.getPlayerApi().pause()
                                    .setResultCallback(pauseResult ->
                                            new Handler(Looper.getMainLooper()).postDelayed(() ->
                                                    seekToSnippetStart(snippet), 100)), 100);
                })
                .setErrorCallback(throwable -> {
                    Log.e(TAG, "Failed to play song for snippet", throwable);
                    showMessage("Couldn't play this snippet. Is Spotify open?");
                    stopSnippetPlayback();
                });
    }

    private void seekToSnippetStart(SongSnippet snippet) {
        spotifyAppRemote.getPlayerApi().seekTo(snippet.getStartTime())
                .setResultCallback(seekResult -> {
                    spotifyAppRemote.getPlayerApi().resume();
                    startSnippetEndTimer(snippet.getEndTime() - snippet.getStartTime());
                });
    }

    private void startSnippetEndTimer(long duration) {
        activeSnippetTimers++;
        snippetTimerRemainingMs = 0;
        snippetTimerDueAtMs = System.currentTimeMillis() + duration;

        snippetEndRunnable = () -> {
            activeSnippetTimers--;

            if (activeSnippetTimers <= 0) {
                activeSnippetTimers = 0;
                handleSnippetEnd();
            }
        };

        snippetHandler.postDelayed(snippetEndRunnable, duration);
    }

    // Hold the end-timer while the song is paused mid-snippet: cancel the pending
    // callback and remember how much of the snippet was left so resuming can pick
    // up from there rather than restarting or firing during the pause.
    private void holdSnippetEndTimer() {
        if (snippetEndRunnable == null || snippetTimerRemainingMs > 0) {
            return; // nothing pending, or already held
        }
        snippetTimerRemainingMs = Math.max(0, snippetTimerDueAtMs - System.currentTimeMillis());
        snippetHandler.removeCallbacks(snippetEndRunnable);
        snippetEndRunnable = null;
        activeSnippetTimers = Math.max(0, activeSnippetTimers - 1);
    }

    // Re-arm the held end-timer for the remaining slice of the snippet.
    private void resumeSnippetEndTimer() {
        if (snippetTimerRemainingMs <= 0) {
            return; // not held
        }
        long remaining = snippetTimerRemainingMs;
        snippetTimerRemainingMs = 0;
        startSnippetEndTimer(remaining);
    }

    // Evaluate the end-behaviour when the snippet's end-timer fires. The mode is
    // the single source of truth, read here at fire-time (ADR 0001).
    private void handleSnippetEnd() {
        SongSnippet snippet = currentSnippet;

        switch (snippetEndMode) {
            case LOOP:
                // Seek back to the snippet start and re-arm a fresh timer.
                // Playback is already running, so seeking keeps it playing.
                if (snippet != null && spotifyAppRemote != null && spotifyAppRemote.isConnected()) {
                    long start = snippet.getStartTime();
                    spotifyAppRemote.getPlayerApi().seekTo(start)
                            .setResultCallback(seekResult -> {
                                // Guard against a stale seek callback: the snippet may have
                                // been stopped or swapped out while the seek was in flight.
                                if (isSnippetMode && currentSnippet == snippet) {
                                    startSnippetEndTimer(snippet.getEndTime() - start);
                                }
                            });
                }
                break;

            case DETACH:
                // Let playback continue into the rest of the song. Clearing
                // snippet mode resumes listen-tracking and queue auto-advance.
                isSnippetPlaying = false;
                currentSnippet = null;
                setSnippetMode(false);
                break;

            case STOP:
            default:
                if (spotifyAppRemote != null && spotifyAppRemote.isConnected()) {
                    spotifyAppRemote.getPlayerApi().pause();
                }
                stopSnippetPlayback();
                break;
        }
    }

    private void cancelCurrentSnippetTimer() {
        if (snippetEndRunnable != null) {
            snippetHandler.removeCallbacks(snippetEndRunnable);
            snippetEndRunnable = null;
        }
        activeSnippetTimers = 0;
        snippetTimerRemainingMs = 0;
        snippetTimerDueAtMs = 0;
    }

    public void stopSnippetPlayback() {
        isSnippetPlaying = false;
        currentSnippet = null;
        setSnippetMode(false);
        cancelCurrentSnippetTimer();
    }

    /**
     * Set the end-behaviour for the snippet currently playing/paused. The timer
     * is NOT cancelled — the mode is just a flag read when the end-timer fires
     * (ADR 0001), so switching modes mid-play stays coherent.
     */
    public void setSnippetEndMode(SnippetEndMode mode) {
        if (mode != null) {
            snippetEndMode = mode;
        }
    }

    public SnippetEndMode getSnippetEndMode() {
        return snippetEndMode;
    }

    /**
     * The user's configured default end-mode for a freshly-started snippet,
     * from TunaroPrefs. Falls back to STOP when unset or unrecognised.
     */
    public static SnippetEndMode getDefaultSnippetEndMode(Context context) {
        if (context == null) return SnippetEndMode.STOP;
        String name = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(PREF_SNIPPET_DEFAULT_MODE, SnippetEndMode.STOP.name());
        try {
            return SnippetEndMode.valueOf(name);
        } catch (IllegalArgumentException e) {
            return SnippetEndMode.STOP;
        }
    }

    /** Advance the end-mode one step: STOP → LOOP → DETACH → STOP. */
    public SnippetEndMode cycleSnippetEndMode() {
        switch (snippetEndMode) {
            case STOP:   snippetEndMode = SnippetEndMode.LOOP;   break;
            case LOOP:   snippetEndMode = SnippetEndMode.DETACH; break;
            case DETACH:
            default:     snippetEndMode = SnippetEndMode.STOP;   break;
        }
        return snippetEndMode;
    }

    /**
     * Pause an in-progress snippet. The pending end timer is cancelled so it
     * can't fire (and stop playback) while paused; tapping play again restarts
     * the snippet from its start.
     */
    public void pauseSnippet() {
        cancelCurrentSnippetTimer();
        if (spotifyAppRemote != null && isConnected) {
            spotifyAppRemote.getPlayerApi().pause()
                    .setResultCallback(empty -> {
                        isPlaying = false;
                        notifyPlaybackStateChanged();
                    });
        }
    }

    public boolean isSnippetPlaying() {
        return isSnippetPlaying;
    }

    public SongSnippet getCurrentSnippet() {
        return currentSnippet;
    }
    //#endregion

    private void notifyPlaybackStateChanged() {
        for (PlaybackListener listener : listeners) {
            listener.onPlaybackStateChanged(isPlaying, currentSong);
        }
    }

    private void notifyPlaybackPositionChanged() {
        long position = getCurrentPositionMs();
        for (PlaybackListener listener : listeners) {
            listener.onPlaybackPositionChanged(position, durationMs);
        }
    }

    private void notifyAuthorizationRequired() {
        for (PlaybackListener listener : listeners) {
            listener.onAuthorizationRequired();
        }
    }

    private void notifyConnectionStateChanged() {
        for (PlaybackListener listener : listeners) {
            listener.onConnectionStateChanged(isConnected);
        }
    }

    public void startPositionTracking() {
        if (!isTrackingPosition && isConnected && isPlaying && visibleUiCount > 0) {
            isTrackingPosition = true;
            // Force a fresh sync on the first tick.
            lastSyncRequestMs = 0;
            positionHandler.post(positionUpdateRunnable);
        }
    }

    public void stopPositionTracking() {
        isTrackingPosition = false;
        positionHandler.removeCallbacks(positionUpdateRunnable);
    }

    // Called from BaseActivity.onStart/onStop so UI position ticks only run while
    // a Tunaro screen is on screen. Background playback keeps listen tracking,
    // snippet timers and the end-of-song timer, none of which depend on ticks.
    public void onUiVisible() {
        visibleUiCount++;
        if (isPlaying && !isTrackingPosition) {
            startPositionTracking();
        }
    }

    public void onUiHidden() {
        visibleUiCount = Math.max(0, visibleUiCount - 1);
        if (visibleUiCount == 0) {
            stopPositionTracking();
        }
    }

    // Periodic drift correction while the UI is visible.
    private void syncPlaybackPosition() {
        if (spotifyAppRemote != null && isConnected) {
            spotifyAppRemote.getPlayerApi().getPlayerState()
                    .setResultCallback(playerState -> {
                        if (applyPositionReading(playerState)) {
                            scheduleEndOfSongCheck();
                        }
                    });
        }
    }

    // Re-anchor the local clock from a fresh player state. Returns false when no
    // track is reported (transition or stop), leaving the clock untouched.
    private boolean applyPositionReading(PlayerState playerState) {
        if (playerState == null || playerState.track == null) return false;
        currentPositionMs = playerState.playbackPosition;
        durationMs = playerState.track.duration;
        clock.sync(currentPositionMs, durationMs, !playerState.isPaused,
                SystemClock.elapsedRealtime());
        return true;
    }

    // Arm the one-shot end-of-song check from the interpolated clock.
    private void scheduleEndOfSongCheck() {
        positionHandler.removeCallbacks(endOfSongCheckRunnable);
        long delay = PlaybackClock.endCheckDelay(
                clock.remainingAt(SystemClock.elapsedRealtime()), clock.isPlaying(), durationMs);
        if (delay >= 0) {
            positionHandler.postDelayed(endOfSongCheckRunnable, delay);
        }
    }

    private void cancelEndOfSongCheck() {
        positionHandler.removeCallbacks(endOfSongCheckRunnable);
    }

    private void cancelPendingAdvance() {
        positionHandler.removeCallbacks(autoAdvanceRunnable);
        queueAdvancePending = false;
        advanceGeneration++;
    }

    // End-of-song auto-advance: within END_LEAD_MS of the end, wait briefly so the
    // advance lands close to the real finish without cutting it off. Intercept when
    // there is a real next song, or — in Stop mode — to pause at the boundary
    // before Spotify autoplay bleeds in. In Recommendations mode the boundary is
    // left to Spotify autoplay (ADR-0002), so no interception is needed.
    private void checkEndOfSong() {
        if (spotifyAppRemote == null || !isConnected) return;
        spotifyAppRemote.getPlayerApi().getPlayerState()
                .setResultCallback(playerState -> {
                    if (!applyPositionReading(playerState)) return;
                    boolean shouldIntercept = model.hasNextSong()
                            || currentBoundaryMode() == PlaybackModel.BoundaryMode.STOP;
                    String uri = currentSong != null ? currentSong.getUri() : null;
                    boolean suppressed = uri != null && uri.equals(dormantEndUri);
                    boolean eligible = shouldIntercept && !isSnippetMode && !queueAdvancePending
                            && !suppressed;
                    long sinceAdvance = System.currentTimeMillis() - lastAdvanceTimeMs;
                    long remaining = durationMs - currentPositionMs;
                    long decision = PlaybackClock.decideEndOfSong(remaining,
                            !playerState.isPaused, durationMs, eligible, sinceAdvance);
                    positionHandler.removeCallbacks(endOfSongCheckRunnable);
                    if (decision == PlaybackClock.END_ADVANCE) {
                        Log.d(TAG, "checkEndOfSong: Caught end of song at " + remaining + "ms remaining. Checking device before advancing.");
                        queueAdvancePending = true;
                        positionHandler.removeCallbacks(autoAdvanceRunnable);
                        confirmDeviceThenAdvance(uri);
                    } else if (decision > 0) {
                        positionHandler.postDelayed(endOfSongCheckRunnable, decision);
                    }
                });
    }

    // Authoritative pre-advance check: the queue only pops (or Stop mode only pauses) when a
    // selected device is playing. The advance still lands ADVANCE_DELAY_MS after the end
    // was caught, less however long the check took. A manual transition or disconnect in
    // the meantime bumps advanceGeneration and drops this advance.
    private void confirmDeviceThenAdvance(@Nullable String uri) {
        final int generation = advanceGeneration;
        final long startedAt = SystemClock.elapsedRealtime();
        final boolean[] decided = {false};
        Consumer<Boolean> decide = dormant -> {
            if (decided[0]) return;
            decided[0] = true;
            if (generation != advanceGeneration || !queueAdvancePending) return;
            if (dormant) {
                Log.i(TAG, "checkEndOfSong: non-selected device playing, leaving the end to Spotify");
                queueAdvancePending = false;
                dormantEndUri = uri;
                return;
            }
            long waited = SystemClock.elapsedRealtime() - startedAt;
            positionHandler.removeCallbacks(autoAdvanceRunnable);
            positionHandler.postDelayed(autoAdvanceRunnable,
                    Math.max(0, PlaybackClock.ADVANCE_DELAY_MS - waited));
        };
        // A check that hangs must not leave queueAdvancePending stuck: after the timeout,
        // decide on the last known state (else active), as for a failed check.
        positionHandler.postDelayed(() -> {
            if (!decided[0]) {
                Log.w(TAG, "checkEndOfSong: device check timed out, using last known state");
                decide.accept(DeviceSelection.isDormant(null, lastKnownDormant));
            }
        }, PRE_ADVANCE_CHECK_TIMEOUT_MS);
        checkDevice(decide);
    }

    public void seekTo(long positionMs) {
        if (spotifyAppRemote != null && isConnected) {
            spotifyAppRemote.getPlayerApi().seekTo(positionMs);
            // Re-anchor optimistically so interpolation doesn't snap back to the
            // pre-seek position before Spotify reports the new one.
            currentPositionMs = positionMs;
            clock.sync(positionMs, durationMs, isPlaying, SystemClock.elapsedRealtime());
            scheduleEndOfSongCheck();
        }
    }

    //#region Playback-session lifetime anchor (ADR-0002)

    // Update the session anchor from the current play/pause state. Called from the
    // single choke point (processPlayerState): a confirmed-playing state starts the
    // service and clears any pending paused-timeout; a paused/stopped state arms the
    // timeout so a long idle session is eventually reaped.
    private void updateSessionForState(boolean playing) {
        if (playing) {
            cancelPausedTimeout();
            startPlaybackSession();
        } else if (sessionActive) {
            armPausedTimeout();
        }
    }

    private void startPlaybackSession() {
        if (sessionActive || applicationContext == null) return;
        sessionActive = true;
        try {
            ContextCompat.startForegroundService(applicationContext,
                    new Intent(applicationContext, PlaybackService.class));
            Log.d(TAG, "Playback session started (foreground service)");
        } catch (Exception e) {
            // Background-start restriction (Android 12+): a session confirmed while
            // Tunaro is backgrounded (e.g. a Spotify autoplay track change) may be
            // refused. No recovery — the brain keeps running until the process is
            // reclaimed; the session simply has no anchor this time.
            sessionActive = false;
            Log.w(TAG, "Could not start playback session: " + e.getMessage());
        }
    }

    private void stopPlaybackSession() {
        cancelPausedTimeout();
        if (!sessionActive) return;
        sessionActive = false;
        if (applicationContext != null) {
            applicationContext.stopService(new Intent(applicationContext, PlaybackService.class));
            Log.d(TAG, "Playback session stopped");
        }
    }

    private void armPausedTimeout() {
        if (pausedTimeoutRunnable != null) return; // already counting down
        pausedTimeoutRunnable = () -> {
            pausedTimeoutRunnable = null;
            Log.d(TAG, "Session paused for " + PAUSED_SESSION_TIMEOUT_MS + "ms — ending session");
            stopPlaybackSession();
        };
        sessionHandler.postDelayed(pausedTimeoutRunnable, PAUSED_SESSION_TIMEOUT_MS);
    }

    private void cancelPausedTimeout() {
        if (pausedTimeoutRunnable != null) {
            sessionHandler.removeCallbacks(pausedTimeoutRunnable);
            pausedTimeoutRunnable = null;
        }
    }

    //#endregion

    //#region Getters

    public boolean isPlaying() {
        return isPlaying;
    }

    public boolean isSnippetMode() {
        return isSnippetMode;
    }

    public boolean isConnected() {
        return isConnected;
    }

    public SongModel getCurrentSong() {
        return currentSong;
    }

    // Interpolated from the last Spotify reading, so it is current between syncs.
    public long getCurrentPositionMs() {
        return clock.positionAt(SystemClock.elapsedRealtime());
    }

    public long getDurationMs() {
        return durationMs;
    }

    public SpotifyAppRemote getSpotifyAppRemote() {
        return spotifyAppRemote;
    }

    //#endregion

    //#region Setters

    public void setSnippetMode(boolean isSnippetMode) {
        this.isSnippetMode = isSnippetMode;
        if (isSnippetMode) {
            stopListenTracking();
        }
    }

    //#endregion

    /** Show a message on the foreground screen, or as a Toast when none is visible. */
    private void showMessage(String message) {
        if (applicationContext != null) {
            UiFeedback.show(applicationContext, message);
        }
    }

    public void disconnect() {
        stopPlaybackSession();
        stopPositionTracking();
        cancelEndOfSongCheck();
        cancelPendingAdvance();
        stopListenTracking();
        cancelCurrentSnippetTimer();
        cancelConnectTimeout();
        connectHandler.removeCallbacksAndMessages(null);
        isConnecting = false;
        connectRetryCount = 0;
        if (spotifyAppRemote != null) {
            SpotifyAppRemote.disconnect(spotifyAppRemote);
            spotifyAppRemote = null;
            isConnected = false;
            notifyConnectionStateChanged();
        }
    }
}
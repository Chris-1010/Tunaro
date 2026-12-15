package com.ca.tunaro.activites;

import android.app.ProgressDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.splashscreen.SplashScreen;

import com.ca.tunaro.database.DatabaseHelper;
import com.ca.tunaro.managers.PlaybackManager;
import com.ca.tunaro.services.AutomaticFetcher;
import com.ca.tunaro.services.SongRefreshService;
import com.ca.tunaro.services.SpotifySession;
import com.ca.tunaro.utils.AppExecutors;
import com.ca.tunaro.utils.SecurePrefs;
import com.ca.tunaro.utils.UiFeedback;
import com.ca.tunaro.utils.LaunchRouting;
import com.ca.tunaro.utils.PlaylistSetup;
import com.ca.tunaro.R;
import com.spotify.sdk.android.auth.AuthorizationClient;
import com.spotify.sdk.android.auth.AuthorizationRequest;
import com.spotify.sdk.android.auth.AuthorizationResponse;


import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import se.michaelthelin.spotify.SpotifyApi;
import se.michaelthelin.spotify.requests.data.users_profile.GetCurrentUsersProfileRequest;

public class MainActivity extends AppCompatActivity {
    private static final String TAG = "MainActivity";

    // Set by BaseActivity when Spotify reports the App-Remote grant has lapsed:
    // forces the consent flow instead of silently restoring the cached session.
    public static final String EXTRA_FORCE_REAUTH = "force_reauth";

    // Heavy launch jobs wait this long so Home's first loads get the network and disk first.
    private static final long HEAVY_LAUNCH_JOB_DELAY_MS = 4000;
    // The playlist scan and stale-song refresh run at most once per this interval.
    private static final long HEAVY_LAUNCH_JOB_INTERVAL_MS = 6L * 60L * 60L * 1000L;
    private static final String PREF_LAST_SONG_REFRESH = "last_launch_song_refresh_ms";


    final int REQUEST_CODE = 1337;

    private final SpotifySession session = SpotifySession.get();

    ExecutorService executor = Executors.newSingleThreadExecutor();
    private CompletableFuture<Void> authenticationFuture;
    private ProgressDialog loadingDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Must be called before super.onCreate(); installs the system splash and
        // swaps to postSplashScreenTheme (Theme.Tunaro) once the app is ready.
        SplashScreen.installSplashScreen(this);
        super.onCreate(savedInstanceState);

        // Launcher icon or media notification fired on top of a live task: step
        // aside so the task resumes on the user's screen instead of re-routing (#120).
        if (shouldResumeInPlace()) {
            Log.d(TAG, "onCreate: live task found, resuming in place");
            finish();
            overridePendingTransition(0, 0);
            return;
        }

        setContentView(R.layout.activity_main_splash);
        applyRandomSplashGradient();

        requestNotificationPermissionIfNeeded();

        session.init(this);


        // Initialize the PlaylistSetup Class
        PlaylistSetup.initialize(this);

        PlaybackManager.getInstance().initialize(
                getApplicationContext(),
                session.getClientId(),
                session.getRedirectUri().toString()
        );

        // When re-auth is forced (App-Remote grant lapsed), skip silent restore and
        // go straight to the consent flow so Spotify re-issues the grant.
        boolean forceReauth = getIntent() != null
                && getIntent().getBooleanExtra(EXTRA_FORCE_REAUTH, false);

        // Restore session from saved tokens (silent recovery)
        if (!forceReauth && session.restoreFromSavedTokens()) {
            Log.d(TAG, "Session restored from saved tokens");
            connectSpotifyAppRemote();

            // Proactively refresh the access token since the saved one may have expired
            session.refreshAccessToken()
                    .whenComplete((token, e) -> {
                        if (e != null) {
                            // Still run the launch jobs with the existing token.
                            Log.e(TAG, "Token refresh failed after session restore", e);
                        } else {
                            Log.d(TAG, "Token refreshed after session restore");
                        }
                        startLaunchJobs();
                    });

            // Session is ready: go straight to Home.
            startActivity(new Intent(MainActivity.this, HomeActivity.class));
            overridePendingTransition(R.anim.fade_in, R.anim.fade_out);
            return;
        }

        // Initialize the CompletableFuture
        authenticationFuture = new CompletableFuture<>();

        // Start authentication
        authenticateSpotify()
                .thenRunAsync(() -> {
                    // Launch HomeActivity after authentication
                    runOnUiThread(() -> {
                        if (loadingDialog != null && loadingDialog.isShowing()) {
                            loadingDialog.dismiss();
                        }
                        Intent intent = new Intent(MainActivity.this, HomeActivity.class);
                        startActivity(intent);
                        overridePendingTransition(R.anim.fade_in, R.anim.fade_out);
                    });
                }, executor)
                .exceptionally(throwable -> {
                    runOnUiThread(() -> {
                        if (loadingDialog != null && loadingDialog.isShowing()) {
                            loadingDialog.dismiss();
                        }
                        Log.e(TAG, "Sign-in failed", throwable);
                        // Finish first so UiFeedback falls back to a Toast, which outlives
                        // this window; a Snackbar would be destroyed along with it.
                        finish(); // Close app if authentication fails
                        showMessage(isCancellation(throwable)
                                ? "Spotify sign-in was cancelled"
                                : "Couldn't sign in to Spotify. Please try again.");
                    });
                    return null;
                });

    }

    private boolean shouldResumeInPlace() {
        Intent intent = getIntent();
        if (intent == null) return false;
        boolean isLauncherIntent = Intent.ACTION_MAIN.equals(intent.getAction())
                && intent.hasCategory(Intent.CATEGORY_LAUNCHER);
        boolean fromNotification = intent.getBooleanExtra(LaunchRouting.EXTRA_FROM_NOTIFICATION, false);
        boolean forceReauth = intent.getBooleanExtra(EXTRA_FORCE_REAUTH, false);
        return LaunchRouting.shouldResumeInPlace(
                isTaskRoot(), isLauncherIntent, fromNotification, forceReauth, session.isActive());
    }

    // Curated cool-toned gradient pairs (bottom-left -> top-right) that stay
    // harmonious with the blue/green app icon. One is chosen at random per launch.
    private static final int[][] SPLASH_GRADIENTS = {
            {0xFF00116A, 0xFF1FB5A0}, // dark blue -> teal/green
            {0xFF0A0A3C, 0xFF2D7DD2}, // navy -> bright blue
            {0xFF06283D, 0xFF1FA2A0}, // deep teal-blue -> teal
            {0xFF12005E, 0xFF6C4BC4}, // indigo -> violet-blue
            {0xFF003B46, 0xFF2DD4A8}, // dark teal -> mint green
            {0xFF001B3A, 0xFF4A90E2}, // midnight blue -> sky blue
            {0xFF0B1D51, 0xFF18C6B0}, // royal navy -> aqua
    };

    // On Android 13+ the playback-session media notification (ADR-0002) is hidden
    // unless POST_NOTIFICATIONS is granted. Request it once at startup; the result
    // is not awaited — playback still works, only the notification is suppressed if
    // denied.
    private void requestNotificationPermissionIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return;
        if (androidx.core.content.ContextCompat.checkSelfPermission(this,
                android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return;
        }
        androidx.core.app.ActivityCompat.requestPermissions(this,
                new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQUEST_POST_NOTIFICATIONS);
    }

    private static final int REQUEST_POST_NOTIFICATIONS = 2001;

    private void applyRandomSplashGradient() {
        View root = findViewById(R.id.splash_root);
        if (root == null) return;

        int[] pair = SPLASH_GRADIENTS[(int) (Math.random() * SPLASH_GRADIENTS.length)];
        GradientDrawable gradient = new GradientDrawable(
                GradientDrawable.Orientation.BL_TR,
                new int[]{pair[0], pair[1]});
        gradient.setGradientType(GradientDrawable.LINEAR_GRADIENT);
        root.setBackground(gradient);
    }

    @Override
    protected void onDestroy() {
        // The Spotify session is process-wide (SpotifySession) and deliberately survives
        // this Activity: Android may destroy it in the background while the app is in use.
        Log.d(TAG, "MainActivity onDestroy");

        // Shutdown executor
        if (executor != null && !executor.isShutdown()) {
            executor.shutdown();
        }

        super.onDestroy();
    }

    private CompletableFuture<Void> authenticateSpotify() {
        // Start the authentication process using Authorization Code Flow
        AuthorizationRequest.Builder builder =
                new AuthorizationRequest.Builder(session.getClientId(), AuthorizationResponse.Type.CODE, session.getRedirectUri().toString());
        // Set permissions and scope
        builder.setScopes(new String[]{"app-remote-control", "streaming", "playlist-read-private", "playlist-modify-private", "playlist-modify-public", "user-read-playback-state", "user-read-recently-played", "user-read-private"});
        AuthorizationRequest request = builder.build();

        AuthorizationClient.openLoginActivity(this, REQUEST_CODE, request);

        // Create a new CompletableFuture for this authentication process
        CompletableFuture<Void> authFuture = new CompletableFuture<>();

        // Store this future so it can be completed in onActivityResult
        this.authenticationFuture = authFuture;

        // Return a new CompletableFuture that chains the authentication and user profile fetch
        return authFuture.thenCompose(aVoid -> getCurrentUsersProfile_Async()).thenRunAsync(() -> runOnUiThread(() -> {
            connectSpotifyAppRemote();
            startLaunchJobs();
        }), executor);
    }

    // Runs the launch-time sync jobs on the shared I/O pool. The light ones start now; the heavy
    // ones (playlist scan, stale-song refresh, orphaned listen fetch) wait until Home has had time
    // to load, and the scan / refresh are throttled so they do not run on every launch.
    private void startLaunchJobs() {
        Context appContext = getApplicationContext();
        AppExecutors.io().execute(() -> {
            performInitialDeviceCheck();
            performAutomaticFetch();
        });
        AppExecutors.ioDelayed(() -> {
            if (AppExecutors.isJobDue(appContext, PlaylistSetup.PREF_LAST_PLAYLIST_SCAN, PlaylistSetup.PLAYLIST_SCAN_INTERVAL_MS)) {
                performPlaylistSongScan();
            } else {
                Log.d(TAG, "Playlist scan ran recently; skipping");
            }
            if (AppExecutors.isJobDue(appContext, PREF_LAST_SONG_REFRESH, HEAVY_LAUNCH_JOB_INTERVAL_MS)) {
                performBackgroundRefresh();
            } else {
                Log.d(TAG, "Stale-song refresh ran recently; skipping");
            }
            performOrphanedListenFetch();
        }, HEAVY_LAUNCH_JOB_DELAY_MS);
    }

    public void connectSpotifyAppRemote() {
        PlaybackManager.getInstance().connectSpotify(this, null);
    }

    private CompletableFuture<Void> getCurrentUsersProfile_Async() {
        final GetCurrentUsersProfileRequest getCurrentUsersProfileRequest = session.getSpotifyApi().getCurrentUsersProfile()
                .build();
        Log.d(TAG, "API: getCurrentUsersProfile");
        return getCurrentUsersProfileRequest.executeAsync()
                .thenAccept(user -> {
                    String userID = user.getId();
                    String userDisplayName = user.getDisplayName();
                    session.setUser(userID, userDisplayName);

                    // Save profile info to SharedPreferences for use by other activities
                    String imageUrl = user.getImages().length > 0 ? user.getImages()[0].getUrl() : null;
                    SharedPreferences prefs = SecurePrefs.get(getApplicationContext(), "SpotifyPrefs");
                    prefs.edit()
                            .putString("spotify_display_name", userDisplayName)
                            .putString("spotify_profile_image_url", imageUrl)
                            .apply();

                    // Save userID to SharedPreferences so it survives if this Activity is destroyed
                    SharedPreferences tunaroPrefs = getSharedPreferences("TunaroPrefs", MODE_PRIVATE);
                    tunaroPrefs.edit().putString("spotify_user_id", userID).apply();

                    // Check for account mismatch
                    String originalUserId = tunaroPrefs.getString("original_spotify_user_id", null);
                    if (originalUserId == null) {
                        // First-ever login — record this user as the original
                        tunaroPrefs.edit().putString("original_spotify_user_id", userID).apply();
                    } else if (!userID.equals(originalUserId)) {
                        // Different account signed in — show mismatch screen
                        runOnUiThread(() -> {
                            if (loadingDialog != null && loadingDialog.isShowing()) {
                                loadingDialog.dismiss();
                            }
                            Intent mismatchIntent = new Intent(MainActivity.this, AccountMismatchActivity.class);
                            mismatchIntent.putExtra(AccountMismatchActivity.EXTRA_EXPECTED_USER, originalUserId);
                            mismatchIntent.putExtra(AccountMismatchActivity.EXTRA_ACTUAL_USER, userDisplayName != null ? userDisplayName : userID);
                            mismatchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                            startActivity(mismatchIntent);
                            finish();
                        });
                        throw new RuntimeException("Account mismatch");
                    }

                    Log.d(TAG, "Logged in as " + userDisplayName);
                })
                .exceptionally(throwable -> {
                    String message = throwable.getMessage();
                    // Don't show error toast for account mismatch (already handled)
                    if (message != null && message.contains("Account mismatch")) {
                        return null;
                    }
                    // The sign-in chain reports the failure to the user.
                    throw new RuntimeException("Failed to load profile", throwable);
                });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent intent) {
        super.onActivityResult(requestCode, resultCode, intent);

        if (requestCode == REQUEST_CODE) {
            AuthorizationResponse response = AuthorizationClient.getResponse(resultCode, intent);
            Log.d(TAG, "Auth response type: " + response.getType());
            Log.d(TAG, "Result code: " + resultCode);
            if (response.getType() == AuthorizationResponse.Type.ERROR) {
                Log.e(TAG, "Auth error: " + response.getError());
            }

            switch (response.getType()) {
                case CODE:
                    // Authentication successful - received authorization code
                    String authCode = response.getCode();

                    // Block interaction while completing authentication
                    loadingDialog = new ProgressDialog(this);
                    loadingDialog.setMessage("Connecting to Spotify...");
                    loadingDialog.setCancelable(false);
                    loadingDialog.show();

                    // Exchange authorization code for tokens
                    session.exchangeCodeForTokens(authCode).whenComplete((ignored, error) ->
                            runOnUiThread(() -> {
                                if (authenticationFuture == null) return;
                                if (error != null) {
                                    authenticationFuture.completeExceptionally(error);
                                } else {
                                    authenticationFuture.complete(null);
                                }
                            }));
                    break;
                case ERROR:
                    // Authentication failed
                    String errorMessage = response.getError();
                    Log.e(TAG, "Authorization failed: " + errorMessage);
                    // Complete the future exceptionally to signal authentication failure
                    if (authenticationFuture != null) {
                        authenticationFuture.completeExceptionally(new Exception(errorMessage));
                    }
                    break;
                default:
                    // Complete the future exceptionally to signal authentication cancellation
                    if (authenticationFuture != null) {
                        authenticationFuture.completeExceptionally(new Exception("Authentication cancelled"));
                    }
                    break;
            }
        }
    }

    // Seeds the queue's dormant flag (is a non-selected device playing?) at launch and,
    // alongside App Remote, reads GET /me/player so playback on another device shows in
    // the bar straight away. Runs once the token has been refreshed.
    private void performInitialDeviceCheck() {
        PlaybackManager.getInstance().probeCurrentPlayback();
    }

    private void performAutomaticFetch() {
        AutomaticFetcher fetcher = new AutomaticFetcher(this);
        fetcher.performFetchOnLaunch(new AutomaticFetcher.FetchCallback() {
            @Override
            public void onSuccess(int importedCount) {
                if (importedCount > 0) {
                    Log.d(TAG, "Automatic fetch imported " + importedCount + " new listens");
                }
            }

            @Override
            public void onError(String error) {
                Log.e(TAG, "Automatic fetch failed: " + error);
            }
        });
    }

    private void performPlaylistSongScan() {
        if (!session.isActive()) return;
        Context appContext = getApplicationContext();
        PlaylistSetup.scanAllPlaylistSongs(session.buildFreshSpotifyApi())
                .thenRun(() -> AppExecutors.markJobRun(appContext, PlaylistSetup.PREF_LAST_PLAYLIST_SCAN))
                .exceptionally(e -> {
                    Log.e(TAG, "Playlist song scan failed", e);
                    return null;
                });
    }

    private void performOrphanedListenFetch() {
        if (!session.isActive()) return;
        SpotifyApi api = session.buildFreshSpotifyApi();
        CompletableFuture.runAsync(() -> {
            try {
                DatabaseHelper db = DatabaseHelper.getInstance(getApplicationContext());
                List<String> orphanedUris = db.getOrphanedListenUris();

                if (orphanedUris.isEmpty()) return;
                Log.d(TAG, "Found " + orphanedUris.size() + " orphaned listen URIs");

                List<String> validUris = new ArrayList<>();
                for (String uri : orphanedUris) {
                    if (uri != null && uri.startsWith("spotify:track:")) {
                        String id = uri.substring("spotify:track:".length());
                        if (id.matches("[A-Za-z0-9]{22}")) validUris.add(uri);
                        else Log.d(TAG, "Skipping malformed orphaned URI: " + uri);
                    } else {
                        Log.d(TAG, "Skipping non-track orphaned URI: " + uri);
                    }
                }
                if (validUris.isEmpty()) return;
                Log.d(TAG, "Fetching metadata for " + validUris.size() + " orphaned listen URIs");

                for (int i = 0; i < validUris.size(); i += 50) {
                    List<String> batch = validUris.subList(i, Math.min(i + 50, validUris.size()));
                    List<String> trackIds = new ArrayList<>(batch.size());
                    for (String uri : batch) trackIds.add(uri.substring(uri.lastIndexOf(":") + 1));

                    try {
                        se.michaelthelin.spotify.model_objects.specification.Track[] tracks =
                                api.getSeveralTracks(String.join(",", trackIds))
                                        .build().execute();

                        DatabaseHelper dbWrite = DatabaseHelper.getInstance(getApplicationContext());
                        dbWrite.runInTransaction(() -> {
                            for (int j = 0; j < tracks.length; j++) {
                                se.michaelthelin.spotify.model_objects.specification.Track track = tracks[j];
                                if (track == null) continue;

                                se.michaelthelin.spotify.model_objects.specification.AlbumSimplified album = track.getAlbum();
                                se.michaelthelin.spotify.model_objects.specification.Image[] images = album != null ? album.getImages() : null;
                                String imageUrl = images != null && images.length > 0 ? images[0].getUrl() : null;

                                com.ca.tunaro.models.SongModel.Album songAlbum = album != null ? new com.ca.tunaro.models.SongModel.Album(
                                        album.getId(), album.getName(),
                                        album.getAlbumType() != null ? album.getAlbumType().getType() : null,
                                        album.getReleaseDate(), imageUrl) : null;

                                String isrc = null;
                                if (track.getExternalIds() != null && track.getExternalIds().getExternalIds() != null) {
                                    isrc = track.getExternalIds().getExternalIds().get("isrc");
                                }

                                Boolean playable = track.getIsPlayable();
                                dbWrite.upsertFullTrack(track, new com.ca.tunaro.models.SongModel(
                                        track.getUri(), track.getName(), track.getArtists(),
                                        track.getDurationMs(), track.getUri(), track.getPopularity(),
                                        songAlbum, isrc, null, playable == null || playable));
                            }
                        });
                    } catch (Exception e) {
                        Log.w(TAG, "Orphaned listen fetch batch failed at offset " + i, e);
                    }
                }
                DatabaseHelper dbCleanup = DatabaseHelper.getInstance(getApplicationContext());
                dbCleanup.deleteOrphanedListens();
                Log.d(TAG, "Orphaned listen fetch complete");
            } catch (Exception e) {
                Log.e(TAG, "Orphaned listen fetch failed", e);
            }
        }, AppExecutors.io());
    }

    private void performBackgroundRefresh() {
        if (!session.isActive()) return;
        Context appContext = getApplicationContext();
        new SongRefreshService(this, session.buildFreshSpotifyApi()).refreshStaleSongs()
                .thenRun(() -> AppExecutors.markJobRun(appContext, PREF_LAST_SONG_REFRESH))
                .exceptionally(e -> {
                    Log.e(TAG, "Background song refresh failed", e);
                    return null;
                });
    }

    private void showMessage(String message) {
        UiFeedback.show(this, message);
    }

    private static boolean isCancellation(Throwable throwable) {
        for (Throwable t = throwable; t != null; t = t.getCause()) {
            if ("Authentication cancelled".equals(t.getMessage())) return true;
        }
        return false;
    }
}
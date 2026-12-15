package com.ca.tunaro.services;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.Nullable;

import com.ca.tunaro.R;
import com.ca.tunaro.utils.PoolingSpotifyHttpManager;
import com.ca.tunaro.utils.SecurePrefs;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import se.michaelthelin.spotify.SpotifyApi;
import se.michaelthelin.spotify.SpotifyHttpManager;
import se.michaelthelin.spotify.exceptions.detailed.UnauthorizedException;
import se.michaelthelin.spotify.requests.AbstractRequest;

/**
 * Process-wide Spotify Web API session: the authenticated {@link SpotifyApi}, the signed-in user,
 * and token exchange / refresh.
 *
 * <p>Lives as long as the process, independent of any Activity. Android can destroy a backgrounded
 * Activity under memory pressure while the process keeps running; holding the session on an
 * Activity made every later screen believe the app had been killed and restart from the splash.
 *
 * <p>{@link #isActive()} is false only before sign-in or after a real process death, which is
 * when {@code BaseActivity.checkForRecovery()} should route back through MainActivity.
 */
public final class SpotifySession {

    private static final String TAG = "SpotifySession";
    private static final String TOKEN_URL = "https://accounts.spotify.com/api/token";
    private static final String PREFS = "SpotifyPrefs";

    // Refresh a little before the real deadline to absorb clock skew and request latency.
    private static final long TOKEN_EXPIRY_SKEW_MS = 60_000L;

    private static final SpotifySession INSTANCE = new SpotifySession();

    public static SpotifySession get() {
        return INSTANCE;
    }

    // Token work runs here. Never shut down: it must outlive every Activity.
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private volatile Context appContext;
    private volatile String clientId;
    private volatile String clientSecret;
    private volatile URI redirectUri;

    private volatile SpotifyApi spotifyApi;
    private volatile String userId;
    private volatile String userDisplayName;

    private SpotifySession() {
    }

    /** Loads the client credentials. Idempotent; call before any other method. */
    public void init(Context context) {
        if (appContext != null) return;
        Context app = context.getApplicationContext();
        clientId = app.getString(R.string.spotify_client_id);
        clientSecret = app.getString(R.string.spotify_client_secret);
        redirectUri = SpotifyHttpManager.makeUri(app.getString(R.string.redirect_uri));
        appContext = app;
    }

    public String getClientId() {
        return clientId;
    }

    public URI getRedirectUri() {
        return redirectUri;
    }

    /** True once signed in (or restored) in this process: an API client and a user ID are set. */
    public boolean isActive() {
        return spotifyApi != null && userId != null;
    }

    @Nullable
    public SpotifyApi getSpotifyApi() {
        return spotifyApi;
    }

    @Nullable
    public String getUserID() {
        return userId;
    }

    @Nullable
    public String getUserDisplayName() {
        return userDisplayName;
    }

    public void setUser(String id, @Nullable String displayName) {
        userId = id;
        userDisplayName = displayName;
    }

    /**
     * Restores the session from tokens saved by an earlier sign-in. Returns false when no complete
     * saved session exists, in which case the interactive sign-in flow is needed.
     */
    public boolean restoreFromSavedTokens() {
        SharedPreferences spotifyPrefs = SecurePrefs.get(appContext, PREFS);
        String accessToken = spotifyPrefs.getString("spotify_access_token", null);
        String refreshToken = spotifyPrefs.getString("spotify_refresh_token", null);
        String savedUserId = appContext.getSharedPreferences("TunaroPrefs", Context.MODE_PRIVATE)
                .getString("spotify_user_id", null);
        if (accessToken == null || refreshToken == null || savedUserId == null) {
            return false;
        }
        spotifyApi = buildApi(accessToken, refreshToken);
        setUser(savedUserId, spotifyPrefs.getString("spotify_display_name", null));
        Log.d(TAG, "Restored session for user: " + userDisplayName);
        return true;
    }

    /** Exchanges an OAuth authorization code for tokens, saves them and builds the API client. */
    public CompletableFuture<Void> exchangeCodeForTokens(String authCode) {
        return CompletableFuture.runAsync(() -> {
            try {
                JSONObject json = postTokenRequest("grant_type=authorization_code"
                        + "&code=" + URLEncoder.encode(authCode, "UTF-8")
                        + "&redirect_uri=" + URLEncoder.encode(redirectUri.toString(), "UTF-8"));
                String accessToken = json.getString("access_token");
                String refreshToken = json.getString("refresh_token");
                saveTokens(accessToken, refreshToken, json.optInt("expires_in", 3600));
                spotifyApi = buildApi(accessToken, refreshToken);
            } catch (Exception e) {
                Log.e(TAG, "Error exchanging code for tokens", e);
                throw new CompletionException(e);
            }
        }, executor);
    }

    public CompletableFuture<String> refreshAccessToken() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                SharedPreferences prefs = SecurePrefs.get(appContext, PREFS);
                String refreshToken = prefs.getString("spotify_refresh_token", null);
                if (refreshToken == null) {
                    throw new Exception("No refresh token available");
                }

                JSONObject json = postTokenRequest("grant_type=refresh_token"
                        + "&refresh_token=" + URLEncoder.encode(refreshToken, "UTF-8"));
                String newAccessToken = json.getString("access_token");
                int expiresIn = json.optInt("expires_in", 3600);

                // The response may rotate the refresh token; otherwise keep the existing one.
                if (json.has("refresh_token")) {
                    saveTokens(newAccessToken, json.getString("refresh_token"), expiresIn);
                } else {
                    prefs.edit()
                            .putString("spotify_access_token", newAccessToken)
                            .putInt("spotify_expires_in", expiresIn)
                            .putLong("spotify_expires_at", expiryTimestamp(expiresIn))
                            .apply();
                }

                SpotifyApi api = spotifyApi;
                if (api != null) {
                    api.setAccessToken(newAccessToken);
                }
                Log.d(TAG, "Successfully refreshed access token");
                return newAccessToken;
            } catch (Exception e) {
                Log.e(TAG, "Error refreshing access token", e);
                throw new RuntimeException(e);
            }
        }, executor);
    }

    /**
     * A token that is valid now. Never blocks: a still-valid token completes immediately, and an
     * expired one is handed straight to {@link #refreshAccessToken()}. Waiting on the refresh
     * from inside a task on {@link #executor} would deadlock, because the refresh is queued on
     * that same single thread behind the waiting task.
     */
    public CompletableFuture<String> getValidAccessToken() {
        SpotifyApi api = spotifyApi;
        String currentToken = api != null ? api.getAccessToken() : null;
        if (currentToken == null || isAccessTokenExpired()) {
            return refreshAccessToken();
        }
        return CompletableFuture.completedFuture(currentToken);
    }

    /**
     * Executes a Spotify Web API request, transparently refreshing the access token when needed.
     *
     * <p>Proactive: if the stored expiry deadline has (nearly) passed, the token is refreshed
     * before the request is built. Reactive: if the request still fails with an expired-token
     * error (e.g. the token was revoked early), it refreshes and retries once.
     *
     * <p>The request is supplied as a factory rather than a pre-built request because the
     * {@code Authorization: Bearer <token>} header is baked in at build time. After a refresh the
     * request must be rebuilt so it picks up the new token from {@link #getSpotifyApi()}.
     *
     * @param requestFactory builds a fresh request using the current access token (e.g.
     *                       {@code () -> session.getSpotifyApi().getTrack(id).build()})
     */
    public <T> CompletableFuture<T> executeWithTokenRefresh(Supplier<? extends AbstractRequest<T>> requestFactory) {
        CompletableFuture<Void> ready = isAccessTokenExpired()
                ? refreshAccessToken().thenApply(token -> null)
                : CompletableFuture.completedFuture(null);

        return ready
                .thenCompose(ignored -> requestFactory.get().executeAsync())
                .handle((result, throwable) -> {
                    if (throwable == null) {
                        return CompletableFuture.completedFuture(result);
                    }
                    if (!isTokenExpired(throwable)) {
                        return SpotifySession.<T>failedFuture(throwable);
                    }
                    Log.d(TAG, "Access token expired during API call — refreshing and retrying once");
                    return refreshAccessToken().thenCompose(token -> requestFactory.get().executeAsync());
                })
                .thenCompose(future -> future);
    }

    /**
     * A separate API client with its own connection manager, for bursts of concurrent calls that
     * would otherwise contend on the shared client's pool. Null when not signed in.
     */
    @Nullable
    public SpotifyApi buildFreshSpotifyApi() {
        SpotifyApi api = spotifyApi;
        if (api == null) return null;
        return buildApi(api.getAccessToken(), api.getRefreshToken());
    }

    // The pooling HTTP manager allows concurrent requests on a shared instance; the default
    // BasicHttpClientConnectionManager permits only one connection at a time and throws
    // "connection is still allocated" under parallel calls.
    private SpotifyApi buildApi(String accessToken, String refreshToken) {
        return new SpotifyApi.Builder()
                .setClientId(clientId)
                .setClientSecret(clientSecret)
                .setRedirectUri(redirectUri)
                .setAccessToken(accessToken)
                .setRefreshToken(refreshToken)
                .setHttpManager(new PoolingSpotifyHttpManager())
                .build();
    }

    // POSTs a form body to Spotify's token endpoint with client Basic auth; returns the JSON reply.
    private JSONObject postTokenRequest(String postData) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(TOKEN_URL).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            String credentials = clientId + ":" + clientSecret;
            connection.setRequestProperty("Authorization", "Basic " + android.util.Base64.encodeToString(
                    credentials.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP));

            try (OutputStream os = connection.getOutputStream()) {
                os.write(postData.getBytes(StandardCharsets.UTF_8));
            }

            int responseCode = connection.getResponseCode();
            if (responseCode == 200) {
                return new JSONObject(readAll(connection.getInputStream()));
            }
            throw new Exception("Token request failed (" + responseCode + "): "
                    + readAll(connection.getErrorStream()));
        } finally {
            connection.disconnect();
        }
    }

    private static String readAll(@Nullable InputStream stream) throws Exception {
        if (stream == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line.trim());
            }
            return sb.toString();
        }
    }

    private void saveTokens(String accessToken, String refreshToken, int expiresIn) {
        SecurePrefs.get(appContext, PREFS).edit()
                .putString("spotify_access_token", accessToken)
                .putString("spotify_refresh_token", refreshToken)
                .putInt("spotify_expires_in", expiresIn)
                .putLong("spotify_expires_at", expiryTimestamp(expiresIn))
                .apply();
        Log.d(TAG, "Saved access and refresh tokens (expires in " + expiresIn + " seconds)");
    }

    // Spotify returns expires_in (a duration in seconds); convert it to an absolute wall-clock
    // deadline so later checks can tell whether the token is still valid.
    private static long expiryTimestamp(int expiresIn) {
        return System.currentTimeMillis() + (expiresIn * 1000L);
    }

    private boolean isAccessTokenExpired() {
        long expiresAt = SecurePrefs.get(appContext, PREFS).getLong("spotify_expires_at", 0L);
        // No recorded expiry (e.g. a token saved by an older app version): treat as expired to
        // force one refresh and start tracking the deadline.
        if (expiresAt == 0L) return true;
        return System.currentTimeMillis() >= (expiresAt - TOKEN_EXPIRY_SKEW_MS);
    }

    private static boolean isTokenExpired(Throwable throwable) {
        Throwable cause = (throwable instanceof CompletionException && throwable.getCause() != null)
                ? throwable.getCause() : throwable;
        return cause instanceof UnauthorizedException;
    }

    private static <T> CompletableFuture<T> failedFuture(Throwable throwable) {
        CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(throwable);
        return future;
    }
}

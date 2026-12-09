package com.ca.tunaro.activites;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;

import com.bumptech.glide.Glide;
import com.ca.tunaro.BaseActivity;
import com.ca.tunaro.R;
import com.ca.tunaro.utils.SecurePrefs;

public class HomeActivity extends BaseActivity {
    private static final String TAG = "HomeActivity";

    private View searchBar;
    private View playbackBar;
    private EditText searchInput;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);

        searchBar = findViewById(R.id.search_bar);
        playbackBar = findViewById(R.id.playback_bar);
        searchInput = findViewById(R.id.search_input);

        setupClickListeners();
        setupProfileImage();
        setupSearchBarPosition();
    }

    private void setupProfileImage() {
        ImageView profileImage = findViewById(R.id.user_profile_image);
        SharedPreferences prefs = SecurePrefs.get(getApplicationContext(), "SpotifyPrefs");
        String imageUrl = prefs.getString("spotify_profile_image_url", null);
        if (imageUrl != null && profileImage != null) {
            Glide.with(this)
                    .load(imageUrl)
                    .circleCrop()
                    .into(profileImage);
        }
    }

    private void setupClickListeners() {
        findViewById(R.id.settings_icon).setOnClickListener(view -> {
            startActivity(new Intent(HomeActivity.this, SettingsActivity.class));
            overridePendingTransition(R.anim.slide_up_in, R.anim.no_animation);
        });
        findViewById(R.id.developer_icon).setOnClickListener(view ->
                startActivity(new Intent(HomeActivity.this, DeveloperActivity.class)));
        findViewById(R.id.playlists_button).setOnClickListener(view ->
                startActivity(new Intent(HomeActivity.this, PlaylistsActivity.class)));
        findViewById(R.id.rankings_button).setOnClickListener(view ->
                startActivity(new Intent(HomeActivity.this, RankingsActivity.class)));
    }

    /**
     * The bar is laid out at its search position; in the home state it is translated down
     * to sit just above the playback bar. Recomputed on every layout pass so a playback
     * bar that appears or changes height keeps the gap.
     */
    private void setupSearchBarPosition() {
        View root = findViewById(R.id.home_root);
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                searchBar.setTranslationY(homeOffset()));
    }

    /** Translation that moves the bar from its search position to its home position. */
    private float homeOffset() {
        int anchorTop = playbackBar.getVisibility() == View.GONE
                ? ((View) searchBar.getParent()).getHeight()
                : playbackBar.getTop();
        int gap = getResources().getDimensionPixelSize(R.dimen.search_bar_bottom_margin);
        return Math.max(0, anchorTop - gap - searchBar.getHeight() - searchBar.getTop());
    }
}

package com.ca.tunaro.adapters;

import android.annotation.SuppressLint;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.ImageView;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.ca.tunaro.R;
import com.ca.tunaro.managers.PlaybackManager;
import com.ca.tunaro.models.SongModel;

/**
 * Swipe anywhere on a song row to the right to toggle the song in the queue. Shared by
 * the playlist song rows and the Home search rows.
 *
 * <p>The album cover stays put; a green/red overlay wipes in from the cover's left edge,
 * tracking the swipe distance. The action commits once the swipe passes a threshold, then
 * the overlay eases out. Taps are never consumed here (the listener returns false), so the
 * views' own onTouchEvent still fires performClick and TalkBack's click path is untouched.
 * Calling performClick from the listener would double-fire the row click. Click handlers
 * call {@link #consumeClick()} first to swallow the click that trails a swipe.
 */
public final class QueueSwipeGesture implements View.OnTouchListener {

    /** Fraction of the row width a swipe must travel to commit. */
    private static final float COMMIT_FRACTION = 0.18f;
    private static final long SETTLE_MS = 150;

    public interface Host {
        /** The song bound to the row, or null while unbound. */
        @Nullable SongModel songAt();

        /** A committed swipe toggled {@code song} in the queue ({@code added} false = removed or refused). */
        void onQueueToggled(SongModel song, boolean added);

        /** The overlay finished fading out; refresh the queued indicator. */
        void onSwipeSettled();
    }

    private final View itemView;
    private final View overlay;
    private final ImageView icon;
    private final Host host;
    private final int touchSlop;
    private final int addColor;
    private final int removeColor;

    private float downX, downY;
    private boolean swiping;
    private int rowWidth;
    // Set true when a swipe gesture ends so the trailing click is ignored.
    private boolean consumedClick;

    private QueueSwipeGesture(View itemView, View overlay, ImageView icon, Host host) {
        this.itemView = itemView;
        this.overlay = overlay;
        this.icon = icon;
        this.host = host;
        this.touchSlop = ViewConfiguration.get(itemView.getContext()).getScaledTouchSlop();
        this.addColor = ContextCompat.getColor(itemView.getContext(), R.color.success);
        this.removeColor = ContextCompat.getColor(itemView.getContext(), R.color.danger);
    }

    /**
     * Attaches to the whole row and to the cover, so a swipe starting anywhere (cover
     * included) is captured while taps still work.
     */
    @SuppressLint("ClickableViewAccessibility")
    public static QueueSwipeGesture attach(View itemView, View cover, View overlay, ImageView icon, Host host) {
        QueueSwipeGesture gesture = new QueueSwipeGesture(itemView, overlay, icon, host);
        itemView.setOnTouchListener(gesture);
        cover.setOnTouchListener(gesture);
        return gesture;
    }

    /** True (and clears the flag) when the click being handled trails a swipe. */
    public boolean consumeClick() {
        if (!consumedClick) return false;
        consumedClick = false;
        return true;
    }

    /** Resets any in-progress swipe visuals; call when the row is (re)bound. */
    public void clearVisuals() {
        consumedClick = false;
        overlay.setVisibility(View.GONE);
        overlay.setClipBounds(null);
        overlay.setAlpha(1f);
        icon.setVisibility(View.GONE);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouch(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getRawX();
                downY = e.getRawY();
                swiping = false;
                rowWidth = itemView.getWidth();
                // A new touch begins: clear any stale suppression flag so it can never
                // outlive the gesture that set it.
                consumedClick = false;
                return false; // let click/long-press detection proceed

            case MotionEvent.ACTION_MOVE: {
                float dx = e.getRawX() - downX;
                float dy = e.getRawY() - downY;
                if (!swiping) {
                    if (dx > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                        SongModel song = host.songAt();
                        // The currently-playing song can't be queued or removed, so
                        // ignore swipes on its row entirely.
                        if (song != null && isCurrentSong(song)) {
                            return false;
                        }
                        swiping = true;
                        boolean removing = song != null
                                && PlaybackManager.getInstance().isInQueue(song);
                        overlay.getBackground().mutate().setTint(removing ? removeColor : addColor);
                        icon.setImageResource(removing
                                ? R.drawable.ic_queue_remove : R.drawable.ic_queue_add);
                        overlay.setAlpha(1f);
                        // Start fully clipped so the overlay never flashes across the
                        // whole cover on frame one.
                        overlay.setClipBounds(new Rect(0, 0, 0, overlay.getHeight()));
                        overlay.setVisibility(View.VISIBLE);
                        // Block the RecyclerView from stealing the gesture.
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    } else {
                        return false;
                    }
                }
                // Map the swipe distance across the row onto a 0..1 reveal of the
                // (stationary) cover-sized overlay.
                float reveal = rowWidth > 0
                        ? Math.max(0f, Math.min(1f, dx / (rowWidth * COMMIT_FRACTION))) : 0f;
                applyReveal(reveal);
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (!swiping) return false;
                // Only a real UP fires a trailing click to swallow; CANCEL produces no
                // click, so leaving the flag set would silently eat the next genuine tap.
                if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                    consumedClick = true;
                }
                float dx = e.getRawX() - downX;
                boolean committed = rowWidth > 0 && dx >= rowWidth * COMMIT_FRACTION
                        && e.getActionMasked() == MotionEvent.ACTION_UP;
                if (committed) {
                    SongModel song = host.songAt();
                    if (song != null) {
                        PlaybackManager pm = PlaybackManager.getInstance();
                        boolean added;
                        if (pm.isInQueue(song)) {
                            pm.removeFromQueue(song);
                            added = false;
                        } else {
                            added = pm.addToQueue(song);
                        }
                        host.onQueueToggled(song, added);
                    }
                }
                resetSwipe();
                swiping = false;
                return true;
            }
        }
        return false;
    }

    // Reveal the overlay over the cover from the left, clipped to `progress` of the
    // cover's width. The cover itself never moves.
    private void applyReveal(float progress) {
        int w = overlay.getWidth();
        int h = overlay.getHeight();
        if (w == 0 || h == 0) return;
        int revealW = (int) (w * progress);
        overlay.setClipBounds(new Rect(0, 0, revealW, h));
        // Fade the icon in across the swipe: 0% opacity at the start, full opacity once
        // the overlay covers half the cover.
        icon.setVisibility(View.VISIBLE);
        icon.setAlpha(Math.min(1f, progress / 0.5f));
    }

    private static boolean isCurrentSong(SongModel song) {
        SongModel current = PlaybackManager.getInstance().getCurrentSong();
        return current != null && song != null && current.getUri().equals(song.getUri());
    }

    // Fade the overlay out and refresh the queued indicator. The cover never moved, so
    // nothing to translate back.
    private void resetSwipe() {
        icon.animate().alpha(0f).setDuration(SETTLE_MS).withEndAction(() -> {
            icon.setVisibility(View.GONE);
            icon.setAlpha(1f);
        }).start();
        overlay.animate().alpha(0f).setDuration(SETTLE_MS).withEndAction(() -> {
            overlay.setVisibility(View.GONE);
            overlay.setAlpha(1f);
            overlay.setClipBounds(null);
            host.onSwipeSettled();
        }).start();
    }
}

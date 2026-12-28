package com.ca.tunaro.utils;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.view.View;
import android.view.ViewPropertyAnimator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Item animations for the Home search results.
 *
 * <ul>
 *   <li>{@link Mode#ENTER} (list going from empty to populated): rows slide up from below
 *       the list in a top-down stagger with a slight fade.</li>
 *   <li>{@link Mode#EXIT} (list going to empty): rows slide back down in a bottom-up stagger.</li>
 *   <li>{@link Mode#UPDATE} (anything else): moves are DefaultItemAnimator's; new rows fade
 *       in rising a short distance; removed rows fade out quickly.</li>
 * </ul>
 *
 * Set the mode just before dispatching the adapter change it describes. Rows that keep
 * their position are never touched, so an entry stagger still in flight carries on when
 * the next keystroke's update lands.
 */
public class SearchItemAnimator extends DefaultItemAnimator {

    public enum Mode { ENTER, UPDATE, EXIT }

    private static final long STAGGER_MS = 30;
    private static final long ENTER_MS = 250;
    private static final long EXIT_MS = 200;
    private static final long ADD_MS = 180;
    private static final long REMOVE_MS = 90;
    private static final long MOVE_MS = 200;
    private static final float ENTER_START_ALPHA = 0.4f;
    private static final float EXIT_END_ALPHA = 0.4f;

    private static final Interpolator DECELERATE = new PathInterpolator(0f, 0f, 0.2f, 1f);
    private static final Interpolator ACCELERATE = new PathInterpolator(0.4f, 0f, 1f, 1f);

    private final float addRisePx;
    private Mode mode = Mode.UPDATE;

    private final List<Pending> pendingAdds = new ArrayList<>();
    private final List<Pending> pendingExits = new ArrayList<>();
    private final List<RecyclerView.ViewHolder> runningAdds = new ArrayList<>();
    private final List<RecyclerView.ViewHolder> runningExits = new ArrayList<>();
    private boolean removalsThisPass;

    private static final class Pending {
        final RecyclerView.ViewHolder holder;
        final Mode mode;

        Pending(RecyclerView.ViewHolder holder, Mode mode) {
            this.holder = holder;
            this.mode = mode;
        }
    }

    public SearchItemAnimator(float addRisePx) {
        this.addRisePx = addRisePx;
        setSupportsChangeAnimations(false);
        setRemoveDuration(REMOVE_MS);
        setMoveDuration(MOVE_MS);
        setAddDuration(ADD_MS);
    }

    public void setMode(Mode mode) {
        this.mode = mode;
    }

    // ===== Adds =====

    @Override
    public boolean animateAdd(RecyclerView.ViewHolder holder) {
        endAnimation(holder);
        View v = holder.itemView;
        if (mode == Mode.ENTER) {
            // Park below the list until its turn; offset is set precisely at run time.
            v.setTranslationY(offscreenOffset(v));
            v.setAlpha(ENTER_START_ALPHA);
        } else {
            v.setTranslationY(addRisePx);
            v.setAlpha(0f);
        }
        pendingAdds.add(new Pending(holder, mode == Mode.ENTER ? Mode.ENTER : Mode.UPDATE));
        return true;
    }

    // ===== Removes =====

    @Override
    public boolean animateRemove(RecyclerView.ViewHolder holder) {
        if (mode == Mode.EXIT) {
            endAnimation(holder);
            pendingExits.add(new Pending(holder, Mode.EXIT));
            return true;
        }
        removalsThisPass = true;
        return super.animateRemove(holder);
    }

    // ===== Run =====

    @Override
    public void runPendingAnimations() {
        long addDelay = removalsThisPass ? REMOVE_MS / 2 : 0;
        removalsThisPass = false;
        super.runPendingAnimations();

        if (!pendingExits.isEmpty()) {
            List<Pending> exits = new ArrayList<>(pendingExits);
            pendingExits.clear();
            // Bottom row leaves first.
            Collections.sort(exits, (a, b) -> Integer.compare(b.holder.itemView.getTop(), a.holder.itemView.getTop()));
            for (int i = 0; i < exits.size(); i++) startExit(exits.get(i).holder, i * STAGGER_MS);
        }

        if (!pendingAdds.isEmpty()) {
            List<Pending> adds = new ArrayList<>(pendingAdds);
            pendingAdds.clear();
            // Top row arrives first.
            Collections.sort(adds, (a, b) -> Integer.compare(a.holder.itemView.getTop(), b.holder.itemView.getTop()));
            int staggerIndex = 0;
            for (Pending p : adds) {
                if (p.mode == Mode.ENTER) {
                    startEnter(p.holder, staggerIndex++ * STAGGER_MS);
                } else {
                    startAdd(p.holder, addDelay);
                }
            }
        }
    }

    private void startEnter(RecyclerView.ViewHolder holder, long delay) {
        View v = holder.itemView;
        v.setTranslationY(offscreenOffset(v));
        runningAdds.add(holder);
        animateTo(holder, v.animate().translationY(0f).alpha(1f)
                .setDuration(ENTER_MS).setStartDelay(delay).setInterpolator(DECELERATE), true);
    }

    private void startAdd(RecyclerView.ViewHolder holder, long delay) {
        runningAdds.add(holder);
        animateTo(holder, holder.itemView.animate().translationY(0f).alpha(1f)
                .setDuration(ADD_MS).setStartDelay(delay).setInterpolator(DECELERATE), true);
    }

    private void startExit(RecyclerView.ViewHolder holder, long delay) {
        View v = holder.itemView;
        runningExits.add(holder);
        animateTo(holder, v.animate().translationY(offscreenOffset(v)).alpha(EXIT_END_ALPHA)
                .setDuration(EXIT_MS).setStartDelay(delay).setInterpolator(ACCELERATE), false);
    }

    private void animateTo(RecyclerView.ViewHolder holder, ViewPropertyAnimator anim, boolean isAdd) {
        final View v = holder.itemView;
        anim.setListener(new AnimatorListenerAdapter() {
            private boolean done;

            @Override
            public void onAnimationStart(Animator animation) {
                if (isAdd) dispatchAddStarting(holder); else dispatchRemoveStarting(holder);
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                finish();
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                finish();
            }

            private void finish() {
                if (done) return;
                done = true;
                v.animate().setListener(null);
                v.setAlpha(1f);
                v.setTranslationY(0f);
                if (isAdd) {
                    runningAdds.remove(holder);
                    dispatchAddFinished(holder);
                } else {
                    runningExits.remove(holder);
                    dispatchRemoveFinished(holder);
                }
                if (!isRunning()) dispatchAnimationsFinished();
            }
        }).start();
    }

    /** Translation that puts {@code v} just below the bottom edge of its list. */
    private static float offscreenOffset(View v) {
        View parent = (View) v.getParent();
        int bottom = parent != null ? parent.getHeight() : v.getBottom() + v.getHeight();
        return Math.max(v.getHeight(), bottom - v.getTop());
    }

    // ===== Bookkeeping =====

    @Override
    public void endAnimation(@NonNull RecyclerView.ViewHolder holder) {
        View v = holder.itemView;
        if (removePending(pendingAdds, holder)) {
            v.setAlpha(1f);
            v.setTranslationY(0f);
            dispatchAddFinished(holder);
        }
        if (removePending(pendingExits, holder)) {
            v.setAlpha(1f);
            v.setTranslationY(0f);
            dispatchRemoveFinished(holder);
        }
        if (runningAdds.contains(holder) || runningExits.contains(holder)) {
            // The listener resets the view and dispatches the finish.
            v.animate().cancel();
        }
        super.endAnimation(holder);
    }

    @Override
    public void endAnimations() {
        for (Pending p : new ArrayList<>(pendingAdds)) endAnimation(p.holder);
        for (Pending p : new ArrayList<>(pendingExits)) endAnimation(p.holder);
        for (RecyclerView.ViewHolder h : new ArrayList<>(runningAdds)) h.itemView.animate().cancel();
        for (RecyclerView.ViewHolder h : new ArrayList<>(runningExits)) h.itemView.animate().cancel();
        super.endAnimations();
    }

    @Override
    public boolean isRunning() {
        return super.isRunning() || !pendingAdds.isEmpty() || !pendingExits.isEmpty()
                || !runningAdds.isEmpty() || !runningExits.isEmpty();
    }

    private static boolean removePending(List<Pending> list, RecyclerView.ViewHolder holder) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).holder == holder) {
                list.remove(i);
                return true;
            }
        }
        return false;
    }
}

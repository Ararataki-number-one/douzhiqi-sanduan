package org.fingerprintphone.mvp;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Critically-damped, restrained tactile motion & haptic micro-feedback helpers.
 * Zero bounce, zero plastic gimmicks, automatically honors ValueAnimator.areAnimatorsEnabled().
 */
final class TactileMotion {
    static final PathInterpolator EASE_OUT = new PathInterpolator(0.2f, 0f, 0f, 1f);
    private static final DecelerateInterpolator PRESS_EASE = new DecelerateInterpolator(1.6f);
    private static final ArgbEvaluator COLOR_EVALUATOR = new ArgbEvaluator();
    private static final Map<View, Animator> activeAnimators = new WeakHashMap<>();
    private static final Map<View, Animator> pulseAnimators = new WeakHashMap<>();

    private TactileMotion() {}

    /** Attaches physical press compression (never consumes touch events or alters hit bounds). */
    @SuppressLint("ClickableViewAccessibility")
    static void attachPress(View view, float pressedScale) {
        if (view == null) return;
        view.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (v.isEnabled() && ValueAnimator.areAnimatorsEnabled()) {
                    v.animate().cancel();
                    v.animate().scaleX(pressedScale).scaleY(pressedScale)
                            .setDuration(85)
                            .setInterpolator(PRESS_EASE)
                            .start();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (v.getScaleX() != 1f || v.getScaleY() != 1f) {
                    v.animate().cancel();
                    if (ValueAnimator.areAnimatorsEnabled()) {
                        v.animate().scaleX(1f).scaleY(1f)
                                .setDuration(210)
                                .setInterpolator(EASE_OUT)
                                .start();
                    } else {
                        v.setScaleX(1f);
                        v.setScaleY(1f);
                    }
                }
            }
            return false;
        });
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {}

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.animate().cancel();
                v.setScaleX(1f);
                v.setScaleY(1f);
            }
        });
    }

    static void hapticTick(View view) {
        if (view != null) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    }

    static void hapticTap(View view) {
        if (view != null) view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
    }

    static void hapticConfirm(View view) {
        if (view == null) return;
        int constant = Build.VERSION.SDK_INT >= 30
                ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.CONTEXT_CLICK;
        view.performHapticFeedback(constant);
    }

    static void hapticReject(View view) {
        if (view == null) return;
        int constant = Build.VERSION.SDK_INT >= 30
                ? HapticFeedbackConstants.REJECT : HapticFeedbackConstants.LONG_PRESS;
        view.performHapticFeedback(constant);
    }

    /** Restrained horizontal micro-shake for invalid confirmation or form input + reject haptic. */
    static void shakeError(View view) {
        if (view == null) return;
        hapticReject(view);
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        cancelTracked(view);
        float d = UiTheme.dp(view.getContext(), 5);
        ObjectAnimator shake = ObjectAnimator.ofFloat(view, View.TRANSLATION_X,
                0f, -d, d, -d * .6f, d * .6f, -d * .25f, 0f);
        shake.setDuration(260);
        shake.setInterpolator(EASE_OUT);
        shake.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                view.setTranslationX(0f);
                activeAnimators.remove(view);
            }
        });
        activeAnimators.put(view, shake);
        shake.start();
    }

    /** Crisp subtle pulse when a destructive CTA transitions to its armed crimson state. */
    static void settleArmed(View view) {
        if (view == null) return;
        hapticConfirm(view);
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        view.animate().cancel();
        view.setScaleX(0.978f);
        view.setScaleY(0.978f);
        view.animate().scaleX(1f).scaleY(1f).setDuration(190).setInterpolator(EASE_OUT).start();
    }

    /** Directional subtle crossfade when switching segmented detail tabs. */
    static void animateSectionSwap(View view, int direction) {
        if (view == null || !ValueAnimator.areAnimatorsEnabled()) return;
        float shift = UiTheme.dp(view.getContext(), 10) * (direction >= 0 ? 1f : -1f);
        view.animate().cancel();
        view.setAlpha(0.18f);
        view.setTranslationX(shift);
        view.animate().alpha(1f).translationX(0f).setDuration(190).setInterpolator(EASE_OUT).start();
    }

    /** Smoothly settles a newly revealed alert card or status block into place. */
    static void animateReveal(View view) {
        if (view == null) return;
        view.setVisibility(View.VISIBLE);
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setAlpha(1f);
            view.setTranslationY(0f);
            return;
        }
        view.animate().cancel();
        view.setAlpha(0f);
        view.setTranslationY(UiTheme.dp(view.getContext(), 8));
        view.animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(EASE_OUT).start();
    }

    /** Smooth height + opacity + vertical glide expansion for collapsible cards. */
    static void animateExpand(View view, Runnable onSettled) {
        if (view == null) return;
        cancelTracked(view);
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        View parent = view.getParent() instanceof View ? (View) view.getParent() : null;
        if (!ValueAnimator.areAnimatorsEnabled() || lp == null || parent == null || parent.getWidth() <= 0) {
            if (lp != null) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                view.setLayoutParams(lp);
            }
            view.setAlpha(1f);
            view.setTranslationY(0f);
            view.setVisibility(View.VISIBLE);
            if (onSettled != null) onSettled.run();
            return;
        }
        int startHeight = view.getVisibility() == View.VISIBLE ? Math.max(0, view.getHeight()) : 0;
        int availWidth = Math.max(0, parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight());
        view.measure(View.MeasureSpec.makeMeasureSpec(availWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int targetHeight = Math.max(1, view.getMeasuredHeight());
        float slideStart = -UiTheme.dp(view.getContext(), 6);
        lp.height = startHeight;
        view.setLayoutParams(lp);
        view.setAlpha(startHeight == 0 ? 0f : view.getAlpha());
        view.setTranslationY(startHeight == 0 ? slideStart : 0f);
        view.setVisibility(View.VISIBLE);

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(260);
        anim.setInterpolator(EASE_OUT);
        anim.addUpdateListener(v -> {
            float t = (float) v.getAnimatedValue();
            lp.height = Math.round(startHeight + (targetHeight - startHeight) * t);
            view.setLayoutParams(lp);
            view.setAlpha(Math.min(1f, t * 1.45f));
            view.setTranslationY(slideStart * (1f - t));
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (activeAnimators.get(view) == animation) activeAnimators.remove(view);
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                view.setLayoutParams(lp);
                view.setAlpha(1f);
                view.setTranslationY(0f);
                if (onSettled != null) onSettled.run();
            }
        });
        activeAnimators.put(view, anim);
        anim.start();
    }

    /** Smooth height + opacity fold collapse ending cleanly in View.GONE. */
    static void animateCollapse(View view) {
        if (view == null) return;
        cancelTracked(view);
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        int startHeight = view.getHeight();
        if (!ValueAnimator.areAnimatorsEnabled() || lp == null || view.getVisibility() != View.VISIBLE || startHeight <= 0) {
            if (lp != null) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                view.setLayoutParams(lp);
            }
            view.setAlpha(1f);
            view.setTranslationY(0f);
            view.setVisibility(View.GONE);
            return;
        }
        final boolean[] cancelled = {false};
        ValueAnimator anim = ValueAnimator.ofFloat(1f, 0f);
        anim.setDuration(210);
        anim.setInterpolator(EASE_OUT);
        anim.addUpdateListener(v -> {
            float t = (float) v.getAnimatedValue();
            lp.height = Math.max(0, Math.round(startHeight * t));
            view.setLayoutParams(lp);
            view.setAlpha(t);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (activeAnimators.get(view) == animation) activeAnimators.remove(view);
                if (!cancelled[0]) {
                    view.setVisibility(View.GONE);
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    view.setLayoutParams(lp);
                    view.setAlpha(1f);
                    view.setTranslationY(0f);
                }
            }
        });
        activeAnimators.put(view, anim);
        anim.start();
    }

    /** Calm breathing opacity pulse for an active verification step dot. */
    static void pulseStepDot(View dot) {
        if (dot == null) return;
        stopPulse(dot);
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        ObjectAnimator pulse = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.42f);
        pulse.setDuration(750);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.setInterpolator(EASE_OUT);
        pulseAnimators.put(dot, pulse);
        pulse.start();
    }

    static void stopPulse(View dot) {
        if (dot == null) return;
        Animator existing = pulseAnimators.remove(dot);
        if (existing != null) existing.cancel();
        dot.setAlpha(1f);
    }

    /** Crisp checkmark settle when a gate verification step passes. */
    static void popPassedDot(View dot) {
        if (dot == null) return;
        stopPulse(dot);
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        dot.animate().cancel();
        dot.setScaleX(0.80f);
        dot.setScaleY(0.80f);
        dot.animate().scaleX(1f).scaleY(1f).setDuration(190).setInterpolator(EASE_OUT).start();
    }

    /** Smoothly transitions a solid-color connector rail between two colors. */
    static void animateBackgroundColor(View view, int targetColor) {
        if (view == null) return;
        int startColor = view.getBackground() instanceof ColorDrawable
                ? ((ColorDrawable) view.getBackground()).getColor() : targetColor;
        if (startColor == targetColor || !ValueAnimator.areAnimatorsEnabled()) {
            view.setBackgroundColor(targetColor);
            return;
        }
        cancelTracked(view);
        ValueAnimator anim = ValueAnimator.ofObject(COLOR_EVALUATOR, startColor, targetColor);
        anim.setDuration(220);
        anim.setInterpolator(EASE_OUT);
        anim.addUpdateListener(v -> view.setBackgroundColor((int) v.getAnimatedValue()));
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (activeAnimators.get(view) == animation) activeAnimators.remove(view);
            }
        });
        activeAnimators.put(view, anim);
        anim.start();
    }

    private static void cancelTracked(View view) {
        Animator existing = activeAnimators.remove(view);
        if (existing != null) existing.cancel();
    }
}

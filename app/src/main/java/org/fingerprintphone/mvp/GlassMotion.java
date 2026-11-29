package org.fingerprintphone.mvp;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/** Native drawable press forwarding and lifecycle cleanup for Liquid Glass hosts. */
final class GlassMotion {
    private static final Set<View> hosts = Collections.newSetFromMap(new WeakHashMap<>());

    private GlassMotion() {}

    static void press(View view) {
        if (materialBackground(view) == null || !hosts.add(view)) return;
        view.setStateListAnimator(null);
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                Drawable background = materialBackground(v);
                if (background == null) return;
                background.setVisible(v.isShown() && v.getWindowVisibility() == View.VISIBLE, false);
                background.jumpToCurrentState();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                Drawable background = materialBackground(v);
                if (background == null) return;
                background.setVisible(false, false);
                background.jumpToCurrentState();
            }
        });
        reset(view);
    }

    static void reset(View view) {
        Drawable background = materialBackground(view);
        if (background != null) background.jumpToCurrentState();
    }

    static int[] childState(ViewGroup surface, int[] states) {
        boolean bound = false;
        boolean enabled = false;
        boolean pressed = false;
        for (int i = 0; i < surface.getChildCount(); i++) {
            View child = surface.getChildAt(i);
            if (!(child instanceof GlassActionButton)
                    || !((GlassActionButton) child).hasPressedSurface(surface)) {
                continue;
            }
            bound = true;
            if (child.getVisibility() != View.VISIBLE || !child.isEnabled()) continue;
            enabled = true;
            pressed |= child.isPressed();
        }
        if (!bound) return states;
        enabled &= surface.isEnabled();
        int count = 0;
        for (int state : states) {
            if (state == 0 || state == android.R.attr.state_pressed
                    || (state == android.R.attr.state_enabled && !enabled)) {
                continue;
            }
            states[count++] = state;
        }
        if (enabled && pressed) states[count++] = android.R.attr.state_pressed;
        while (count < states.length) states[count++] = 0;
        return states;
    }

    private static Drawable materialBackground(View view) {
        Drawable background = view == null ? null : view.getBackground();
        return hasMaterial(background) ? background : null;
    }

    private static boolean hasMaterial(Drawable drawable) {
        if (drawable instanceof LiquidGlassDrawable) return true;
        if (drawable instanceof LayerDrawable) {
            LayerDrawable layers = (LayerDrawable) drawable;
            for (int i = 0; i < layers.getNumberOfLayers(); i++) {
                if (hasMaterial(layers.getDrawable(i))) return true;
            }
        } else if (drawable instanceof InsetDrawable) {
            return hasMaterial(((InsetDrawable) drawable).getDrawable());
        }
        return false;
    }

    /** Native Button subclass forwarding press & hotspot coordinates to a shared Liquid Glass dock. */
    static final class GlassActionButton extends Button {
        private View pressedSurface;
        private float[] surfaceHotspot;

        GlassActionButton(Context context) {
            super(context);
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return Button.class.getName();
        }

        @Override
        public void setEnabled(boolean enabled) {
            super.setEnabled(enabled);
            if (!(getTag() instanceof UiTheme.ButtonStyle)) {
                setAlpha(enabled ? 1f : .45f);
            }
        }

        void pressedSurface(View surface) {
            if (pressedSurface == surface) return;
            View previous = pressedSurface;
            pressedSurface = surface;
            if (previous != null) previous.refreshDrawableState();
            forwardPressedState();
        }

        boolean hasPressedSurface(View surface) {
            return pressedSurface == surface;
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            forwardPressedState();
            if (!isShown() || getWindowVisibility() != VISIBLE) {
                GlassMotion.reset(this);
                resetHiddenSurface();
            }
        }

        private void forwardPressedState() {
            if (pressedSurface != null) pressedSurface.refreshDrawableState();
        }

        @Override
        public void drawableHotspotChanged(float x, float y) {
            super.drawableHotspotChanged(x, y);
            if (pressedSurface != null && getParent() == pressedSurface) {
                if (surfaceHotspot == null) surfaceHotspot = new float[2];
                surfaceHotspot[0] = x;
                surfaceHotspot[1] = y;
                getMatrix().mapPoints(surfaceHotspot);
                pressedSurface.drawableHotspotChanged(
                        surfaceHotspot[0] + getLeft() - pressedSurface.getScrollX(),
                        surfaceHotspot[1] + getTop() - pressedSurface.getScrollY());
            }
        }

        @Override
        public void onVisibilityAggregated(boolean visible) {
            super.onVisibilityAggregated(visible);
            forwardPressedState();
            if (!visible) {
                GlassMotion.reset(this);
                resetHiddenSurface();
            }
        }

        private void resetHiddenSurface() {
            if (pressedSurface != null
                    && (!pressedSurface.isShown() || pressedSurface.getWindowVisibility() != VISIBLE)) {
                GlassMotion.reset(pressedSurface);
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            if (pressedSurface != null) setPressed(false);
            super.onDetachedFromWindow();
            forwardPressedState();
        }
    }
}

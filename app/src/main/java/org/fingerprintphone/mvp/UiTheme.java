package org.fingerprintphone.mvp;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.Layout;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Quiet Apple neutral content surfaces paired with genuine API 33+ AGSL RuntimeShader
 * Liquid Glass navigation and floating controls (following yuanying-chat v2.1.18 optical craft).
 */
final class UiTheme {
    // Alabaster Porcelain (Light) + Machined Titanium Obsidian (Dark) + Surgical Signal Amber
    static final int BG_CANVAS = 0xFFF2F3F6;
    static final int BG_CANVAS_DARK = 0xFF0D0E12;
    static final int BG_CARD = 0xFFFFFFFF;
    static final int BG_CARD_DARK = 0xFF17191F;
    static final int BG_INSET = 0xFFF6F7F9;
    static final int BG_INSET_DARK = 0xFF1F222A;
    static final int BG_SECONDARY_BTN = 0xFFF1F2F5;
    static final int BG_SECONDARY_BTN_DARK = 0xFF232630;

    static final int BORDER_SUBTLE = 0xFFE4E6EC;
    static final int BORDER_SUBTLE_DARK = 0xFF2E323D;
    static final int BORDER_ACCENT = 0x26FF6B00;

    static final int PRIMARY = 0xFFFF6B00;
    static final int PRIMARY_DARK = 0xFFFF852E;
    static final int PRIMARY_INK = 0xFFB54200;
    static final int PRIMARY_INK_DARK = 0xFFFFAA66;
    static final int PRIMARY_PRESSED = 0xFF9C3800;
    static final int PRIMARY_DISABLED = 0x66FF6B00;
    static final int CTA_DARK = 0xFF16171A;
    static final int CTA_DARK_PRESSED = 0xFF292B31;
    static final int CTA_LIGHT_ON_DARK = 0xFFF2F3F6;
    static final int CTA_LIGHT_ON_DARK_PRESSED = 0xFFDCDFE6;
    static final int BLUE_SOFT = 0xFFFFF2E7;
    static final int BLUE_SOFT_DARK = 0xFF332215;
    static final int ICON_GRAPHITE = 0xFF2B2F38;
    static final int ICON_GRAPHITE_DARK = 0xFFD6DAE3;
    static final int ICON_TILE_NEUTRAL = 0xFFF3F4F7;
    static final int ICON_TILE_NEUTRAL_DARK = 0xFF272B36;

    static final int APPLE_GREEN = 0xFF15804E;
    static final int APPLE_GREEN_DARK = 0xFF34D38B;
    static final int APPLE_GREEN_SWITCH = 0xFF28C76F;

    static final int INK = 0xFF141518;
    static final int INK_DARK = 0xFFF3F4F7;
    static final int INK_SECONDARY = 0xFF565B66;
    static final int INK_SECONDARY_DARK = 0xFFA4AAB6;
    static final int INK_MUTED = 0xFF666B77;
    static final int INK_MUTED_DARK = 0xFF8B92A0;
    static final int GLASS_INK = 0xFF141518;
    static final int GLASS_MUTED = 0xC4141518;

    static final int WARNING = 0xFFA64B00;
    static final int WARNING_DARK = 0xFFFFA04D;
    static final int DANGER = 0xFFDC2626;
    static final int DANGER_DARK = 0xFFFF5C64;

    // True 6-tier variable-font optical weight ladder (minSdk 30 native NotoSansCJK + RobotoFlex axes)
    static final Typeface TYPE_REGULAR = Typeface.create(Typeface.DEFAULT, 400, false);
    static final Typeface TYPE_MEDIUM = Typeface.create(Typeface.DEFAULT, 500, false);
    static final Typeface TYPE_SEMIBOLD = Typeface.create(Typeface.DEFAULT, 600, false);
    static final Typeface TYPE_TITLE = Typeface.create(Typeface.DEFAULT, 650, false);
    static final Typeface TYPE_DISPLAY = Typeface.create(Typeface.DEFAULT, 700, false);
    static final Typeface TYPE_MONO = Typeface.create(Typeface.MONOSPACE, 500, false);

    enum Tone {
        OK(0x1415804E, 0xFF15804E, 0xFF15804E, 0x2415804E),
        INFO(0x14565B66, 0xFF565B66, 0xFF565B66, 0x22565B66),
        WARN(0x16FF6B00, 0xFFFF6B00, 0xFFB54200, 0x28FF6B00),
        DANGER(0x14DC2626, 0xFFDC2626, 0xFFDC2626, 0x26DC2626),
        NEUTRAL(0x0E565B66, 0xFF666B77, 0xFF565B66, 0x1A565B66);

        final int fill;
        final int accent;
        final int ink;
        final int stroke;

        Tone(int fill, int accent, int ink, int stroke) {
            this.fill = fill;
            this.accent = accent;
            this.ink = ink;
            this.stroke = stroke;
        }
    }

    enum ButtonStyle {
        PRIMARY,
        SECONDARY,
        TONAL,
        DANGER,
        NAV_BACK,
        LIST_ROW,
        LIST_ROW_EXTERNAL,
        LIST_ROW_DANGER;

        boolean isListRow() {
            return this == LIST_ROW || this == LIST_ROW_EXTERNAL || this == LIST_ROW_DANGER;
        }
    }

    enum IconKind {
        BACK_LEFT,
        CHEVRON_RIGHT,
        ARROW_UP_RIGHT,
        CHEVRON_DOWN,
        CHEVRON_UP,
        ARROW_RIGHT_SM,
        CHECK,
        ALERT,
        SHIELD_NODE,
        RADAR,
        ARCHIVE,
        LOCK_SPACE
    }

    enum StepState {
        WAITING,
        ACTIVE,
        PASSED,
        BLOCKED
    }

    static final class DockScaffold {
        final LinearLayout header;
        final LinearLayout content;
        final GlassBackdrop backdrop;
        final GlassDock dock;
        final LinearLayout footer;
        final ScrollView scroll;

        DockScaffold(LinearLayout header, LinearLayout content, GlassBackdrop backdrop,
                     GlassDock dock, LinearLayout footer, ScrollView scroll) {
            this.header = header;
            this.content = content;
            this.backdrop = backdrop;
            this.dock = dock;
            this.footer = footer;
            this.scroll = scroll;
        }
    }

    private UiTheme() {}

    static boolean isDark(Context context) {
        if (context == null) return false;
        int mode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    static int canvasColor(boolean dark) {
        return dark ? BG_CANVAS_DARK : BG_CANVAS;
    }

    static int resolveColor(Context context, int color) {
        if (!isDark(context)) return color;
        return switch (color) {
            case INK -> INK_DARK;
            case INK_SECONDARY -> INK_SECONDARY_DARK;
            case INK_MUTED -> INK_MUTED_DARK;
            case APPLE_GREEN -> APPLE_GREEN_DARK;
            case WARNING -> WARNING_DARK;
            case DANGER -> DANGER_DARK;
            case 0xFF7B212A -> 0xFFFFB4B8;
            case PRIMARY -> PRIMARY_DARK;
            case PRIMARY_INK -> PRIMARY_INK_DARK;
            case ICON_GRAPHITE -> ICON_GRAPHITE_DARK;
            case BG_CANVAS -> BG_CANVAS_DARK;
            case BG_CARD -> BG_CARD_DARK;
            case BG_INSET -> BG_INSET_DARK;
            case BG_SECONDARY_BTN -> BG_SECONDARY_BTN_DARK;
            case BORDER_SUBTLE -> BORDER_SUBTLE_DARK;
            case BLUE_SOFT -> BLUE_SOFT_DARK;
            default -> color;
        };
    }

    static int ink(Context context) {
        return isDark(context) ? INK_DARK : INK;
    }

    static int inkSecondary(Context context) {
        return isDark(context) ? INK_SECONDARY_DARK : INK_SECONDARY;
    }

    static int inkMuted(Context context) {
        return isDark(context) ? INK_MUTED_DARK : INK_MUTED;
    }

    static int primary(Context context) {
        return isDark(context) ? PRIMARY_DARK : PRIMARY;
    }

    static int primaryInk(Context context) {
        return isDark(context) ? PRIMARY_INK_DARK : PRIMARY_INK;
    }

    static int cardBg(Context context) {
        return isDark(context) ? BG_CARD_DARK : BG_CARD;
    }

    static int hairline(Context context) {
        return isDark(context) ? 0x1AFFFFFF : 0x14111827;
    }

    static int toneAccent(Context context, Tone tone) {
        if (!isDark(context)) return tone.accent;
        return switch (tone) {
            case OK -> APPLE_GREEN_DARK;
            case INFO -> INK_SECONDARY_DARK;
            case WARN -> PRIMARY_DARK;
            case DANGER -> DANGER_DARK;
            case NEUTRAL -> INK_MUTED_DARK;
        };
    }

    static int toneInk(Context context, Tone tone) {
        if (!isDark(context)) return tone.ink;
        return switch (tone) {
            case OK -> APPLE_GREEN_DARK;
            case INFO -> INK_SECONDARY_DARK;
            case WARN -> PRIMARY_INK_DARK;
            case DANGER -> DANGER_DARK;
            case NEUTRAL -> INK_SECONDARY_DARK;
        };
    }

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static <T extends TextView> T tabular(T view) {
        view.setFontFeatureSettings("tnum");
        return view;
    }

    static <T extends TextView> T mono(T view) {
        view.setTypeface(TYPE_MONO);
        view.setFontFeatureSettings("tnum, zero");
        view.setLetterSpacing(-0.015f);
        return view;
    }

    /** Optical single-line & heading metric lock (removes legacy Roboto extra vertical drift on API 30+). */
    static void crisp(TextView view) {
        view.setIncludeFontPadding(false);
        if (Build.VERSION.SDK_INT >= 28) view.setFallbackLineSpacing(true);
        view.setLineSpacing(0f, 1f);
    }

    /** Airy Swiss/Apple editorial line-height & balanced CJK wrapping for multi-line prose and banners. */
    static void readable(TextView view) {
        view.setIncludeFontPadding(false);
        if (Build.VERSION.SDK_INT >= 28) view.setFallbackLineSpacing(true);
        view.setLineSpacing(dp(view.getContext(), 3.5f), 1.08f);
        view.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        view.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
    }

    static LinearLayout scaffold(Activity activity, CharSequence title, CharSequence subtitle, boolean showBack) {
        return createScaffold(activity, title, subtitle, showBack, false).content;
    }

    static DockScaffold scaffoldWithHeader(Activity activity, CharSequence title, CharSequence subtitle,
                                          boolean showBack) {
        return createScaffold(activity, title, subtitle, showBack, false);
    }

    static DockScaffold scaffoldWithDock(Activity activity) {
        return createScaffold(activity, null, null, false, true);
    }

    static DockScaffold scaffoldWithDock(Activity activity, CharSequence title, CharSequence subtitle, boolean showBack) {
        return createScaffold(activity, title, subtitle, showBack, true);
    }

    @SuppressWarnings("deprecation")
    private static DockScaffold createScaffold(Activity activity, CharSequence title, CharSequence subtitle,
                                               boolean showBack, boolean withDock) {
        boolean dark = isDark(activity);
        int canvas = canvasColor(dark);
        Window window = activity.getWindow();
        if (window != null) {
            window.setDecorFitsSystemWindows(false);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            window.setNavigationBarContrastEnforced(false);
            window.setBackgroundDrawable(new ColorDrawable(canvas));
        }

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(canvas);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        root.setDefaultFocusHighlightEnabled(false);
        root.requestFocus();

        int hPad = dp(activity, 20);
        LinearLayout headerHost = new LinearLayout(activity);
        headerHost.setOrientation(LinearLayout.VERTICAL);
        headerHost.setClipChildren(false);
        headerHost.setClipToPadding(false);
        ColorDrawable headerFrost = new ColorDrawable(dark ? 0xFF13151C : 0xFFF7F8FA);
        headerFrost.setAlpha(0);
        headerHost.setBackground(headerFrost);
        headerHost.setPadding(hPad, dp(activity, 10), hPad, dp(activity, 10));
        if (title != null) {
            populateSubpageHeader(activity, headerHost, title, subtitle, showBack);
        }
        root.addView(headerHost, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Scroll-linked architectural header seam: invisible at rest, glides in crisply as cards pass underneath
        View headerSeam = new View(activity);
        headerSeam.setBackgroundColor(dark ? 0x24FFFFFF : 0x18111827);
        headerSeam.setAlpha(0f);
        headerSeam.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(headerSeam, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(activity, .5f))));

        // Workspace container: clipped native backdrop beneath unclipped floating AGSL glass controls
        FrameLayout workspace = new FrameLayout(activity);
        workspace.setClipChildren(false);
        workspace.setClipToPadding(false);

        FrameLayout viewport = new FrameLayout(activity);
        viewport.setClipChildren(true);
        viewport.setClipToPadding(true);
        workspace.addView(viewport, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        GlassBackdrop backdrop = new GlassBackdrop(activity);
        backdrop.setBackgroundColor(canvas);
        viewport.addView(backdrop, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setDefaultFocusHighlightEnabled(false);

        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        int topContentPad = dp(activity, 12);
        int baseBottomPad = dp(activity, withDock ? 24 : 36);
        outer.setPadding(hPad, topContentPad, hPad, baseBottomPad);

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        int windowWidth = activity.getWindowManager().getCurrentWindowMetrics().getBounds().width();
        int maxContentWidth = dp(activity, 560);
        LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(
                Math.min(maxContentWidth, Math.max(0, windowWidth - hPad * 2)),
                LinearLayout.LayoutParams.WRAP_CONTENT);
        outer.addView(content, contentParams);
        scroll.addView(outer, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        backdrop.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Soft top scroll-edge dissolve prevents harsh horizontal clipping of scrolled cards under sticky headers
        View topFade = new View(activity);
        topFade.setBackground(new TopScrollEdgeDrawable(dark));
        topFade.setAlpha(0.18f);
        topFade.setClickable(false);
        topFade.setFocusable(false);
        topFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        workspace.addView(topFade, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(activity, 22), Gravity.TOP));

        float seamRange = Math.max(1f, dp(activity, 18));
        float morphRange = Math.max(1f, dp(activity, 56));
        float subShiftPx = dp(activity, 2.5f);
        View[] cachedHeaderViews = new View[2];
        scroll.setOnScrollChangeListener((v, sx, sy, osx, osy) -> {
            float seam = Math.max(0f, Math.min(1f, sy / seamRange));
            headerSeam.setAlpha(seam);
            headerFrost.setAlpha(Math.round(255f * seam));
            topFade.setAlpha(0.18f + 0.82f * seam);

            float raw = Math.max(0f, Math.min(1f, sy / morphRange));
            float morph = raw * raw * (3f - 2f * raw);
            if (cachedHeaderViews[0] == null) cachedHeaderViews[0] = headerHost.findViewWithTag("header-title");
            if (cachedHeaderViews[1] == null) cachedHeaderViews[1] = headerHost.findViewWithTag("header-subtitle");
            View titleView = cachedHeaderViews[0];
            if (titleView != null && titleView.getHeight() > 0) {
                titleView.setPivotX(0f);
                titleView.setPivotY(titleView.getHeight() * .5f);
                float scale = 1f - 0.11f * morph;
                titleView.setScaleX(scale);
                titleView.setScaleY(scale);
            }
            View subView = cachedHeaderViews[1];
            if (subView != null) {
                subView.setAlpha(1f - 0.56f * morph);
                subView.setTranslationY(-subShiftPx * morph);
            }
        });

        LinearLayout footer = null;
        GlassDock dock = null;
        View subpageBottomFade = null;
        if (withDock) {
            footer = new LinearLayout(activity);
            footer.setOrientation(LinearLayout.VERTICAL);
            footer.setGravity(Gravity.CENTER_HORIZONTAL);
            footer.setClipChildren(false);
            footer.setClipToPadding(false);
            footer.setClickable(true);
            footer.setFocusable(false);
            footer.setBackground(new ScrollEdgeDrawable(dark));
            footer.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 12));

            int dockHeightDp = navHeightDp(activity);
            int radiusDp = (dockHeightDp + 1) / 2;
            dock = new GlassDock(activity, true);
            dock.setPadding(dp(activity, 5), dp(activity, 2), dp(activity, 5), dp(activity, 2));
            dock.setBackground(glassSurface(activity, radiusDp));
            GlassMotion.press(dock);

            int maxDockWidth = dp(activity, 336);
            int minDockWidth = dp(activity, 248);
            LinearLayout.LayoutParams dockLp = new LinearLayout.LayoutParams(
                    Math.min(maxDockWidth, Math.max(minDockWidth, windowWidth - dp(activity, 44))),
                    dp(activity, dockHeightDp));
            footer.addView(dock, dockLp);
            workspace.addView(footer, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

            backdrop.bindControls(footer);
            backdrop.setScrollEdge(footer);

            LinearLayout finalFooter = footer;
            footer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (b - t != ob - ot) {
                    int bottom = baseBottomPad + Math.max(0, finalFooter.getHeight());
                    if (outer.getPaddingBottom() != bottom) {
                        outer.setPadding(outer.getPaddingLeft(), outer.getPaddingTop(),
                                outer.getPaddingRight(), bottom);
                    }
                }
            });
        } else {
            // Subtle gesture-bar dissolve prevents scrolled subpage buttons colliding with the system pill
            subpageBottomFade = new View(activity);
            subpageBottomFade.setBackground(new ScrollEdgeDrawable(dark));
            subpageBottomFade.setClickable(false);
            subpageBottomFade.setFocusable(false);
            subpageBottomFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            workspace.addView(subpageBottomFade, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, dp(activity, 28), Gravity.BOTTOM));
        }

        root.addView(workspace, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        activity.setContentView(root);

        LinearLayout finalFooter = footer;
        GlassDock finalDock = dock;
        View finalSubpageFade = subpageBottomFade;
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            headerHost.setPadding(hPad + bars.left, dp(activity, 10) + bars.top,
                    hPad + bars.right, dp(activity, 10));
            int footerHeight = finalFooter == null ? 0 : finalFooter.getHeight();
            int bottomPad = baseBottomPad + (finalFooter == null ? bars.bottom : footerHeight);
            outer.setPadding(hPad + bars.left, topContentPad, hPad + bars.right, bottomPad);
            if (finalSubpageFade != null) {
                ViewGroup.LayoutParams flp = finalSubpageFade.getLayoutParams();
                int fadeHeight = Math.max(dp(activity, 16), bars.bottom + dp(activity, 4));
                if (flp.height != fadeHeight) {
                    flp.height = fadeHeight;
                    finalSubpageFade.setLayoutParams(flp);
                }
            }
            int curWidth = activity.getWindowManager().getCurrentWindowMetrics().getBounds().width();
            int targetWidth = Math.min(maxContentWidth,
                    Math.max(0, curWidth - (hPad + bars.left) - (hPad + bars.right)));
            if (contentParams.width != targetWidth) {
                contentParams.width = targetWidth;
                content.setLayoutParams(contentParams);
            }
            if (finalFooter != null && finalDock != null) {
                finalFooter.setPadding(dp(activity, 16) + bars.left, dp(activity, 8),
                        dp(activity, 16) + bars.right, dp(activity, 12) + bars.bottom);
                ViewGroup.LayoutParams dlp = finalDock.getLayoutParams();
                int dockWidth = Math.min(dp(activity, 336),
                        Math.max(dp(activity, 248), curWidth - dp(activity, 44) - bars.left - bars.right));
                if (dlp.width != dockWidth) {
                    dlp.width = dockWidth;
                    finalDock.setLayoutParams(dlp);
                }
            }
            applyLightSystemBars(view);
            return insets;
        });

        return new DockScaffold(headerHost, content, backdrop, dock, footer, scroll);
    }

    private static int navHeightDp(Context context) {
        return Math.max(64, (int) Math.ceil(44 + 20 * context.getResources().getConfiguration().fontScale));
    }

    static void applyLightSystemBars(View view) {
        WindowInsetsController controller = view.getWindowInsetsController();
        if (controller != null) {
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            controller.setSystemBarsAppearance(isDark(view.getContext()) ? 0 : mask, mask);
        }
    }

    /** Real GPU AGSL Liquid Glass material wrapped in hotspot-forwarding RippleDrawable. */
    static Drawable glassSurface(Context context, int radiusDp) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(context, Math.max(0, radiusDp - LiquidGlassDrawable.INSET_DP)));
        InsetDrawable opticalMask = new InsetDrawable(mask, dp(context, LiquidGlassDrawable.INSET_DP)) {
            @Override
            public boolean getPadding(Rect padding) {
                padding.setEmpty();
                return false;
            }
        };
        return new GlassRipple(new LiquidGlassDrawable(context, radiusDp), opticalMask);
    }

    /** Floating 50dp circular AGSL Liquid Glass icon orb (Back, +, Refresh, More). */
    static Button glassIconButton(Context context, String glyph, CharSequence description, Runnable action) {
        GlassIconButton button = new GlassIconButton(context, glyph, description);
        button.setBackground(glassSurface(context, 25));
        GlassMotion.press(button);
        TactileMotion.attachPress(button, 0.92f);
        button.setOnClickListener(v -> {
            TactileMotion.hapticTap(v);
            action.run();
        });
        return button;
    }

    /** Refined compact filter chip button (36dp optical plate in 48dp hit target, dark-aware). */
    static Button linkButton(Context context, CharSequence label, Runnable action) {
        boolean dark = isDark(context);
        Button button = new GlassMotion.GlassActionButton(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(13f);
        button.setTextColor(dark ? INK_DARK : ICON_GRAPHITE);
        button.setTypeface(TYPE_MEDIUM);
        button.setGravity(Gravity.CENTER);
        crisp(button);
        button.setMinWidth(dp(context, 48));
        button.setMinimumWidth(dp(context, 48));
        button.setMinHeight(dp(context, 48));
        button.setMinimumHeight(dp(context, 48));
        button.setPadding(dp(context, 12), dp(context, 6), dp(context, 10), dp(context, 6));
        button.setStateListAnimator(null);
        button.setCompoundDrawablesRelative(null, null,
                WorkspaceIcons.sized(context, "chevron-down", inkMuted(context), 13f), null);
        button.setCompoundDrawablePadding(dp(context, 4));
        GradientDrawable plate = fillRounded(context, dark ? 0xFF1E2129 : Color.WHITE, 999);
        plate.setStroke(Math.max(1, dp(context, .6f)), dark ? 0x24FFFFFF : 0x18111827);
        int vInset = dp(context, 6);
        InsetDrawable opticalPlate = new InsetDrawable(plate, 0, vInset, 0, vInset) {
            @Override
            public boolean getPadding(Rect padding) {
                padding.setEmpty();
                return false;
            }
        };
        InsetDrawable opticalMask = new InsetDrawable(fillRounded(context, Color.WHITE, 999), 0, vInset, 0, vInset) {
            @Override
            public boolean getPadding(Rect padding) {
                padding.setEmpty();
                return false;
            }
        };
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x1EFFFFFF : 0x12111827),
                opticalPlate, opticalMask));
        TactileMotion.attachPress(button, 0.94f);
        button.setOnClickListener(v -> {
            TactileMotion.hapticTick(v);
            action.run();
        });
        return button;
    }

    /** Add one destination button into a floating bottom AGSL Liquid Glass GlassDock. */
    static Button addDockDestination(Context context, GlassDock dock, String glyph, CharSequence label,
                                     boolean selected, Runnable action) {
        GlassMotion.GlassActionButton button = new GlassMotion.GlassActionButton(context);
        button.setText(label);
        button.setContentDescription(label);
        button.setAllCaps(false);
        button.setTextSize(11.5f);
        button.setLetterSpacing(0.015f);
        button.setGravity(Gravity.CENTER);
        button.setSingleLine(false);
        button.setMaxLines(1);
        button.setHorizontallyScrolling(false);
        button.setEllipsize(null);
        crisp(button);
        button.setMinWidth(dp(context, 48));
        button.setMinimumWidth(dp(context, 48));
        button.setPadding(dp(context, 2), dp(context, 8), dp(context, 2), dp(context, 8));
        button.setStateListAnimator(null);
        button.setBackground(new InsetDrawable(new ColorDrawable(Color.TRANSPARENT),
                dp(context, LiquidGlassDrawable.INSET_DP + 1)) {
            @Override
            public boolean getPadding(Rect padding) {
                padding.setEmpty();
                return false;
            }
        });
        int iconDp = 20;
        int iconSize = dp(context, iconDp);
        WorkspaceIcons.Icon icon = WorkspaceIcons.drawable(glyph,
                selected ? primary(context) : inkSecondary(context), selected);
        icon.setBounds(0, 0, iconSize, iconSize);
        button.setCompoundDrawables(null, icon, null, null);
        button.setCompoundDrawablePadding(dp(context, 4));
        button.addOnLayoutChangeListener((v, l, t, r, bottom, ol, ot, or, ob) -> centerDockContents((Button) v));
        TactileMotion.attachPress(button, 0.95f);
        button.setOnClickListener(v -> action.run());
        dock.addView(button, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        button.pressedSurface(dock);
        setDockButtonSelected(button, selected);
        return button;
    }

    static void setDockButtonSelected(Button button, boolean selected) {
        Context context = button.getContext();
        boolean dark = isDark(context);
        int idle = dark ? 0xFFB8BECB : INK_SECONDARY;
        button.setSelected(selected);
        button.setTextColor(selected ? ink(context) : idle);
        button.setTypeface(selected ? TYPE_SEMIBOLD : TYPE_MEDIUM);
        Drawable top = button.getCompoundDrawables()[1];
        if (top instanceof WorkspaceIcons.Icon) {
            WorkspaceIcons.Icon icon = (WorkspaceIcons.Icon) top;
            icon.color = selected ? primary(context) : idle;
            icon.solid = selected;
            icon.invalidateSelf();
        }
        button.invalidate();
    }

    private static void centerDockContents(Button button) {
        Drawable icon = button.getCompoundDrawables()[1];
        Layout layout = button.getLayout();
        if (icon == null || layout == null || button.getHeight() == 0) return;
        int block = icon.getBounds().height() + button.getCompoundDrawablePadding() + layout.getHeight();
        int spare = Math.max(0, button.getHeight() - block);
        int top = spare / 2;
        int bottom = spare - top;
        if (button.getPaddingTop() != top || button.getPaddingBottom() != bottom) {
            button.setPadding(dp(button.getContext(), 2), top, dp(button.getContext(), 2), bottom);
        }
    }

    private static void populateSubpageHeader(Activity activity, LinearLayout headerHost,
                                              CharSequence title, CharSequence subtitle, boolean showBack) {
        if (!showBack) {
            addBrandBar(activity, headerHost, title, subtitle);
            return;
        }
        LinearLayout topRow = new LinearLayout(activity);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.TOP);
        topRow.setClipChildren(false);
        topRow.setClipToPadding(false);
        headerHost.addView(topRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        Button back = glassIconButton(activity, "back", "返回", activity::finish);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48));
        bp.setMarginEnd(dp(activity, 10));
        topRow.addView(back, bp);

        LinearLayout copy = new LinearLayout(activity);
        copy.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        // Aligns 22.5sp Display title optical center precisely with 48dp circular glass Back orb center
        copyLp.topMargin = dp(activity, 10);
        topRow.addView(copy, copyLp);

        TextView heading = new TextView(activity);
        heading.setTag("header-title");
        heading.setText(title);
        heading.setTextSize(22.5f);
        heading.setLetterSpacing(-0.026f);
        heading.setTextColor(ink(activity));
        heading.setTypeface(TYPE_DISPLAY);
        crisp(heading);
        heading.setMaxLines(2);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        heading.setAccessibilityHeading(true);
        copy.addView(heading);

        if (subtitle != null && subtitle.length() > 0) {
            TextView sub = new TextView(activity);
            sub.setTag("header-subtitle");
            sub.setText(subtitle);
            sub.setTextSize(12.5f);
            sub.setLetterSpacing(0.004f);
            sub.setTextColor(inkSecondary(activity));
            sub.setTypeface(TYPE_REGULAR);
            readable(sub);
            sub.setPadding(0, dp(activity, 5), 0, 0);
            copy.addView(sub);
        }
    }

    /** Large Display workspace title header locked to identical 48dp title-row & subtitle Y-baseline across all 4 tabs. */
    static LinearLayout addBrandBar(Activity activity, LinearLayout headerHost, CharSequence titleText,
                                    CharSequence subtitleText) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(activity, 48));
        row.setClipChildren(false);
        row.setClipToPadding(false);
        headerHost.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(activity);
        title.setTag("header-title");
        title.setText(titleText);
        title.setTextSize(32f);
        title.setLetterSpacing(-0.032f);
        title.setTextColor(ink(activity));
        title.setTypeface(TYPE_DISPLAY);
        crisp(title);
        title.setAccessibilityHeading(true);
        row.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (subtitleText != null && subtitleText.length() > 0) {
            TextView sub = new TextView(activity);
            sub.setTag("header-subtitle");
            sub.setText(subtitleText);
            sub.setTextSize(13f);
            sub.setLetterSpacing(0.005f);
            sub.setTextColor(inkSecondary(activity));
            sub.setTypeface(TYPE_REGULAR);
            crisp(sub);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            sp.topMargin = dp(activity, 2);
            headerHost.addView(sub, sp);
        }
        return row;
    }

    /** Crisp concentric recessed segmented control with smoothly gliding machined indicator thumb. */
    static LinearLayout createSegmentedBar(Context context, LinearLayout headerHost, String[] labels,
                                           int selectedIndex, Button[] outButtons,
                                           java.util.function.IntConsumer onSelect) {
        boolean dark = isDark(context);
        SegmentedControlLayout bar = new SegmentedControlLayout(context, selectedIndex);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(context, 3), dp(context, 3), dp(context, 3), dp(context, 3));
        GradientDrawable track = fillRounded(context, dark ? 0xFF14161C : 0xFFE6E8EE, 12);
        track.setStroke(Math.max(1, dp(context, .5f)), dark ? 0x1AFFFFFF : 0x0C111827);
        bar.setBackground(track);
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            Button tab = new Button(context);
            tab.setText(labels[i]);
            tab.setContentDescription(labels[i]);
            tab.setAllCaps(false);
            tab.setTextSize(13.5f);
            tab.setGravity(Gravity.CENTER);
            tab.setSingleLine(true);
            tab.setEllipsize(TextUtils.TruncateAt.END);
            crisp(tab);
            tab.setMinWidth(0);
            tab.setMinimumWidth(0);
            tab.setMinHeight(0);
            tab.setMinimumHeight(0);
            tab.setPadding(dp(context, 4), dp(context, 6), dp(context, 4), dp(context, 6));
            tab.setStateListAnimator(null);
            tab.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x16FFFFFF : 0x10111827),
                    new ColorDrawable(Color.TRANSPARENT), fillRounded(context, Color.WHITE, 9)));
            tab.setOnClickListener(v -> {
                TactileMotion.hapticTick(v);
                onSelect.accept(index);
            });
            bar.addView(tab, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
            if (outButtons != null && i < outButtons.length) outButtons[i] = tab;
        }
        bar.selectIndex(selectedIndex, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 44));
        lp.topMargin = dp(context, 10);
        headerHost.addView(bar, lp);
        return bar;
    }

    static void setSegmentedTabSelected(Button tab, boolean selected) {
        Context context = tab.getContext();
        tab.setSelected(selected);
        tab.setTextColor(selected ? ink(context) : inkSecondary(context));
        tab.setTypeface(selected ? TYPE_SEMIBOLD : TYPE_MEDIUM);
        if (selected && tab.getParent() instanceof SegmentedControlLayout) {
            SegmentedControlLayout bar = (SegmentedControlLayout) tab.getParent();
            int index = bar.indexOfChild(tab);
            if (index >= 0) bar.selectIndex(index, true);
        }
        tab.invalidate();
    }

    /** Machined segmented track drawing a single gliding indicator pill underneath native tab buttons. */
    static final class SegmentedControlLayout extends LinearLayout {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF thumb = new RectF();
        private final RectF lip = new RectF();
        private final RectF edge = new RectF();
        private final float density;
        private final boolean dark;
        private final float radius;
        private int selectedIndex;
        private ValueAnimator slideAnim;

        SegmentedControlLayout(Context context, int initialIndex) {
            super(context);
            this.selectedIndex = initialIndex;
            this.density = context.getResources().getDisplayMetrics().density;
            this.dark = isDark(context);
            this.radius = dp(context, 9);
        }

        void selectIndex(int index, boolean animate) {
            int count = getChildCount();
            if (index < 0 || index >= count) return;
            boolean changed = index != selectedIndex;
            selectedIndex = index;
            Context context = getContext();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                if (child instanceof Button) {
                    Button b = (Button) child;
                    boolean sel = i == index;
                    b.setSelected(sel);
                    b.setTextColor(sel ? ink(context) : inkSecondary(context));
                    b.setTypeface(sel ? TYPE_SEMIBOLD : TYPE_MEDIUM);
                }
            }
            View target = getChildAt(index);
            if (!isLaidOut() || target.getWidth() <= 0 || thumb.isEmpty() || !animate
                    || !changed || !ValueAnimator.areAnimatorsEnabled()) {
                snapThumb(target);
                return;
            }
            if (slideAnim != null) slideAnim.cancel();
            final float startLeft = thumb.left;
            final float startRight = thumb.right;
            final float endLeft = target.getLeft();
            final float endRight = target.getRight();
            final float top = target.getTop();
            final float bottom = target.getBottom();
            slideAnim = ValueAnimator.ofFloat(0f, 1f);
            slideAnim.setDuration(230);
            slideAnim.setInterpolator(TactileMotion.EASE_OUT);
            slideAnim.addUpdateListener(v -> {
                float t = (float) v.getAnimatedValue();
                thumb.set(startLeft + (endLeft - startLeft) * t, top,
                        startRight + (endRight - startRight) * t, bottom);
                invalidate();
            });
            slideAnim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (slideAnim == animation) slideAnim = null;
                }
            });
            slideAnim.start();
        }

        private void snapThumb(View target) {
            if (slideAnim != null) {
                slideAnim.cancel();
                slideAnim = null;
            }
            if (target != null && target.getWidth() > 0) {
                thumb.set(target.getLeft(), target.getTop(), target.getRight(), target.getBottom());
            } else {
                thumb.setEmpty();
            }
            invalidate();
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            if (slideAnim == null && selectedIndex >= 0 && selectedIndex < getChildCount()) {
                snapThumb(getChildAt(selectedIndex));
            }
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            if (!thumb.isEmpty()) {
                float r = Math.min(radius, Math.min(thumb.width(), thumb.height()) * .5f);
                paint.setStyle(Paint.Style.FILL);
                // Crisp 1dp resting bottom contact lip
                lip.set(thumb.left + .5f * density, thumb.top + .8f * density,
                        thumb.right - .5f * density, thumb.bottom + .8f * density);
                paint.setColor(dark ? 0x3A000000 : 0x0C111827);
                canvas.drawRoundRect(lip, r, r, paint);
                // Indicator face (distinct elevated titanium slate in dark mode)
                paint.setColor(dark ? 0xFF313644 : Color.WHITE);
                canvas.drawRoundRect(thumb, r, r, paint);
                // 0.6dp machined hairline rim + subtle dark-mode overhead titanium ridge catchlight
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(.6f * density);
                paint.setColor(dark ? 0x30FFFFFF : 0x16111827);
                edge.set(thumb);
                edge.inset(.3f * density, .3f * density);
                canvas.drawRoundRect(edge, Math.max(0f, r - .3f * density),
                        Math.max(0f, r - .3f * density), paint);
                if (dark && edge.width() > r * 2f) {
                    paint.setStrokeWidth(.65f * density);
                    paint.setColor(0x3CFFFFFF);
                    canvas.drawLine(edge.left + r, edge.top + .2f * density,
                            edge.right - r, edge.top + .2f * density, paint);
                }
                paint.setStyle(Paint.Style.FILL);
            }
            super.dispatchDraw(canvas);
        }

        @Override
        protected void onDetachedFromWindow() {
            if (slideAnim != null) {
                slideAnim.cancel();
                slideAnim = null;
            }
            super.onDetachedFromWindow();
        }
    }

    static LinearLayout addBrandBar(Activity activity, LinearLayout content, CharSequence subtitle) {
        return addBrandBar(activity, content, activity.getText(R.string.app_name), subtitle);
    }

    /** Quiet Apple paper-white card (22dp radius, 0.5dp subtle hairline, zero drop shadow). */
    static LinearLayout card(Context context, LinearLayout parent) {
        return createCard(context, parent, false, false);
    }

    static LinearLayout card(Context context, LinearLayout parent, int ignoredAccent) {
        return createCard(context, parent, true, false);
    }

    /** Featured Apple Hero card with whisper corner tints and calm pure-white reading center. */
    static LinearLayout heroGlassCard(Context context, LinearLayout parent) {
        return createCard(context, parent, true, false);
    }

    private static LinearLayout createCard(Context context, LinearLayout parent, boolean featured, boolean selected) {
        LinearLayout block = new LinearLayout(context);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(dp(context, 18), dp(context, 16), dp(context, 18), dp(context, 16));
        block.setBackground(cardDrawable(context, featured, selected));
        block.setElevation(0f);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(context, 12);
        parent.addView(block, params);
        return block;
    }

    /** Apple Settings grouped card container (clipToOutline, zero inner vertical padding, zero drop shadow). */
    static LinearLayout settingsGroup(Context context, LinearLayout parent) {
        LinearLayout group = new LinearLayout(context);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setBackground(cardDrawable(context, false, false));
        group.setClipToOutline(true);
        group.setElevation(0f);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(context, 12);
        parent.addView(group, params);
        return group;
    }

    /** Authentic Apple Settings section caption above a grouped card. */
    static LinearLayout settingsSection(Context context, LinearLayout parent, CharSequence title, CharSequence scope) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(context, 4), dp(context, parent.getChildCount() == 0 ? 4 : 10),
                dp(context, 4), dp(context, 7));
        TextView heading = new TextView(context);
        heading.setText(title);
        heading.setTextSize(12.5f);
        heading.setLetterSpacing(0.03f);
        heading.setTypeface(TYPE_SEMIBOLD);
        heading.setTextColor(inkSecondary(context));
        crisp(heading);
        heading.setAccessibilityHeading(true);
        row.addView(heading, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (scope != null && scope.length() > 0) {
            TextView hint = new TextView(context);
            hint.setText(scope);
            hint.setTextSize(11.5f);
            hint.setTypeface(TYPE_MEDIUM);
            hint.setTextColor(inkMuted(context));
            crisp(hint);
            row.addView(hint, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        parent.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /** Apple Settings-style grouped action Button with 32dp icon badge, chevron, and inset divider (dark-aware). */
    static Button settingsRowButton(Context context, LinearLayout group, String glyph, int glyphTint,
                                    CharSequence title, boolean external, Runnable action) {
        boolean dark = isDark(context);
        if (group.getChildCount() > 0) {
            View line = new View(context);
            line.setBackgroundColor(dark ? 0x1AFFFFFF : BORDER_SUBTLE);
            line.setAlpha(dark ? 1f : .55f);
            line.setTag("settings-divider");
            line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(context, .5f)));
            lp.setMarginStart(dp(context, 62));
            lp.setMarginEnd(dp(context, 16));
            group.addView(line, lp);
        }
        int resolvedTint = resolveColor(context, glyphTint);
        Button button = new GlassMotion.GlassActionButton(context);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextSize(15f);
        button.setTypeface(TYPE_MEDIUM);
        button.setTextColor(glyphTint == DANGER ? resolveColor(context, DANGER) : ink(context));
        crisp(button);
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setMinHeight(dp(context, 56));
        button.setMinimumHeight(dp(context, 56));
        button.setPadding(dp(context, 16), dp(context, 11), dp(context, 16), dp(context, 11));
        button.setStateListAnimator(null);
        int badgeSurface = glyphTint == DANGER ? (dark ? 0xFF2E181B : 0xFFFFF1F2)
                : glyphTint == APPLE_GREEN ? (dark ? 0xFF14281E : 0xFFEEF9F2)
                : glyphTint == ICON_GRAPHITE ? (dark ? ICON_TILE_NEUTRAL_DARK : ICON_TILE_NEUTRAL)
                : (dark ? BLUE_SOFT_DARK : BLUE_SOFT);
        Drawable startBadge = WorkspaceIcons.badgedTile(context, glyph, resolvedTint, badgeSurface,
                glyphTint == ICON_GRAPHITE || dark ? 255 : 220);
        Drawable endChevron = WorkspaceIcons.sized(context,
                external ? "arrow-up-right" : "chevron-right", inkMuted(context), 15f);
        button.setCompoundDrawablesRelative(startBadge, null, endChevron, null);
        button.setCompoundDrawablePadding(dp(context, 14));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x16FFFFFF : 0x10111827),
                new ColorDrawable(Color.TRANSPARENT), fillRounded(context, Color.WHITE, 0)));
        button.setOnClickListener(v -> {
            TactileMotion.hapticTick(v);
            action.run();
        });
        group.addView(button, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return button;
    }

    /** Hides leading or duplicate dividers when grouped rows dynamically hide. */
    static void syncSettingsDividers(LinearLayout group) {
        if (group == null) return;
        boolean seenVisibleRow = false;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if ("settings-divider".equals(child.getTag())) {
                boolean hasNextVisible = false;
                for (int j = i + 1; j < group.getChildCount(); j++) {
                    View next = group.getChildAt(j);
                    if (!"settings-divider".equals(next.getTag()) && next.getVisibility() == View.VISIBLE) {
                        hasNextVisible = true;
                        break;
                    }
                }
                child.setVisibility(seenVisibleRow && hasNextVisible ? View.VISIBLE : View.GONE);
            } else if (child.getVisibility() == View.VISIBLE) {
                seenVisibleRow = true;
            }
        }
    }

    static LinearLayout surfaceCard(Context context, LinearLayout parent, int fill, int stroke) {
        boolean dark = isDark(context);
        int resolvedFill = dark && fill == 0xFFFFF7F7 ? 0xFF26171A : resolveColor(context, fill);
        int resolvedStroke = dark && stroke == 0x24C52A3A ? 0x42FF6B72 : stroke;
        LinearLayout block = new LinearLayout(context);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(dp(context, 18), dp(context, 16), dp(context, 18), dp(context, 16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(resolvedFill);
        bg.setCornerRadius(dp(context, 20));
        bg.setStroke(Math.max(1, dp(context, .75f)), resolvedStroke);
        block.setBackground(bg);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(context, 12);
        parent.addView(block, params);
        return block;
    }

    static LinearLayout insetBox(Context context, LinearLayout parent) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12));
        box.setBackground(new RecessedBoxDrawable(context));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(context, 4);
        params.bottomMargin = dp(context, 10);
        parent.addView(box, params);
        return box;
    }

    /** Soft tonal environment identity emblem matching yuanying-chat EnvironmentWorkspaceStyle.Emblem. */
    static View environmentEmblem(Context context, String glyph, int accent, int sizeDp, int radiusDp) {
        return new EmblemView(context, glyph, resolveColor(context, accent), sizeDp, radiusDp);
    }

    /** Compatibility alias returning an ImageView-based soft tonal shield emblem. */
    static ImageView shieldEmblem(Context context, int sizeDp, int radiusDp) {
        boolean dark = isDark(context);
        int accent = primary(context);
        ImageView view = new ImageView(context);
        int bg = mix(dark ? BG_CARD_DARK : Color.WHITE, accent, dark ? 0.16f : 0.085f);
        GradientDrawable tile = new GradientDrawable();
        tile.setColor(bg);
        tile.setCornerRadius(dp(context, radiusDp));
        tile.setStroke(Math.max(1, dp(context, .5f)), (accent & 0x00FFFFFF) | (dark ? 0x30000000 : 0x1C000000));
        view.setBackground(tile);
        int pad = dp(context, Math.max(8f, sizeDp * 0.22f));
        view.setPadding(pad, pad, pad, pad);
        view.setImageDrawable(WorkspaceIcons.drawable("shield", accent, false));
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    /** Vertical route node-and-line row matching yuanying-chat NetworkWorkspaceStyle.routeMark. */
    static TextView addRouteTimelineRow(Context context, LinearLayout parent, int index, boolean last,
                                        CharSequence label, CharSequence value, int valueColor) {
        return addRouteTimelineRow(context, parent, index, last, label, value, valueColor,
                index == 0 ? PRIMARY : (valueColor == APPLE_GREEN ? APPLE_GREEN : INK_MUTED));
    }

    static TextView addRouteTimelineRow(Context context, LinearLayout parent, int index, boolean last,
                                        CharSequence label, CharSequence value, int valueColor, int dotColor) {
        LinearLayout stage = new LinearLayout(context);
        stage.setOrientation(LinearLayout.HORIZONTAL);
        stage.setGravity(Gravity.TOP);
        stage.setMinimumHeight(dp(context, 28));

        View marker = new RouteMarkView(context, index, last, resolveColor(context, dotColor));
        stage.addView(marker, new LinearLayout.LayoutParams(dp(context, 18), LinearLayout.LayoutParams.MATCH_PARENT));

        TextView labelView = new TextView(context);
        labelView.setText(label);
        labelView.setTextSize(12.5f);
        labelView.setTypeface(TYPE_REGULAR);
        labelView.setTextColor(inkSecondary(context));
        labelView.setSingleLine(true);
        crisp(labelView);
        labelView.setPadding(dp(context, 3), dp(context, 3.5f), dp(context, 12), dp(context, 4));
        stage.addView(labelView, new LinearLayout.LayoutParams(dp(context, 64), LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView valueView = new TextView(context);
        valueView.setText(value);
        valueView.setTextSize(13f);
        valueView.setTypeface(valueColor == APPLE_GREEN || valueColor == WARNING ? TYPE_SEMIBOLD : TYPE_REGULAR);
        valueView.setTextColor(resolveColor(context, valueColor));
        readable(valueView);
        valueView.setPadding(0, dp(context, 2f), 0, dp(context, 4));
        stage.addView(valueView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        parent.addView(stage, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return valueView;
    }

    static void setRouteTimelineRowLast(TextView valueView, boolean last) {
        if (valueView == null || !(valueView.getParent() instanceof LinearLayout)) return;
        LinearLayout stage = (LinearLayout) valueView.getParent();
        if (stage.getChildCount() > 0 && stage.getChildAt(0) instanceof RouteMarkView) {
            ((RouteMarkView) stage.getChildAt(0)).setLast(last);
        }
    }

    static TextView cardHeading(Context context, CharSequence text, float sizeSp, int color) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(sizeSp);
        view.setLetterSpacing(-0.015f);
        view.setTextColor(resolveColor(context, color));
        view.setTypeface(TYPE_SEMIBOLD);
        crisp(view);
        return view;
    }

    static TextView sectionTitle(Context context, LinearLayout parent, CharSequence label) {
        TextView view = new TextView(context);
        view.setText(label);
        view.setTextSize(16f);
        view.setLetterSpacing(-0.015f);
        view.setTextColor(ink(context));
        view.setTypeface(TYPE_SEMIBOLD);
        crisp(view);
        view.setAccessibilityHeading(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(context, 10);
        parent.addView(view, params);
        return view;
    }

    static TextView text(Context context, LinearLayout parent, CharSequence value, float sizeSp, int color) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTypeface(TYPE_REGULAR);
        view.setTextColor(resolveColor(context, color));
        readable(view);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(context, 8);
        parent.addView(view, params);
        return view;
    }

    /** Precision instrument halo-dot live status readout without bulky capsule clutter. */
    static TextView pill(Context context, CharSequence label, Tone tone) {
        TextView view = tabular(new TextView(context));
        view.setText(label);
        view.setTextSize(12f);
        view.setLetterSpacing(0.01f);
        view.setTypeface(TYPE_SEMIBOLD);
        crisp(view);
        view.setSingleLine(true);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(dp(context, 2), dp(context, 2), dp(context, 2), dp(context, 2));
        applyPillTone(context, view, tone);
        return view;
    }

    /** Crisp hairline technical metadata badge (tabular numerals, tracked SemiBold, dark-aware). */
    static TextView chip(Context context, CharSequence label, Tone tone) {
        boolean dark = isDark(context);
        TextView view = tabular(new TextView(context));
        view.setText(label);
        view.setTextSize(11f);
        view.setLetterSpacing(0.025f);
        view.setTypeface(TYPE_SEMIBOLD);
        crisp(view);
        view.setSingleLine(true);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(dp(context, 8.5f), dp(context, 4f), dp(context, 8.5f), dp(context, 4f));
        view.setTextColor(tone == Tone.NEUTRAL ? inkSecondary(context) : toneInk(context, tone));
        GradientDrawable bg = fillRounded(context, dark ? 0xFF21242D : 0xFFF7F8FA, 7);
        bg.setStroke(Math.max(1, dp(context, .55f)), dark ? 0x24FFFFFF : 0x1A111827);
        view.setBackground(bg);
        return view;
    }

    static void applyPillTone(Context context, TextView pill, Tone tone) {
        pill.setTextColor(toneInk(context, tone));
        boolean halo = tone == Tone.OK || tone == Tone.WARN || tone == Tone.DANGER;
        Drawable dot = new HaloDotDrawable(context, toneAccent(context, tone), halo);
        int size = dp(context, halo ? 10f : 6f);
        dot.setBounds(0, 0, size, size);
        pill.setCompoundDrawablesRelative(dot, null, null, null);
        pill.setCompoundDrawablePadding(dp(context, halo ? 4.5f : 5.5f));
        pill.setBackground(null);
    }

    static TextView glassTag(Context context, CharSequence label) {
        return chip(context, label, Tone.NEUTRAL);
    }

    static TextView banner(Context context, LinearLayout parent, CharSequence value, Tone tone) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(13f);
        readable(view);
        view.setPadding(dp(context, 20), dp(context, 10), dp(context, 13), dp(context, 10));
        applyBannerTone(context, view, tone);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(context, 4);
        params.bottomMargin = dp(context, 10);
        parent.addView(view, params);
        return view;
    }

    static void applyBannerTone(Context context, TextView banner, Tone tone) {
        boolean dark = isDark(context);
        int bg = switch (tone) {
            case OK -> dark ? 0xFF13261E : 0xFFF4FBF7;
            case INFO -> dark ? 0xFF1E2129 : 0xFFF6F7FA;
            case WARN -> dark ? 0xFF281D14 : 0xFFFFFAF4;
            case DANGER -> dark ? 0xFF2B1619 : 0xFFFFF6F6;
            case NEUTRAL -> dark ? 0xFF1E2129 : 0xFFF6F7FA;
        };
        int barColor = switch (tone) {
            case OK -> dark ? APPLE_GREEN_DARK : APPLE_GREEN;
            case INFO -> inkMuted(context);
            case WARN -> primary(context);
            case DANGER -> dark ? DANGER_DARK : DANGER;
            case NEUTRAL -> dark ? BORDER_SUBTLE_DARK : BORDER_SUBTLE;
        };
        int border = switch (tone) {
            case OK -> dark ? 0x2E34D38B : 0x2415804E;
            case WARN -> dark ? 0x38FF852E : 0x28FF6B00;
            case DANGER -> dark ? 0x3EFF5C64 : 0x26DC2626;
            case INFO, NEUTRAL -> dark ? 0x18FFFFFF : 0x12111827;
        };
        banner.setTextColor(tone == Tone.DANGER ? (dark ? 0xFFFFB4B8 : DANGER)
                : tone == Tone.OK ? (dark ? APPLE_GREEN_DARK : APPLE_GREEN)
                : (dark ? 0xFFD0D5DF : INK_SECONDARY));
        banner.setBackground(new AccentBannerDrawable(context, bg, border, barColor));
    }

    static TextView kvRow(Context context, LinearLayout parent, CharSequence key, CharSequence initialValue,
                          boolean showDivider) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(context, 11), 0, dp(context, 11));

        TextView keyView = new TextView(context);
        keyView.setText(key);
        keyView.setTextSize(13f);
        keyView.setTypeface(TYPE_REGULAR);
        keyView.setTextColor(isDark(context) ? 0xFFD4D8E2 : INK_SECONDARY);
        crisp(keyView);
        keyView.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.42f);
        kp.setMarginEnd(dp(context, 8));
        row.addView(keyView, kp);

        TextView valView = tabular(new TextView(context));
        valView.setText(initialValue);
        valView.setTextSize(13f);
        valView.setTextColor(ink(context));
        valView.setTypeface(TYPE_MEDIUM);
        crisp(valView);
        valView.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        valView.setGravity(Gravity.END);
        row.addView(valView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.58f));

        parent.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        if (showDivider) {
            divider(context, parent);
        }
        return valView;
    }

    static void divider(Context context, LinearLayout parent) {
        boolean dark = isDark(context);
        View line = new View(context);
        line.setBackgroundColor(dark ? 0x15FFFFFF : 0x11111827);
        line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        parent.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(context, .5f))));
    }

    static void applyStepVisual(Context context, TextView dot, int number, TextView badge,
                                CharSequence label, StepState state) {
        boolean dark = isDark(context);
        switch (state) {
            case PASSED -> {
                dot.setText("✓");
                dot.setTextColor(dark ? APPLE_GREEN_DARK : APPLE_GREEN);
                dot.setBackground(fillRounded(context, dark ? 0x2634D38B : 0x1A1C7C48, 999));
                badge.setText(label);
                badge.setTextColor(dark ? APPLE_GREEN_DARK : APPLE_GREEN);
                badge.setTypeface(TYPE_SEMIBOLD);
            }
            case ACTIVE -> {
                dot.setText(String.valueOf(number));
                dot.setTextColor(primaryInk(context));
                dot.setBackground(fillRounded(context, dark ? BLUE_SOFT_DARK : BLUE_SOFT, 999));
                badge.setText(label);
                badge.setTextColor(primaryInk(context));
                badge.setTypeface(TYPE_SEMIBOLD);
            }
            case BLOCKED -> {
                dot.setText("!");
                dot.setTextColor(dark ? DANGER_DARK : DANGER);
                dot.setBackground(fillRounded(context, dark ? 0x28FF6B72 : 0x1AC52A3A, 999));
                badge.setText(label);
                badge.setTextColor(dark ? DANGER_DARK : DANGER);
                badge.setTypeface(TYPE_SEMIBOLD);
            }
            default -> {
                dot.setText(String.valueOf(number));
                dot.setTextColor(inkMuted(context));
                dot.setBackground(fillRounded(context, dark ? BG_SECONDARY_BTN_DARK : BG_INSET, 999));
                badge.setText(label);
                badge.setTextColor(inkMuted(context));
                badge.setTypeface(TYPE_REGULAR);
            }
        }
    }

    static Button button(Context context, LinearLayout parent, CharSequence label,
                         ButtonStyle style, Runnable action) {
        if (style.isListRow() && parent.getChildCount() > 0) {
            View previous = parent.getChildAt(parent.getChildCount() - 1);
            if (previous instanceof Button && previous.getTag() instanceof ButtonStyle
                    && ((ButtonStyle) previous.getTag()).isListRow()) {
                divider(context, parent);
            }
        }
        Button btn = createButton(context, label, style);
        // Secondary button directly on canvas gets a crisp flat card hairline plate (zero shadow).
        if (style == ButtonStyle.SECONDARY && parent.getBackground() == null) {
            boolean dark = isDark(context);
            GradientDrawable surface = fillRounded(context, dark ? BG_CARD_DARK : Color.WHITE, 12);
            surface.setStroke(Math.max(1, dp(context, .65f)), dark ? 0x20FFFFFF : 0x18111827);
            btn.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x18FFFFFF : 0x12111827),
                    opticalButtonInset(context, surface),
                    opticalButtonInset(context, fillRounded(context, Color.WHITE, 12))));
            btn.setElevation(0f);
        }
        btn.setOnClickListener(v -> {
            if (style == ButtonStyle.PRIMARY || style == ButtonStyle.TONAL || style == ButtonStyle.DANGER) {
                TactileMotion.hapticTap(v);
            } else {
                TactileMotion.hapticTick(v);
            }
            action.run();
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (!style.isListRow()) {
            params.topMargin = dp(context, 2);
            params.bottomMargin = dp(context, 4);
        }
        parent.addView(btn, params);
        return btn;
    }

    static void twoColumnButtons(Context context, LinearLayout parent,
                                 CharSequence leftLabel, ButtonStyle leftStyle, Runnable leftAction,
                                 CharSequence rightLabel, ButtonStyle rightStyle, Runnable rightAction) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(context, 2);
        rp.bottomMargin = dp(context, 6);
        parent.addView(row, rp);

        Button left = createButton(context, leftLabel, leftStyle);
        left.setTextSize(14f);
        left.setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8));
        left.setOnClickListener(v -> {
            TactileMotion.hapticTick(v);
            leftAction.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginEnd(dp(context, 8));
        row.addView(left, lp);

        Button right = createButton(context, rightLabel, rightStyle);
        right.setTextSize(14f);
        right.setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8));
        right.setOnClickListener(v -> {
            TactileMotion.hapticTick(v);
            rightAction.run();
        });
        row.addView(right, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
    }

    static Button createButton(Context context, CharSequence label, ButtonStyle style) {
        Button btn = new GlassMotion.GlassActionButton(context);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setStateListAnimator(null);
        btn.setBackgroundTintList(null);
        btn.setTag(style);
        crisp(btn);
        styleButton(context, btn, style, 10);
        if (!style.isListRow() && style != ButtonStyle.NAV_BACK) {
            TactileMotion.attachPress(btn, 0.978f);
        }
        return btn;
    }

    /** Keeps 48dp accessible hit target while presenting a tailored 42dp precision button face. */
    private static Drawable opticalButtonInset(Context context, Drawable inner) {
        int v = dp(context, 3);
        return new InsetDrawable(inner, 0, v, 0, v) {
            @Override
            public boolean getPadding(Rect padding) {
                padding.setEmpty();
                return false;
            }
        };
    }

    static void styleButton(Context context, Button btn, ButtonStyle style, int radiusDp) {
        boolean dark = isDark(context);
        btn.setTag(style);
        // Concentric 12dp machined corners inside 20dp cards (never bloated pill capsules, zero bevel/shadow)
        int effectiveRadius = 12;
        btn.setElevation(0f);
        if (style.isListRow()) {
            btn.setTextSize(14.5f);
            btn.setTypeface(TYPE_MEDIUM);
            btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            btn.setMinHeight(dp(context, 50));
            btn.setMinimumHeight(dp(context, 50));
            btn.setPadding(dp(context, 2), dp(context, 11), dp(context, 2), dp(context, 11));
            btn.setTextColor(new ColorStateList(
                    new int[][]{{-android.R.attr.state_enabled}, {}},
                    new int[]{inkMuted(context),
                            style == ButtonStyle.LIST_ROW_DANGER ? resolveColor(context, DANGER) : ink(context)}));
            btn.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x16FFFFFF : 0x10111827),
                    new ColorDrawable(Color.TRANSPARENT), fillRounded(context, Color.WHITE, 10)));
            String glyph = style == ButtonStyle.LIST_ROW_EXTERNAL ? "arrow-up-right" : "chevron-right";
            int iconColor = style == ButtonStyle.LIST_ROW_DANGER ? resolveColor(context, DANGER) : inkMuted(context);
            btn.setCompoundDrawablesRelative(null, null,
                    WorkspaceIcons.sized(context, glyph, iconColor, 15f), null);
            btn.setCompoundDrawablePadding(dp(context, 8));
            return;
        }
        boolean emphasized = style == ButtonStyle.PRIMARY || style == ButtonStyle.TONAL || style == ButtonStyle.DANGER;
        btn.setTextSize(14.5f);
        btn.setTypeface(emphasized ? TYPE_SEMIBOLD : TYPE_MEDIUM);
        btn.setLetterSpacing(emphasized ? 0.015f : 0.01f);
        btn.setGravity(Gravity.CENTER);
        btn.setMinHeight(dp(context, 48));
        btn.setMinimumHeight(dp(context, 48));
        btn.setPadding(dp(context, 16), dp(context, 9), dp(context, 16), dp(context, 9));
        btn.setCompoundDrawablesRelative(null, null, null, null);
        Drawable mask = opticalButtonInset(context, fillRounded(context, Color.WHITE, effectiveRadius));
        switch (style) {
            case PRIMARY -> {
                btn.setTextColor(new ColorStateList(
                        new int[][]{{-android.R.attr.state_enabled}, {}},
                        new int[]{dark ? 0xFF949BA9 : INK_MUTED, dark ? 0xFF111216 : Color.WHITE}));
                GradientDrawable enabledBg = fillRounded(context, dark ? CTA_LIGHT_ON_DARK : CTA_DARK, effectiveRadius);
                enabledBg.setStroke(Math.max(1, dp(context, .5f)), dark ? 0x18000000 : 0x16FFFFFF);
                GradientDrawable pressedBg = fillRounded(context,
                        dark ? CTA_LIGHT_ON_DARK_PRESSED : CTA_DARK_PRESSED, effectiveRadius);
                GradientDrawable disabledBg = fillRounded(context, dark ? 0xFF21242D : 0xFFECEEF2, effectiveRadius);
                if (dark) disabledBg.setStroke(Math.max(1, dp(context, .5f)), 0x18FFFFFF);
                StateListDrawable bg = new StateListDrawable();
                bg.addState(new int[]{-android.R.attr.state_enabled}, disabledBg);
                bg.addState(new int[]{android.R.attr.state_pressed}, pressedBg);
                bg.addState(new int[]{}, enabledBg);
                btn.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x20000000 : 0x22FFFFFF),
                        opticalButtonInset(context, bg), mask));
            }
            case TONAL -> {
                // Velvet warm-amber tonal fill (zero harsh ghost wireframe outline, WCAG AA both modes)
                btn.setTextColor(new ColorStateList(
                        new int[][]{{-android.R.attr.state_enabled}, {}},
                        new int[]{inkMuted(context), primaryInk(context)}));
                GradientDrawable enabledBg = fillRounded(context, dark ? BLUE_SOFT_DARK : BLUE_SOFT, effectiveRadius);
                enabledBg.setStroke(Math.max(1, dp(context, .55f)), dark ? 0x52FF8A33 : 0x20FF6B00);
                GradientDrawable pressedBg = fillRounded(context, dark ? 0xFF422B1A : 0xFFFFE7D3, effectiveRadius);
                pressedBg.setStroke(Math.max(1, dp(context, .55f)), dark ? 0x6EFF8A33 : 0x30FF6B00);
                GradientDrawable disabledBg = fillRounded(context, dark ? 0xFF22252E : 0xFFF2F3F6, effectiveRadius);
                disabledBg.setStroke(Math.max(1, dp(context, .5f)), dark ? 0x14FFFFFF : 0x10111827);
                StateListDrawable bg = new StateListDrawable();
                bg.addState(new int[]{-android.R.attr.state_enabled}, disabledBg);
                bg.addState(new int[]{android.R.attr.state_pressed}, pressedBg);
                bg.addState(new int[]{}, enabledBg);
                btn.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x28FF8A33 : 0x16FF6B00),
                        opticalButtonInset(context, bg), mask));
            }
            case DANGER -> {
                btn.setTextColor(new ColorStateList(
                        new int[][]{{-android.R.attr.state_enabled}, {}},
                        new int[]{inkMuted(context), dark ? 0xFFFF858B : DANGER}));
                GradientDrawable dangerBg = fillRounded(context, dark ? 0xFF2E181B : 0xFFFFF3F3, effectiveRadius);
                dangerBg.setStroke(Math.max(1, dp(context, .55f)), dark ? 0x42FF6B72 : 0x28DC2626);
                btn.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x26FF6B72 : 0x16DC2626),
                        opticalButtonInset(context, dangerBg), mask));
            }
            case NAV_BACK -> {
                btn.setTextColor(ink(context));
                btn.setBackground(glassSurface(context, 24));
                GlassMotion.press(btn);
            }
            default -> {
                btn.setTextColor(new ColorStateList(
                        new int[][]{{-android.R.attr.state_enabled}, {}},
                        new int[]{inkMuted(context), ink(context)}));
                GradientDrawable enabledBg = fillRounded(context,
                        dark ? BG_SECONDARY_BTN_DARK : BG_SECONDARY_BTN, effectiveRadius);
                enabledBg.setStroke(Math.max(1, dp(context, .5f)), dark ? 0x1AFFFFFF : 0x12111827);
                GradientDrawable pressedBg = fillRounded(context, dark ? 0xFF2E323F : 0xFFE6E8EE, effectiveRadius);
                pressedBg.setStroke(Math.max(1, dp(context, .5f)), dark ? 0x26FFFFFF : 0x1A111827);
                GradientDrawable disabledBg = fillRounded(context, dark ? 0xFF1F222A : 0xFFF4F5F7, effectiveRadius);
                StateListDrawable bg = new StateListDrawable();
                bg.addState(new int[]{-android.R.attr.state_enabled}, disabledBg);
                bg.addState(new int[]{android.R.attr.state_pressed}, pressedBg);
                bg.addState(new int[]{}, enabledBg);
                btn.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x18FFFFFF : 0x12111827),
                        opticalButtonInset(context, bg), mask));
            }
        }
    }

    /** Kept for source compatibility if referenced; renders clean quiet card tile. */
    static Button bentoTileButton(Context context, CharSequence label, IconKind iconKind,
                                  int ignoredFg, int tint, Runnable action) {
        Button btn = new GlassMotion.GlassActionButton(context);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(14f);
        btn.setTypeface(TYPE_MEDIUM);
        btn.setTextColor(INK);
        readable(btn);
        btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btn.setMinHeight(dp(context, 62));
        btn.setMinimumHeight(dp(context, 62));
        btn.setPadding(dp(context, 14), dp(context, 12), dp(context, 12), dp(context, 12));
        btn.setStateListAnimator(null);
        btn.setBackground(cardDrawable(context, false, false));
        String glyph = iconKind == IconKind.RADAR ? "globe"
                : iconKind == IconKind.ARCHIVE ? "backup" : "shield";
        btn.setCompoundDrawablesRelative(
                WorkspaceIcons.badgedTile(context, glyph, tint == PRIMARY ? PRIMARY : 0xFF5856D6, BLUE_SOFT, 150),
                null, null, null);
        btn.setCompoundDrawablePadding(dp(context, 10));
        btn.setOnClickListener(v -> action.run());
        return btn;
    }

    static void setButtonEndIcon(Context context, Button btn, IconKind kind, int color, float sizeDp) {
        Drawable[] existing = btn.getCompoundDrawablesRelative();
        btn.setCompoundDrawablesRelative(existing[0], existing[1], icon(context, kind, color, sizeDp), existing[3]);
        if (existing[0] == null) {
            btn.setCompoundDrawablePadding(dp(context, 6));
        }
    }

    static Drawable icon(Context context, IconKind kind, int color, float sizeDp) {
        String glyph = switch (kind) {
            case BACK_LEFT -> "back";
            case CHEVRON_RIGHT, ARROW_RIGHT_SM -> "chevron-right";
            case ARROW_UP_RIGHT -> "arrow-up-right";
            case CHEVRON_DOWN -> "chevron-down";
            case CHEVRON_UP -> "chevron-up";
            case CHECK -> "check";
            case ALERT -> "alert";
            case SHIELD_NODE -> "shield";
            case RADAR -> "globe";
            case ARCHIVE -> "backup";
            case LOCK_SPACE -> "lock";
        };
        return WorkspaceIcons.sized(context, glyph, color, sizeDp);
    }

    /** Clean flat Apple iOS-proportioned Switch (no fake glossy highlight, dark-aware). */
    static void styleSwitch(Switch toggle) {
        Context context = toggle.getContext();
        boolean dark = isDark(context);
        toggle.setTextSize(14.5f);
        toggle.setTextColor(ink(context));
        toggle.setTypeface(TYPE_REGULAR);
        readable(toggle);
        toggle.setShowText(false);
        toggle.setSwitchPadding(dp(context, 12));
        toggle.setThumbTintList(null);
        toggle.setTrackTintList(null);

        StateListDrawable track = new StateListDrawable();
        track.setEnterFadeDuration(160);
        track.setExitFadeDuration(160);
        track.addState(new int[]{android.R.attr.state_checked}, iosTrackDrawable(context, APPLE_GREEN_SWITCH));
        track.addState(new int[]{}, iosTrackDrawable(context, dark ? 0xFF343946 : 0xFFDCDFE5));
        toggle.setTrackDrawable(track);
        toggle.setThumbDrawable(iosThumbDrawable(context));
    }

    private static Drawable iosTrackDrawable(Context context, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dp(context, 13));
        d.setSize(dp(context, 46), dp(context, 26));
        return d;
    }

    private static Drawable iosThumbDrawable(Context context) {
        int size = dp(context, 22);
        int inset = dp(context, 2);
        return new Drawable() {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public int getIntrinsicWidth() {
                return size + inset * 2;
            }

            @Override
            public int getIntrinsicHeight() {
                return size + inset * 2;
            }

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                float cx = b.exactCenterX();
                float cy = b.exactCenterY();
                float r = size / 2f;
                p.setStyle(Paint.Style.FILL);
                p.setColor(0x16000000);
                canvas.drawCircle(cx, cy + dp(context, .8f), r, p);
                p.setColor(Color.WHITE);
                canvas.drawCircle(cx, cy, r, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1f, dp(context, .5f)));
                p.setColor(0x12000000);
                canvas.drawCircle(cx, cy, r - .5f, p);
            }

            @Override
            public void setAlpha(int alpha) {}

            @Override
            public void setColorFilter(ColorFilter filter) {}

            @Override
            @SuppressWarnings("deprecation")
            public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    static void styleCheckBox(CheckBox box) {
        Context context = box.getContext();
        box.setTextSize(14f);
        box.setTextColor(ink(context));
        readable(box);
        box.setPadding(dp(context, 10), dp(context, 8), dp(context, 4), dp(context, 8));
        box.setMinHeight(dp(context, 44));
        box.setButtonTintList(null);
        StateListDrawable mark = new StateListDrawable();
        mark.setEnterFadeDuration(120);
        mark.setExitFadeDuration(100);
        mark.addState(new int[]{android.R.attr.state_checked}, checkBoxDrawable(context, true));
        mark.addState(new int[]{}, checkBoxDrawable(context, false));
        box.setButtonDrawable(mark);
        box.setOnClickListener(TactileMotion::hapticTick);
    }

    /** Crisp 18dp flush-left rounded-square CheckBox indicator (eliminates stock 5dp leading inset misalignment). */
    private static Drawable checkBoxDrawable(Context context, boolean checked) {
        boolean dark = isDark(context);
        int size = dp(context, 18);
        float radius = dp(context, 5.5f);
        float stroke = Math.max(1.5f, dp(context, 1.4f));
        int fill = checked ? primary(context) : Color.TRANSPARENT;
        int border = checked ? primary(context) : (dark ? 0xFF5A6170 : 0xFFB8BDC9);
        return new Drawable() {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF r = new RectF();
            private final Path check = new Path();

            @Override
            public int getIntrinsicWidth() {
                return size;
            }

            @Override
            public int getIntrinsicHeight() {
                return size;
            }

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                float left = b.left + stroke * .5f;
                float top = b.exactCenterY() - size * .5f + stroke * .5f;
                r.set(left, top, left + size - stroke, top + size - stroke);
                if (checked) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(fill);
                    canvas.drawRoundRect(r, radius, radius, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setColor(Color.WHITE);
                    p.setStrokeWidth(Math.max(2f, dp(context, 1.9f)));
                    p.setStrokeCap(Paint.Cap.ROUND);
                    p.setStrokeJoin(Paint.Join.ROUND);
                    check.rewind();
                    check.moveTo(r.left + r.width() * .24f, r.top + r.height() * .52f);
                    check.lineTo(r.left + r.width() * .44f, r.top + r.height() * .72f);
                    check.lineTo(r.left + r.width() * .77f, r.top + r.height() * .30f);
                    canvas.drawPath(check, p);
                } else {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(stroke);
                    p.setColor(border);
                    canvas.drawRoundRect(r, radius, radius, p);
                }
            }

            @Override
            public void setAlpha(int alpha) {}

            @Override
            public void setColorFilter(ColorFilter filter) {}

            @Override
            @SuppressWarnings("deprecation")
            public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /** Adds a permanent accessible field label directly above an EditText (never disappears when pre-filled). */
    static void addLabeledInput(Context context, LinearLayout parent, CharSequence label, EditText input) {
        addLabeledInput(context, parent, label, input, false);
    }

    static void addLabeledInput(Context context, LinearLayout parent, CharSequence label, EditText input,
                                boolean dangerFocus) {
        TextView cap = new TextView(context);
        cap.setText(label);
        cap.setTextSize(12.5f);
        cap.setLetterSpacing(0.01f);
        cap.setTypeface(TYPE_SEMIBOLD);
        cap.setTextColor(inkSecondary(context));
        crisp(cap);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(context, parent.getChildCount() == 0 ? 2 : 6);
        lp.bottomMargin = dp(context, 4);
        parent.addView(cap, lp);
        addInput(context, parent, input, dangerFocus);
    }

    static void addInput(Context context, LinearLayout parent, EditText input) {
        addInput(context, parent, input, false);
    }

    static void addInput(Context context, LinearLayout parent, EditText input, boolean dangerFocus) {
        boolean dark = isDark(context);
        input.setTextSize(15.5f);
        input.setTextColor(ink(context));
        input.setHintTextColor(dark ? 0xFF6B7280 : 0xFF969BA8);
        readable(input);
        input.setMinHeight(dp(context, 48));
        input.setMinimumHeight(dp(context, 48));
        input.setPadding(dp(context, 14), dp(context, 11), dp(context, 14), dp(context, 11));
        int focusAccent = dangerFocus ? resolveColor(context, DANGER) : primary(context);
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable cursor = new GradientDrawable();
            cursor.setColor(focusAccent);
            cursor.setSize(Math.max(2, dp(context, 2f)), dp(context, 20));
            input.setTextCursorDrawable(cursor);
        }
        StateListDrawable fieldBg = new StateListDrawable();
        fieldBg.setEnterFadeDuration(140);
        fieldBg.setExitFadeDuration(140);
        fieldBg.addState(new int[]{android.R.attr.state_focused}, inputDrawable(context, true, focusAccent));
        fieldBg.addState(new int[]{}, inputDrawable(context, false, focusAccent));
        input.setBackground(fieldBg);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(context, 2);
        params.bottomMargin = dp(context, 8);
        parent.addView(input, params);
    }

    private static Drawable inputDrawable(Context context, boolean focused, int focusAccent) {
        boolean dark = isDark(context);
        GradientDrawable d = new GradientDrawable();
        d.setColor(dark ? (focused ? 0xFF14161C : BG_INSET_DARK) : (focused ? Color.WHITE : 0xFFFAFBFD));
        d.setCornerRadius(dp(context, 11));
        d.setStroke(Math.max(1, dp(context, focused ? 1.5f : .75f)),
                focused ? focusAccent : (dark ? 0x26FFFFFF : 0xFFD4D8E0));
        return d;
    }

    static void tintDialogButtons(AlertDialog dialog) {
        styleDialog(dialog, false);
    }

    /** Transforms stock Android AlertDialog into a 24dp machined precision modal with solid action buttons. */
    static void styleDialog(AlertDialog dialog, boolean dangerPositive) {
        if (dialog == null) return;
        Context context = dialog.getContext();
        boolean dark = isDark(context);
        Window window = dialog.getWindow();
        if (window != null) {
            GradientDrawable modalBg = fillRounded(context, cardBg(context), 24);
            modalBg.setStroke(Math.max(1, dp(context, .65f)), dark ? 0x22FFFFFF : 0x16111827);
            int hInset = dp(context, 14);
            window.setBackgroundDrawable(new InsetDrawable(modalBg, hInset, 0, hInset, 0));
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            window.setDimAmount(dark ? 0.70f : 0.54f);
            View decor = window.getDecorView();
            int titleId = context.getResources().getIdentifier("alertTitle", "id", "android");
            TextView titleView = titleId == 0 ? null : decor.findViewById(titleId);
            if (titleView != null) {
                titleView.setTextSize(18.5f);
                titleView.setLetterSpacing(-0.02f);
                titleView.setTypeface(TYPE_TITLE);
                titleView.setTextColor(ink(context));
                crisp(titleView);
            }
            TextView messageView = decor.findViewById(android.R.id.message);
            if (messageView != null) {
                messageView.setTextSize(13.5f);
                messageView.setTextColor(inkSecondary(context));
                readable(messageView);
            }
            android.widget.ListView list = dialog.getListView();
            if (list != null) {
                list.setDivider(new ColorDrawable(dark ? 0x16FFFFFF : 0x10111827));
                list.setDividerHeight(Math.max(1, dp(context, .5f)));
                list.setPadding(dp(context, 8), dp(context, 4), dp(context, 8), dp(context, 8));
            }
        }
        Button pos = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button neg = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        Button neu = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);

        normalizeDialogLabel(neg, "取消");
        normalizeDialogLabel(pos, "确定");

        ViewGroup bar = null;
        if (pos != null && pos.getParent() instanceof ViewGroup) bar = (ViewGroup) pos.getParent();
        else if (neg != null && neg.getParent() instanceof ViewGroup) bar = (ViewGroup) neg.getParent();
        else if (neu != null && neu.getParent() instanceof ViewGroup) bar = (ViewGroup) neu.getParent();
        if (bar != null) {
            bar.setPadding(dp(context, 18), dp(context, 10), dp(context, 18), dp(context, 16));
            // Hide Android's internal filler Spacer between neutral and negative/positive so buttons lay out crisply
            for (int i = 0; i < bar.getChildCount(); i++) {
                View child = bar.getChildAt(i);
                if (!(child instanceof Button)) child.setVisibility(View.GONE);
            }
        }
        if (neu != null && neu.getVisibility() == View.VISIBLE) {
            styleDialogActionButton(context, neu, ButtonStyle.TONAL, false);
        }
        if (neg != null && neg.getVisibility() == View.VISIBLE) {
            styleDialogActionButton(context, neg, ButtonStyle.SECONDARY, false);
        }
        if (pos != null && pos.getVisibility() == View.VISIBLE) {
            styleDialogActionButton(context, pos, ButtonStyle.PRIMARY, dangerPositive);
        }
        // Space visible buttons evenly with 8dp gutter
        if (bar instanceof LinearLayout) {
            int visibleCount = 0;
            for (int i = 0; i < bar.getChildCount(); i++) {
                View child = bar.getChildAt(i);
                if (child instanceof Button && child.getVisibility() == View.VISIBLE) visibleCount++;
            }
            int seen = 0;
            for (int i = 0; i < bar.getChildCount(); i++) {
                View child = bar.getChildAt(i);
                if (child instanceof Button && child.getVisibility() == View.VISIBLE) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    if (seen > 0) lp.setMarginStart(dp(context, 8));
                    child.setLayoutParams(lp);
                    seen++;
                }
            }
        }
    }

    private static void normalizeDialogLabel(Button button, String fallbackZh) {
        if (button == null || button.getVisibility() != View.VISIBLE) return;
        CharSequence raw = button.getText();
        if (raw == null) return;
        String text = raw.toString().trim();
        if ("Cancel".equalsIgnoreCase(text)) button.setText("取消");
        else if ("OK".equalsIgnoreCase(text)) button.setText(fallbackZh);
    }

    /** Visually arms a destructive confirm button only when typed input matches the required token. */
    static void bindDangerConfirmation(AlertDialog dialog, EditText input, String expected) {
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (positive == null || input == null) return;
        Context context = dialog.getContext();
        boolean[] wasArmed = {false};
        boolean[] initialized = {false};
        Runnable sync = () -> {
            boolean armed = expected != null && expected.equals(input.getText().toString());
            if (initialized[0] && armed == wasArmed[0]) return;
            boolean becameArmed = initialized[0] && armed && !wasArmed[0];
            initialized[0] = true;
            wasArmed[0] = armed;
            styleDialogDangerState(context, positive, armed);
            if (becameArmed) TactileMotion.settleArmed(positive);
        };
        sync.run();
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) { sync.run(); }
        });
    }

    private static void styleDialogDangerState(Context context, Button btn, boolean armed) {
        if (armed) {
            styleDialogActionButton(context, btn, ButtonStyle.PRIMARY, true);
            return;
        }
        // Unmistakably locked/unarmed muted state while keeping button clickable for inline error feedback.
        boolean dark = isDark(context);
        styleDialogActionButton(context, btn, ButtonStyle.SECONDARY, false);
        btn.setTextColor(dark ? 0x80949BA9 : 0x88666B77);
        GradientDrawable lockedBg = fillRounded(context, dark ? 0xFF1F222B : 0xFFF2F3F6, 12);
        lockedBg.setStroke(Math.max(1, dp(context, .5f)), dark ? 0x14FFFFFF : 0x10111827);
        Drawable mask = opticalButtonInset(context, fillRounded(context, Color.WHITE, 12));
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x10FFFFFF : 0x0C111827),
                opticalButtonInset(context, lockedBg), mask));
    }

    private static void styleDialogActionButton(Context context, Button btn, ButtonStyle style, boolean solidDanger) {
        btn.setAllCaps(false);
        btn.setStateListAnimator(null);
        btn.setBackgroundTintList(null);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        styleButton(context, btn, style, 12);
        TactileMotion.attachPress(btn, 0.978f);
        btn.setTextSize(13.5f);
        btn.setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8));
        if (solidDanger) {
            boolean dark = isDark(context);
            btn.setTextColor(Color.WHITE);
            GradientDrawable dangerFill = fillRounded(context, dark ? 0xFFE03E47 : DANGER, 12);
            GradientDrawable dangerPressed = fillRounded(context, dark ? 0xFFC52E37 : 0xFFB91C1C, 12);
            StateListDrawable bg = new StateListDrawable();
            bg.addState(new int[]{android.R.attr.state_pressed}, dangerPressed);
            bg.addState(new int[]{}, dangerFill);
            Drawable mask = opticalButtonInset(context, fillRounded(context, Color.WHITE, 12));
            btn.setBackground(new RippleDrawable(ColorStateList.valueOf(0x28FFFFFF),
                    opticalButtonInset(context, bg), mask));
        }
    }

    static void trimLastBottomMargin(LinearLayout container) {
        int count = container.getChildCount();
        for (int i = count - 1; i >= 0; i--) {
            View child = container.getChildAt(i);
            if (child.getVisibility() == View.GONE) continue;
            ViewGroup.LayoutParams lp = child.getLayoutParams();
            if (lp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) lp;
                if (llp.bottomMargin != 0) {
                    llp.bottomMargin = 0;
                    child.setLayoutParams(llp);
                }
            }
            return;
        }
    }

    static GradientDrawable fillRounded(Context context, int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(context, radiusDp));
        return d;
    }

    static Drawable segmentedTrackDrawable(Context context) {
        return fillRounded(context, BG_SECONDARY_BTN, 16);
    }

    static Drawable segmentedActivePillDrawable(Context context) {
        return fillRounded(context, Color.WHITE, 13);
    }

    static Drawable cardDrawable(Context context, boolean featured, boolean selected) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(context, 20));
        return new GlassRipple(new CardSurfaceDrawable(context, featured, selected), mask);
    }

    /**
     * Precision architectural callout with inset rounded accent bar (zero clipped-corner slivers).
     */
    private static final class AccentBannerDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF face = new RectF();
        private final RectF edge = new RectF();
        private final RectF bar = new RectF();
        private final float density;
        private final int fillColor;
        private final int borderColor;
        private final int stripeColor;
        private float radius;

        AccentBannerDrawable(Context context, int fillColor, int borderColor, int stripeColor) {
            this.density = context.getResources().getDisplayMetrics().density;
            this.fillColor = fillColor;
            this.borderColor = borderColor;
            this.stripeColor = stripeColor;
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            face.set(bounds);
            radius = Math.min(12f * density, Math.min(face.width(), face.height()) * .5f);
            edge.set(face);
            edge.inset(.5f * density, .5f * density);
            float vPad = Math.min(9.5f * density, face.height() * .25f);
            bar.set(face.left + 8.5f * density, face.top + vPad,
                    face.left + 11.1f * density, face.bottom - vPad);
        }

        @Override
        public void draw(Canvas canvas) {
            if (face.isEmpty()) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(fillColor);
            canvas.drawRoundRect(face, radius, radius, paint);
            paint.setColor(stripeColor);
            float barRadius = bar.width() * .5f;
            canvas.drawRoundRect(bar, barRadius, barRadius, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(.5f * density);
            paint.setColor(borderColor);
            float r = Math.max(0f, radius - .5f * density);
            canvas.drawRoundRect(edge, r, r, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Crisp architectural card surface (20dp continuous corners, CNC top catchlight in dark mode, zero plastic gloss).
     */
    private static final class CardSurfaceDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        private final RectF face = new RectF();
        private final RectF lip = new RectF();
        private final RectF edge = new RectF();
        private final float density;
        private final boolean dark;
        private final boolean featured;
        private final boolean selected;
        private float radius;
        private Shader topCatchlight;
        private int alpha = 255;

        CardSurfaceDrawable(Context context, boolean featured, boolean selected) {
            this.density = context.getResources().getDisplayMetrics().density;
            this.dark = isDark(context);
            this.featured = featured;
            this.selected = selected;
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            face.set(bounds);
            face.bottom = Math.max(face.top, face.bottom - 1f * density);
            radius = Math.min(20f * density, Math.min(face.width(), face.height()) * .5f);
            lip.set(face.left + .5f * density, face.top + 1f * density,
                    face.right - .5f * density, face.bottom + 1f * density);
            edge.set(face);
            edge.inset(.5f * density, .5f * density);
            if (dark && edge.width() > radius * 2.2f) {
                topCatchlight = new LinearGradient(edge.left + radius, edge.top, edge.right - radius, edge.top,
                        new int[]{0x00FFFFFF, featured ? 0x2CFFFFFF : 0x20FFFFFF, 0x00FFFFFF},
                        new float[]{0f, .5f, 1f}, Shader.TileMode.CLAMP);
            } else {
                topCatchlight = null;
            }
        }

        @Override
        public void draw(Canvas canvas) {
            if (face.isEmpty() || alpha == 0) return;
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            // Crisp 1dp resting edge contact line (zero blurry drop shadow)
            paint.setColor(withAlpha(dark ? 0x3C000000 : (featured ? 0x0E111827 : 0x0A111827), alpha));
            canvas.drawRoundRect(lip, radius, radius, paint);
            int fill = dark ? (selected ? 0xFF261B14 : BG_CARD_DARK) : (selected ? 0xFFFFF8F3 : Color.WHITE);
            paint.setColor(withAlpha(fill, alpha));
            canvas.drawRoundRect(face, radius, radius, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth((selected ? .85f : .55f) * density);
            int rim = selected ? (dark ? 0x66FF852E : 0x48FF6B00)
                    : (dark ? 0x1AFFFFFF : (featured ? 0x17111827 : 0x12111827));
            paint.setColor(withAlpha(rim, alpha));
            float edgeRadius = Math.max(0f, radius - .5f * density);
            canvas.drawRoundRect(edge, edgeRadius, edgeRadius, paint);
            if (topCatchlight != null) {
                paint.setShader(topCatchlight);
                paint.setAlpha(alpha);
                paint.setStrokeWidth(.65f * density);
                canvas.drawLine(edge.left + radius, edge.top + .25f * density,
                        edge.right - radius, edge.top + .25f * density, paint);
                paint.setShader(null);
                paint.setAlpha(255);
            }
            paint.setStyle(Paint.Style.FILL);
        }

        @Override
        public void getOutline(Outline outline) {
            if (getBounds().isEmpty()) {
                outline.setEmpty();
                return;
            }
            outline.setRoundRect(getBounds(), radius);
            outline.setAlpha(alpha / 255f);
        }

        @Override
        public void setAlpha(int value) {
            int next = Math.max(0, Math.min(255, value));
            if (alpha != next) {
                alpha = next;
                invalidateSelf();
            }
        }

        @Override
        public int getAlpha() {
            return alpha;
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Smooth top scroll-edge dissolve under fixed headers (dark-aware). */
    private static final class TopScrollEdgeDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.DITHER_FLAG);
        private final boolean dark;
        private Shader gradient;

        TopScrollEdgeDrawable(boolean dark) {
            this.dark = dark;
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            if (bounds.isEmpty()) {
                gradient = null;
                return;
            }
            int rgb = canvasColor(dark) & 0x00FFFFFF;
            gradient = new LinearGradient(bounds.left, bounds.top, bounds.left, bounds.bottom,
                    new int[]{0xFF000000 | rgb, 0xCC000000 | rgb, rgb},
                    new float[]{0f, .45f, 1f}, Shader.TileMode.CLAMP);
        }

        @Override
        public void draw(Canvas canvas) {
            if (gradient == null) return;
            paint.setShader(gradient);
            canvas.drawRect(getBounds(), paint);
        }

        @Override
        public void setAlpha(int value) {}

        @Override
        public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Smooth bottom scroll-edge fade recorded by GlassBackdrop alongside native content (dark-aware). */
    private static final class ScrollEdgeDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.DITHER_FLAG);
        private final boolean dark;
        private Shader gradient;
        private int alpha = 255;

        ScrollEdgeDrawable(boolean dark) {
            this.dark = dark;
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            if (bounds.isEmpty()) {
                gradient = null;
                return;
            }
            int rgb = canvasColor(dark) & 0x00FFFFFF;
            gradient = new LinearGradient(bounds.left, bounds.top, bounds.left, bounds.bottom,
                    new int[]{rgb, 0x7A000000 | rgb, 0xEC000000 | rgb},
                    new float[]{0f, .52f, 1f}, Shader.TileMode.CLAMP);
        }

        @Override
        public void draw(Canvas canvas) {
            if (gradient == null || alpha == 0) return;
            paint.setShader(gradient);
            paint.setAlpha(alpha);
            canvas.drawRect(getBounds(), paint);
        }

        @Override
        public void setAlpha(int value) {
            alpha = Math.max(0, Math.min(255, value));
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class EmblemView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF body = new RectF();
        private final RectF edge = new RectF();
        private final WorkspaceIcons.Icon icon;
        private final float density;
        private final boolean dark;
        private final int accent;
        private final int sizeDp;
        private final int radiusDp;

        EmblemView(Context context, String glyph, int accent, int sizeDp, int radiusDp) {
            super(context);
            this.dark = isDark(context);
            this.accent = accent;
            this.sizeDp = sizeDp;
            this.radiusDp = radiusDp;
            this.density = context.getResources().getDisplayMetrics().density;
            this.icon = WorkspaceIcons.drawable(glyph, accent, false);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            setFocusable(false);
            setClickable(false);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int desired = Math.round(sizeDp * density);
            setMeasuredDimension(resolveSize(desired, widthSpec), resolveSize(desired, heightSpec));
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            body.set(0, 0, w, h);
            edge.set(body);
            edge.inset(.5f * density, .5f * density);
            int iconSize = Math.round(Math.min(w, h) * .54f);
            int left = (w - iconSize) / 2;
            int top = (h - iconSize) / 2;
            icon.setBounds(left, top, left + iconSize, top + iconSize);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float r = Math.min(radiusDp * density, Math.min(body.width(), body.height()) * .5f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(mix(dark ? BG_CARD_DARK : Color.WHITE, accent, dark ? .16f : .075f));
            canvas.drawRoundRect(body, r, r, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(.5f * density);
            paint.setColor((accent & 0x00FFFFFF) | (dark ? 0x2C000000 : 0x10000000));
            float er = Math.max(0f, r - .5f * density);
            canvas.drawRoundRect(edge, er, er, paint);
            paint.setStyle(Paint.Style.FILL);
            icon.draw(canvas);
        }
    }

    private static final class RouteMarkView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private final boolean dark;
        private final int index;
        private boolean last;
        private final int dotColor;

        RouteMarkView(Context context, int index, boolean last, int dotColor) {
            super(context);
            this.dark = isDark(context);
            this.index = index;
            this.last = last;
            this.dotColor = dotColor;
            this.density = context.getResources().getDisplayMetrics().density;
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            setFocusable(false);
            setClickable(false);
        }

        void setLast(boolean value) {
            if (last != value) {
                last = value;
                invalidate();
            }
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(resolveSize(Math.round(18f * density), widthSpec),
                    resolveSize(Math.round(24f * density), heightSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float x = getWidth() * .5f;
            float y = Math.min(getHeight() * .5f, 12.5f * density);
            float gap = 3.6f * density;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.1f * density);
            paint.setColor(dark ? BORDER_SUBTLE_DARK : BORDER_SUBTLE);
            if (index > 0 && y > gap) canvas.drawLine(x, 0, x, y - gap, paint);
            if (!last && getHeight() > y + gap) canvas.drawLine(x, y + gap, x, getHeight(), paint);
            paint.setColor(dotColor);
            if (index == 0) {
                paint.setStrokeWidth(1.4f * density);
                canvas.drawCircle(x, y, 2.5f * density, paint);
            } else {
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(x, y, 2.0f * density, paint);
            }
        }
    }

    private static final class GlassIconButton extends Button {
        private final WorkspaceIcons.Icon icon;

        GlassIconButton(Context context, String glyph, CharSequence description) {
            super(context);
            this.icon = WorkspaceIcons.drawable(glyph, isDark(context) ? INK_DARK : GLASS_INK, false);
            setText("");
            setContentDescription(description);
            setTooltipText(description);
            setAllCaps(false);
            setPadding(0, 0, 0, 0);
            setMinWidth(0);
            setMinimumWidth(0);
            setMinHeight(0);
            setMinimumHeight(0);
            setGravity(Gravity.CENTER);
            setStateListAnimator(null);
            setElevation(0f);
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return Button.class.getName();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int size = dp(getContext(), 21);
            icon.setBounds((getWidth() - size) / 2, (getHeight() - size) / 2,
                    (getWidth() + size) / 2, (getHeight() + size) / 2);
            icon.draw(canvas);
        }
    }

    /** RippleDrawable forwarding touch hotspots & expanding dirty bounds for Liquid Glass overscan. */
    private static final class GlassRipple extends RippleDrawable {
        private final LiquidGlassDrawable material;
        private final Rect opticalDirtyBounds = new Rect();

        GlassRipple(Drawable content, Drawable mask) {
            super(ColorStateList.valueOf(content instanceof LiquidGlassDrawable ? Color.TRANSPARENT : 0x16000000),
                    content, mask);
            material = content instanceof LiquidGlassDrawable ? (LiquidGlassDrawable) content : null;
        }

        @Override
        public Rect getDirtyBounds() {
            if (material == null) return super.getDirtyBounds();
            opticalDirtyBounds.set(super.getDirtyBounds());
            opticalDirtyBounds.union(material.getDirtyBounds());
            return opticalDirtyBounds;
        }

        @Override
        public void setHotspot(float x, float y) {
            super.setHotspot(x, y);
            if (material != null) material.setHotspot(x, y);
        }
    }

    /** Gently recessed inset panel with concentric 14dp corners and subtle top carved-in shadow line. */
    private static final class RecessedBoxDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF face = new RectF();
        private final RectF edge = new RectF();
        private final float density;
        private final boolean dark;
        private float radius;

        RecessedBoxDrawable(Context context) {
            this.density = context.getResources().getDisplayMetrics().density;
            this.dark = isDark(context);
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            face.set(bounds);
            radius = Math.min(14f * density, Math.min(face.width(), face.height()) * .5f);
            edge.set(face);
            edge.inset(.5f * density, .5f * density);
        }

        @Override
        public void draw(Canvas canvas) {
            if (face.isEmpty()) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(dark ? BG_INSET_DARK : BG_INSET);
            canvas.drawRoundRect(face, radius, radius, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(.55f * density);
            paint.setColor(dark ? 0x16FFFFFF : 0x12111827);
            float er = Math.max(0f, radius - .5f * density);
            canvas.drawRoundRect(edge, er, er, paint);
            if (edge.width() > radius * 2f) {
                paint.setStrokeWidth(.6f * density);
                paint.setColor(dark ? 0x2C000000 : 0x0B111827);
                canvas.drawLine(edge.left + radius, edge.top + .65f * density,
                        edge.right - radius, edge.top + .65f * density, paint);
            }
            paint.setStyle(Paint.Style.FILL);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Precision LED status dot with subtle ambient halo ring for live semantic states. */
    private static final class HaloDotDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private final int color;
        private final boolean halo;

        HaloDotDrawable(Context context, int color, boolean halo) {
            this.density = context.getResources().getDisplayMetrics().density;
            this.color = color;
            this.halo = halo;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            paint.setStyle(Paint.Style.FILL);
            if (halo) {
                paint.setColor((color & 0x00FFFFFF) | 0x34000000);
                canvas.drawCircle(cx, cy, Math.min(b.width(), b.height()) * .5f, paint);
            }
            paint.setColor(color);
            canvas.drawCircle(cx, cy, (halo ? 2.65f : 2.5f) * density, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (((color >>> 24) * alpha + 127) / 255 << 24);
    }

    private static int mix(int background, int foreground, float amount) {
        float rest = 1f - amount;
        return Color.rgb(
                Math.round(Color.red(background) * rest + Color.red(foreground) * amount),
                Math.round(Color.green(background) * rest + Color.green(foreground) * amount),
                Math.round(Color.blue(background) * rest + Color.blue(foreground) * amount));
    }
}

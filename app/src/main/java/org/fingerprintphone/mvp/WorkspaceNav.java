package org.fingerprintphone.mvp;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.widget.Button;

/**
 * Unifies the 4 top-level workspaces (环境 / 详情 / 检测 / 维护) under one persistent
 * floating AGSL Liquid Glass navigation dock with zero back-stack loops and smooth lens handoff.
 */
final class WorkspaceNav {
    static final int TAB_HOME = 0;
    static final int TAB_DETAIL = 1;
    static final int TAB_CHECK = 2;
    static final int TAB_MAINTENANCE = 3;

    static final String EXTRA_WORKSPACE_TAB = "org.fingerprintphone.mvp.WORKSPACE_TAB";
    static final String EXTRA_FROM_TAB = "org.fingerprintphone.mvp.FROM_TAB";

    private static int lastActiveTab = TAB_HOME;

    private WorkspaceNav() {}

    /** True when the screen was opened as a top-level peer tab inside the main (non-private) workspace. */
    static boolean isTopLevelWorkspace(Activity activity) {
        if (activity == null || PrivateProfileAccess.isEnabled(activity)) return false;
        if (activity instanceof MainActivity) return true;
        Intent intent = activity.getIntent();
        return intent != null && intent.getBooleanExtra(EXTRA_WORKSPACE_TAB, false);
    }

    static Intent tabIntent(Activity source, int targetTab, int fromTab) {
        Class<? extends Activity> target = switch (targetTab) {
            case TAB_DETAIL -> EnvironmentDetailActivity.class;
            case TAB_CHECK -> PersonalRouteAccess.isEnabled(source) ? PersonalRouteActivity.class : NetworkCheckActivity.class;
            case TAB_MAINTENANCE -> EnvironmentMaintenanceActivity.class;
            default -> MainActivity.class;
        };
        Intent intent = new Intent(source, target);
        if (targetTab == TAB_HOME) {
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        } else {
            intent.putExtra(EXTRA_WORKSPACE_TAB, true);
        }
        intent.putExtra(EXTRA_FROM_TAB, fromTab);
        return intent;
    }

    static void configureTabTransitions(Activity activity) {
        if (activity == null || !isTopLevelWorkspace(activity)) return;
        if (Build.VERSION.SDK_INT >= 34) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN,
                    R.anim.tab_switch_enter, R.anim.tab_switch_exit);
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE,
                    R.anim.tab_switch_enter, R.anim.tab_switch_exit);
        }
    }

    @SuppressWarnings("deprecation")
    static void applyLegacyTabTransition(Activity activity) {
        if (activity != null && Build.VERSION.SDK_INT < 34) {
            activity.overridePendingTransition(R.anim.tab_switch_enter, R.anim.tab_switch_exit);
        }
    }

    static int lastActiveTab() {
        return lastActiveTab;
    }

    static void markActiveTab(int tab) {
        lastActiveTab = tab;
    }

    /** Persistent floating bottom AGSL dock controller shared across all 4 top-level workspaces. */
    static final class DockHost {
        private final Activity activity;
        private final UiTheme.DockScaffold scaffold;
        private final int currentTab;
        private final int homeNetworkCheckRequestCode;
        private final Button[] buttons = new Button[4];
        private Runnable pendingSwitch;
        private boolean foreground;
        private boolean entranceGlided;

        DockHost(Activity activity, UiTheme.DockScaffold scaffold, int currentTab, int homeNetworkCheckRequestCode) {
            this.activity = activity;
            this.scaffold = scaffold;
            this.currentTab = currentTab;
            this.homeNetworkCheckRequestCode = homeNetworkCheckRequestCode;

            buttons[TAB_HOME] = UiTheme.addDockDestination(activity, scaffold.dock, "window", "环境",
                    currentTab == TAB_HOME, () -> onTap(TAB_HOME));
            buttons[TAB_DETAIL] = UiTheme.addDockDestination(activity, scaffold.dock, "sliders", "详情",
                    currentTab == TAB_DETAIL, () -> onTap(TAB_DETAIL));
            buttons[TAB_CHECK] = UiTheme.addDockDestination(activity, scaffold.dock, "globe", "检测",
                    currentTab == TAB_CHECK, () -> onTap(TAB_CHECK));
            buttons[TAB_MAINTENANCE] = UiTheme.addDockDestination(activity, scaffold.dock, "backup", "维护",
                    currentTab == TAB_MAINTENANCE, () -> onTap(TAB_MAINTENANCE));
            scaffold.dock.selectionChanged();

            int fromTab = activity.getIntent() == null
                    ? -1 : activity.getIntent().getIntExtra(EXTRA_FROM_TAB, -1);
            if (fromTab >= 0 && fromTab != currentTab) {
                scaffold.dock.glideFrom(fromTab);
                entranceGlided = true;
            }
        }

        void onResume() {
            foreground = true;
            cancelPending();
            if (scaffold.backdrop != null) scaffold.backdrop.setGlassActive(true);
            int previous = lastActiveTab;
            lastActiveTab = currentTab;
            selectVisual(currentTab);
            if (!entranceGlided && previous != currentTab) {
                scaffold.dock.glideFrom(previous);
            } else {
                scaffold.dock.selectionChanged();
            }
            entranceGlided = false;
        }

        void onPause() {
            foreground = false;
            cancelPending();
            if (scaffold.backdrop != null) scaffold.backdrop.setGlassActive(false);
        }

        /** Programmatically switch to another peer workspace tab with identical lens glide & transition. */
        void switchTo(int targetTab) {
            onTap(targetTab);
        }

        private void onTap(int targetTab) {
            cancelPending();
            TactileMotion.hapticTick(scaffold.dock);
            if (targetTab == currentTab) {
                selectVisual(currentTab);
                scaffold.dock.selectionChanged();
                if (scaffold.scroll != null) scaffold.scroll.smoothScrollTo(0, 0);
                return;
            }
            selectVisual(targetTab);
            scaffold.dock.selectionChanged();
            Runnable commit = () -> {
                pendingSwitch = null;
                if (!foreground || activity.isFinishing() || activity.isDestroyed()) return;
                navigateToPeer(targetTab);
            };
            if (!ValueAnimator.areAnimatorsEnabled()) {
                commit.run();
                return;
            }
            pendingSwitch = commit;
            scaffold.dock.postDelayed(commit, 90);
        }

        @SuppressWarnings("deprecation")
        private void navigateToPeer(int targetTab) {
            lastActiveTab = currentTab;
            if (targetTab == TAB_HOME) {
                if (!activity.isTaskRoot()) {
                    activity.finish();
                    applyLegacyTabTransition(activity);
                    return;
                }
                Intent home = tabIntent(activity, TAB_HOME, currentTab);
                activity.startActivity(home);
                applyLegacyTabTransition(activity);
                activity.finish();
                return;
            }
            Intent next = tabIntent(activity, targetTab, currentTab);
            if (currentTab == TAB_HOME && targetTab == TAB_CHECK && homeNetworkCheckRequestCode > 0) {
                activity.startActivityForResult(next, homeNetworkCheckRequestCode);
                applyLegacyTabTransition(activity);
                return;
            }
            activity.startActivity(next);
            applyLegacyTabTransition(activity);
            if (currentTab != TAB_HOME) {
                activity.finish();
            }
        }

        private void selectVisual(int index) {
            for (int i = 0; i < buttons.length; i++) {
                UiTheme.setDockButtonSelected(buttons[i], i == index);
            }
        }

        private void cancelPending() {
            if (pendingSwitch != null) {
                scaffold.dock.removeCallbacks(pendingSwitch);
                pendingSwitch = null;
            }
        }
    }
}

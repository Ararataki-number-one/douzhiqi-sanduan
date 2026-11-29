package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LaunchGateActivity extends ProductPage {
    private static final String EXTRA_PLAY = "approvedPlayListing";
    private static final String EXTRA_CHROME = "workChromeListing";
    private static final String[] STEPS = {
            "工作资料身份与启用状态", "官方应用签名与安装来源", "权限、剪贴板与时区",
            "系统 VPN 断线阻断", "固定双跳连通", "实测公网出口 IP"
    };

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final TextView[] states = new TextView[STEPS.length];
    private final TextView[] stepDots = new TextView[STEPS.length];
    private final View[] stepBottomRails = new View[STEPS.length - 1];
    private final View[] stepTopRails = new View[STEPS.length - 1];
    private ProfileGate profile;
    private WorkPrivacyPolicy privacy;
    private EnvironmentStore metadata;
    private VpnController vpn;
    private LinearLayout alertCard;
    private TextView pipelinePill;
    private TextView detail;
    private Button repair;
    private Button inspectNetwork;
    private Runnable fix;
    private boolean play;
    private boolean chrome;
    private boolean foreground;
    private boolean checkedOnFocus;
    private boolean checking;
    private boolean timezoneAcknowledged;
    private boolean retryAfterPrivateSettings;
    private boolean retryExplicitReview;

    static Intent playIntent(Context context) {
        return new Intent(context, LaunchGateActivity.class).putExtra(EXTRA_PLAY, true);
    }

    static Intent chromeIntent(Context context) {
        return playIntent(context).putExtra(EXTRA_CHROME, true);
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        profile = new ProfileGate(this);
        privacy = new WorkPrivacyPolicy(this);
        metadata = new EnvironmentStore(this);
        vpn = ((FingerprintApplication) getApplication()).vpnController();
        play = getIntent().getBooleanExtra(EXTRA_PLAY, false);
        chrome = getIntent().getBooleanExtra(EXTRA_CHROME, false);

        LinearLayout page = page(play ? "安装前线路预检" : "启动预检门禁",
                "全部 6 项安全边界核验通过后放行，异常即停在入口。", true);

        LinearLayout block = card(page);
        LinearLayout pipeHead = new LinearLayout(this);
        pipeHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams php = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        php.bottomMargin = dp(6);
        block.addView(pipeHead, php);
        TextView pipeTitle = UiTheme.cardHeading(this, "六步保护核验流水线", 16f, INK);
        pipeTitle.setAccessibilityHeading(true);
        pipeHead.addView(pipeTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        pipelinePill = UiTheme.pill(this, "核验中", UiTheme.Tone.WARN);
        pipeHead.addView(pipelinePill);
        for (int i = 0; i < STEPS.length; i++) {
            String heading = STEPS[i];
            if (profile.isPrivateRouteProfile() && i == 0) heading = "私密空间身份与启用状态";
            if (profile.isPrivateRouteProfile() && i == 2) heading = "定位权限与时区";

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);

            // Continuous left security pipeline column (top connector + 24dp dot + bottom connector)
            LinearLayout railCol = new LinearLayout(this);
            railCol.setOrientation(LinearLayout.VERTICAL);
            railCol.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams rcp = new LinearLayout.LayoutParams(
                    dp(24), LinearLayout.LayoutParams.MATCH_PARENT);
            rcp.setMarginEnd(dp(12));

            if (i > 0) {
                View topRail = new View(this);
                topRail.setBackgroundColor(UiTheme.resolveColor(this, UiTheme.BORDER_SUBTLE));
                topRail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                stepTopRails[i - 1] = topRail;
                LinearLayout.LayoutParams trp = new LinearLayout.LayoutParams(
                        Math.max(2, UiTheme.dp(this, 1.5f)), dp(9));
                trp.bottomMargin = dp(2);
                railCol.addView(topRail, trp);
            }

            TextView dot = UiTheme.tabular(new TextView(this));
            dot.setTextSize(12f);
            dot.setTypeface(UiTheme.TYPE_DISPLAY);
            UiTheme.crisp(dot);
            dot.setGravity(Gravity.CENTER);
            dot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            stepDots[i] = dot;
            LinearLayout.LayoutParams dpDot = new LinearLayout.LayoutParams(dp(24), dp(24));
            if (i == 0) dpDot.topMargin = dp(11);
            railCol.addView(dot, dpDot);

            if (i < STEPS.length - 1) {
                View bottomRail = new View(this);
                bottomRail.setBackgroundColor(UiTheme.resolveColor(this, UiTheme.BORDER_SUBTLE));
                bottomRail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                stepBottomRails[i] = bottomRail;
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                        Math.max(2, UiTheme.dp(this, 1.5f)), 0, 1f);
                rp.topMargin = dp(2);
                railCol.addView(bottomRail, rp);
            }
            row.addView(railCol, rcp);

            LinearLayout rightCol = new LinearLayout(this);
            rightCol.setOrientation(LinearLayout.VERTICAL);

            LinearLayout textRow = new LinearLayout(this);
            textRow.setOrientation(LinearLayout.HORIZONTAL);
            textRow.setGravity(Gravity.CENTER_VERTICAL);
            textRow.setPadding(0, dp(11), 0, dp(11));

            TextView titleView = new TextView(this);
            titleView.setText(heading);
            titleView.setTextSize(14.5f);
            titleView.setTextColor(UiTheme.ink(this));
            titleView.setTypeface(UiTheme.TYPE_SEMIBOLD);
            UiTheme.crisp(titleView);
            titleView.setAccessibilityHeading(true);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            tp.setMarginEnd(dp(8));
            textRow.addView(titleView, tp);

            TextView badge = UiTheme.tabular(new TextView(this));
            badge.setTextSize(12.5f);
            badge.setSingleLine(true);
            UiTheme.crisp(badge);
            states[i] = badge;
            UiTheme.applyStepVisual(this, dot, i + 1, badge, "等待", UiTheme.StepState.WAITING);
            textRow.addView(badge, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            rightCol.addView(textRow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            if (i < STEPS.length - 1) {
                UiTheme.divider(this, rightCol);
            }

            row.addView(rightCol, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            block.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        alertCard = UiTheme.surfaceCard(this, page, 0xFFFFF7F7, 0x24C52A3A);
        TextView alertTitle = UiTheme.sectionTitle(this, alertCard, "已停在入口（未拉起目标应用）");
        alertTitle.setTextColor(UiTheme.resolveColor(this, UiTheme.DANGER));
        detail = UiTheme.text(this, alertCard, "", 13.5f, 0xFF7B212A);
        detail.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams dpDetail = (LinearLayout.LayoutParams) detail.getLayoutParams();
        dpDetail.bottomMargin = dp(10);
        detail.setLayoutParams(dpDetail);
        repair = action(alertCard, "重新检测", true, () -> {
            if (fix != null) fix.run();
        });
        inspectNetwork = listAction(alertCard, "查看九项网络检测明细", () ->
                startActivity(new Intent(this, NetworkCheckActivity.class)));
        ((LinearLayout.LayoutParams) inspectNetwork.getLayoutParams()).topMargin = dp(4);
        inspectNetwork.setVisibility(View.GONE);
        UiTheme.trimLastBottomMargin(alertCard);
        alertCard.setVisibility(View.GONE);

        action(page, "返回环境", false, this::finish);
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        checkOnFirstFocus();
    }

    @Override
    protected void onPause() {
        foreground = false;
        stopStepPulses();
        super.onPause();
    }

    private void stopStepPulses() {
        if (pipelinePill != null) TactileMotion.stopPulse(pipelinePill);
        for (TextView dot : stepDots) {
            if (dot != null) TactileMotion.stopPulse(dot);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) checkOnFirstFocus();
    }

    private void checkOnFirstFocus() {
        if (foreground && hasWindowFocus() && (!checkedOnFocus || retryAfterPrivateSettings) && privacy != null) {
            checkedOnFocus = true;
            boolean review = retryAfterPrivateSettings && retryExplicitReview;
            retryAfterPrivateSettings = false;
            if (profile.isBoundWorkProfile()) privacy.clearClipboardOnWindowFocus(this);
            check(review);
        }
    }

    private void check(boolean explicitReview) {
        if (checking || !foreground || isDestroyed()) return;
        checking = true;
        alertCard.setVisibility(View.GONE);
        repair.setVisibility(View.GONE);
        inspectNetwork.setVisibility(View.GONE);
        detail.setText("");
        if (pipelinePill != null) {
            pipelinePill.setText("核验中 1/6");
            UiTheme.applyPillTone(this, pipelinePill, UiTheme.Tone.WARN);
            TactileMotion.pulseStepDot(pipelinePill);
        }
        int idleRail = UiTheme.resolveColor(this, UiTheme.BORDER_SUBTLE);
        for (int i = 0; i < states.length; i++) {
            UiTheme.applyStepVisual(this, stepDots[i], i + 1, states[i], "等待", UiTheme.StepState.WAITING);
            if (i < stepBottomRails.length) {
                if (stepBottomRails[i] != null) stepBottomRails[i].setBackgroundColor(idleRail);
                if (stepTopRails[i] != null) stepTopRails[i].setBackgroundColor(idleRail);
            }
        }
        worker.execute(() -> {
            try {
                verify(explicitReview);
            } catch (RuntimeException | LinkageError unavailable) {
                fail(0, "暂时无法核对环境状态。", "重新检测", () -> check(explicitReview));
            }
        });
    }

    private void verify(boolean explicitReview) {
        stage(0, "检查中", UiTheme.Tone.INFO);
        if (!profile.isRouteProfile()) {
            fail(0, "当前入口未绑定已开启的专用隔离资料。", "回到环境", this::finish);
            return;
        }
        boolean work = profile.isBoundWorkProfile();
        stage(0, "通过", UiTheme.Tone.OK);

        stage(1, "检查中", UiTheme.Tone.INFO);
        ProfileGate.TargetStatus target = play ? null : profile.targetStatus();
        boolean targetReady = play ? (chrome ? profile.canOpenWorkChromeInPlayStore() : profile.canOpenWorkPlayStore())
                : target == ProfileGate.TargetStatus.VERIFIED && profile.isRouteSignInReady();
        if (!targetReady) {
            failTargetOrLogin(work, explicitReview, target);
            return;
        }
        stage(1, play ? "官方商店可用" : "通过", UiTheme.Tone.OK);

        stage(2, "检查中", UiTheme.Tone.INFO);
        if (!privacyAllowsLaunch(work)) {
            failPrivacyOrLocation(work, explicitReview);
            return;
        }
        if (!metadata.timezoneMatches() && (metadata.strictTimeZone() || !timezoneAcknowledged)) {
            if (metadata.strictTimeZone()) {
                fail(2, "系统时区与为环境设置的时区不符。", "打开 Android 日期和时间设置", () ->
                        startActivity(new Intent(Settings.ACTION_DATE_SETTINGS)));
            } else {
                fail(2, "系统时区与为环境设置的时区不符。", "知情继续检查", () -> {
                    timezoneAcknowledged = true;
                    check(explicitReview);
                });
            }
            return;
        }
        stage(2, work ? "通过" : privatePrivacyShortLabel(), UiTheme.Tone.OK);

        stage(3, "检查中", UiTheme.Tone.INFO);
        if (!work) {
            try {
                vpn.preparePrivateLockdown();
            } catch (VpnController.Failure blocked) {
                failLockdown(false, explicitReview, blocked.getMessage());
                return;
            }
        }
        if (!lockdownVerified(work)) {
            failLockdown(work, explicitReview, null);
            return;
        }
        stage(3, "通过", UiTheme.Tone.OK);

        if (ReverificationState.isRequired(this) && !explicitReview) {
            fail(4, "新配置、升级或恢复后，需要在本机重新核对线路。", "确认并重新验证", () -> check(true));
            return;
        }
        stage(4, "检查中", UiTheme.Tone.INFO);
        try {
            if (ReverificationState.isRequired(this)) vpn.confirmRouteAfterReview();
            vpn.probe(true);
        } catch (VpnController.Failure failed) {
            if (!privacyAllowsLaunch(work)) {
                failPrivacyOrLocation(work, explicitReview);
                return;
            }
            String reason = failed.getMessage();
            int step = reason != null && reason.contains("公网地址与预期") ? 5 : 4;
            if (step == 5) stage(4, "HTTPS 已通", UiTheme.Tone.OK);
            fail(step, reason, "重新验证线路", () -> check(explicitReview));
            return;
        }
        stage(4, "通过", UiTheme.Tone.OK);
        stage(5, "与预期一致", UiTheme.Tone.OK);
        runOnUiThread(this::openAfterProof);
    }

    private void openAfterProof() {
        if (isDestroyed() || isFinishing()) return;
        checking = false;
        boolean work = profile.isBoundWorkProfile();
        if (!profile.isRouteProfile()) {
            showFailure(0, "当前隔离资料的身份已改变。", "回到环境", this::finish);
            return;
        }
        if (!privacyAllowsLaunch(work)) {
            failPrivacyOrLocation(work, false);
            return;
        }
        if (!foreground || !hasWindowFocus() || !lockdownVerified(work) || ReverificationState.isRequired(this)
                || !vpn.readyForLaunch()) {
            showFailure(5, "环境状态已改变，需要重新确认。", "重新检测", () -> check(false));
            return;
        }
        try {
            if (play && chrome) profile.openWorkChromeInPlayStore(this);
            else if (play) profile.openTargetInWorkPlayStore(this);
            else profile.launchTarget(this);
            finish();
        } catch (IllegalStateException changed) {
            if (!privacyAllowsLaunch(work)) {
                failPrivacyOrLocation(work, false);
                return;
            }
            if (!lockdownVerified(work)) {
                failLockdown(work, false, changed.getMessage());
                return;
            }
            if (!play) {
                ProfileGate.TargetStatus target = profile.targetStatus();
                if (target != ProfileGate.TargetStatus.VERIFIED) {
                    failTarget(work, false, target);
                    return;
                }
            }
            showFailure(1, changed.getMessage(), "打开环境配置", this::goToSettings);
        }
    }

    private boolean privacyAllowsLaunch(boolean work) {
        return work ? privacy.snapshot().ready() : profile.privateLocationAllowsLaunch(play);
    }

    private String privatePrivacyShortLabel() {
        return profile.privateLocationStatus() == ProfileGate.PrivateLocationStatus.NOT_INSTALLED
                ? "待装包核对"
                : "定位未授 · 通过";
    }

    private boolean lockdownVerified(boolean work) {
        return work ? profile.isOwnAlwaysOnLockdownEnabled() : vpn.isEnvironmentLockdownEnabled();
    }

    private void failLockdown(boolean work, boolean explicitReview, String reason) {
        if (work) {
            fail(3, "工作资料的始终开启 VPN 和断线阻断尚未启用。", "配置工作资料 VPN", this::goToSettings);
        } else {
            String detailText = reason == null || reason.isBlank()
                    ? "Android 未确认当前私密空间的始终开启 VPN 与断线阻断。" : reason;
            fail(3, detailText, "打开私密空间 VPN 设置", () ->
                    openSettingsAndRecheck(explicitReview, () -> profile.openPrivateVpnSettings(this)));
        }
    }

    private void failTargetOrLogin(boolean work, boolean explicitReview, ProfileGate.TargetStatus target) {
        if (play) {
            fail(1, "当前资料中的受支持 Google Play 商店或服务不可用。", "打开环境配置", this::goToSettings);
            return;
        }
        if (target != ProfileGate.TargetStatus.VERIFIED) {
            failTarget(work, explicitReview, target);
            return;
        }
        if (!profile.hasPlayStack()) {
            fail(1, "请先在当前资料中启用 Google Play 商店与 Play 服务。", "打开环境配置", this::goToSettings);
            return;
        }
        if (!profile.hasWorkChrome()) {
            if (profile.canOpenWorkChromeInPlayStore() && vpn.hasConfiguration() && lockdownVerified(work)) {
                fail(1, "登录回跳需要当前资料内的官方 Chrome 浏览器。", "验证线路后安装 Chrome", () -> {
                    startActivity(chromeIntent(this));
                    finish();
                });
            } else {
                fail(1, "请在当前资料的 Google Play 安装官方 Chrome 浏览器。", "打开环境配置", this::goToSettings);
            }
            return;
        }
        if (!profile.isDefaultBrowserChrome()) {
            fail(1, "请在系统默认应用设置中将当前资料的 Chrome 设为默认浏览器，确保登录回跳留在环境内。",
                    "打开默认浏览器设置", () -> openSettingsAndRecheck(explicitReview, () -> {
                        if (work) privacy.openDefaultBrowserSettings(this);
                        else profile.openPrivateDefaultAppsSettings(this);
                    }));
            return;
        }
        fail(1, "请核对当前资料内的官方 ChatGPT、Play 安装来源和登录浏览器。", "打开环境配置", this::goToSettings);
    }

    private void failTarget(boolean work, boolean explicitReview, ProfileGate.TargetStatus target) {
        String reason = getString(target.description);
        switch (target) {
            case PAUSED, DISABLED -> {
                boolean canResume = work && target == ProfileGate.TargetStatus.PAUSED;
                fail(1, reason, getString(canResume ? R.string.work_target_resume_action : R.string.work_target_settings_action), () -> {
                    if (canResume && profile.resumePausedTarget()) check(explicitReview);
                    else openSettingsAndRecheck(explicitReview, () -> profile.openTargetAppSettings(this));
                });
            }
            case UNAVAILABLE -> fail(1, reason, getString(R.string.work_target_retry_action), () -> check(explicitReview));
            case MISSING, INSTALLER_MISMATCH, SIGNER_MISMATCH, NO_LAUNCHER -> {
                if (!vpn.hasConfiguration() || !lockdownVerified(work)) {
                    fail(1, reason + " 完成线路配置和 Android 断线阻断后可打开本资料的 Google Play。",
                            "打开环境配置", this::goToSettings);
                } else if (profile.canOpenWorkPlayStore()) {
                    fail(1, reason, "验证线路后打开 Google Play", () -> {
                        startActivity(playIntent(this));
                        finish();
                    });
                } else {
                    fail(1, reason + " 当前资料的 Google Play 页面不可用，请检查商店和 Play 服务。",
                            "打开环境配置", this::goToSettings);
                }
            }
            default -> fail(1, reason, "打开环境配置", this::goToSettings);
        }
    }

    private void failPrivacyOrLocation(boolean work, boolean explicitReview) {
        if (work) {
            failPrivacy(explicitReview);
            return;
        }
        fail(2, "请在私密空间的应用详情中确认 ChatGPT 的定位权限未获授权。", "打开 ChatGPT 权限设置", () ->
                openSettingsAndRecheck(explicitReview, () -> profile.openPrivateTargetSettings(this)));
    }

    private void openSettingsAndRecheck(boolean explicitReview, Runnable openSettings) {
        try {
            openSettings.run();
            retryAfterPrivateSettings = true;
            retryExplicitReview = explicitReview;
        } catch (IllegalStateException unavailable) {
            detail.setText(unavailable.getMessage());
            alertCard.setVisibility(View.VISIBLE);
        }
    }

    private void failPrivacy(boolean explicitReview) {
        fail(2, "工作资料的隐私基线未通过核对。", "应用隐私基线后重试", () -> {
            try {
                privacy.applyBaseline();
                check(explicitReview);
            } catch (IllegalStateException unavailable) {
                detail.setText("无法应用当前设备的工作资料隐私基线。");
                alertCard.setVisibility(View.VISIBLE);
            }
        });
    }

    private void stage(int step, String status, UiTheme.Tone tone) {
        runOnUiThread(() -> {
            if (!isDestroyed()) {
                UiTheme.StepState state = tone == UiTheme.Tone.OK ? UiTheme.StepState.PASSED
                        : tone == UiTheme.Tone.INFO ? UiTheme.StepState.ACTIVE : UiTheme.StepState.WAITING;
                UiTheme.applyStepVisual(this, stepDots[step], step + 1, states[step], status, state);
                if (state == UiTheme.StepState.ACTIVE) {
                    TactileMotion.pulseStepDot(stepDots[step]);
                    if (pipelinePill != null) {
                        pipelinePill.setText("核验中 " + (step + 1) + "/6");
                        UiTheme.applyPillTone(this, pipelinePill, UiTheme.Tone.WARN);
                    }
                } else if (state == UiTheme.StepState.PASSED) {
                    TactileMotion.popPassedDot(stepDots[step]);
                    if (pipelinePill != null && step == STEPS.length - 1) {
                        TactileMotion.stopPulse(pipelinePill);
                        pipelinePill.setText("全部通过");
                        UiTheme.applyPillTone(this, pipelinePill, UiTheme.Tone.OK);
                    }
                } else {
                    TactileMotion.stopPulse(stepDots[step]);
                }
                if (step < stepBottomRails.length) {
                    int linkColor = tone == UiTheme.Tone.OK
                            ? (UiTheme.isDark(this) ? 0x6634D38B : 0x5515804E)
                            : UiTheme.resolveColor(this, UiTheme.BORDER_SUBTLE);
                    if (stepBottomRails[step] != null) TactileMotion.animateBackgroundColor(stepBottomRails[step], linkColor);
                    if (stepTopRails[step] != null) TactileMotion.animateBackgroundColor(stepTopRails[step], linkColor);
                }
            }
        });
    }

    private void fail(int step, String reason, String label, Runnable callback) {
        runOnUiThread(() -> showFailure(step, reason, label, callback));
    }

    private void showFailure(int step, String reason, String label, Runnable callback) {
        if (isFinishing() || isDestroyed()) return;
        checking = false;
        stopStepPulses();
        if (pipelinePill != null) {
            pipelinePill.setText("第 " + (step + 1) + " 步拦截");
            UiTheme.applyPillTone(this, pipelinePill, UiTheme.Tone.DANGER);
        }
        UiTheme.applyStepVisual(this, stepDots[step], step + 1, states[step], "已拦截", UiTheme.StepState.BLOCKED);
        detail.setText(reason);
        fix = callback;
        repair.setText(label);
        repair.setVisibility(View.VISIBLE);
        inspectNetwork.setVisibility(step >= 3 && profile.isRouteProfile() ? View.VISIBLE : View.GONE);
        boolean wasHidden = alertCard.getVisibility() != View.VISIBLE;
        if (wasHidden) TactileMotion.animateReveal(alertCard);
        else alertCard.setVisibility(View.VISIBLE);
        TactileMotion.hapticReject(alertCard);
    }

    private void goToSettings() {
        if (profile.isPrivateRouteProfile()) startActivity(new Intent(this, PrivateEnvironmentActivity.class));
        else startActivity(MainActivity.settingsIntent(this));
        finish();
    }

    @Override
    protected void onDestroy() {
        stopStepPulses();
        worker.shutdownNow();
        super.onDestroy();
    }
}

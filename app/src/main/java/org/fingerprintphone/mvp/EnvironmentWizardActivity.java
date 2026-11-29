package org.fingerprintphone.mvp;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Comparator;
import java.util.HashSet;

public final class EnvironmentWizardActivity extends ProductPage {
    private static final int PROVISION_WORK = 1;
    private static final long PROVISION_WAIT_MILLIS = 30_000;
    private static final long PROVISION_POLL_MILLIS = 500;
    private final Handler profileHandler = new Handler(Looper.getMainLooper());
    private final Runnable checkProvisioning = this::checkProvisioning;
    private ProfileGate profile;
    private EnvironmentStore metadata;
    private VpnController vpn;
    private TextView message;
    private long provisioningDeadline;
    private boolean foreground;
    private boolean activationRetryRunning;
    private String warning;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        profile = new ProfileGate(this);
        metadata = new EnvironmentStore(this);
        vpn = ((FingerprintApplication) getApplication()).vpnController();
        if (state != null) {
            provisioningDeadline = state.getLong("provisioningDeadline");
            warning = state.getString("warning");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        render();
        checkProvisioning();
    }

    @Override
    protected void onPause() {
        foreground = false;
        profileHandler.removeCallbacks(checkProvisioning);
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putLong("provisioningDeadline", provisioningDeadline);
        state.putString("warning", warning);
    }

    private void render() {
        LinearLayout content = page("新建与配置环境",
                "先建隔离资料与双跳锁定，再进入环境商店安装应用。", true);
        message = UiTheme.banner(this, content, "", UiTheme.Tone.WARN);
        showWarning(warning);

        ProfileGate.WorkProfileSetup setup = profile.workProfileSetup();
        boolean waiting = provisioningDeadline != 0;
        boolean bound = setup == ProfileGate.WorkProfileSetup.BOUND;
        boolean configured = bound && vpn.hasConfiguration();
        boolean locked = bound && profile.isOwnAlwaysOnLockdownEnabled();
        ProfileGate.TargetStatus target = profile.targetStatus();
        boolean targetReady = bound && target == ProfileGate.TargetStatus.VERIFIED;
        boolean signInReady = targetReady && profile.isWorkSignInReady();

        boolean step2Done = bound;
        boolean step3Done = bound && configured && locked;
        boolean step4Done = step3Done && profile.hasPlayStack() && signInReady;
        addProgressStrip(content, new boolean[]{true, step2Done, step3Done, step4Done});

        LinearLayout identity = step(content, "01", "选定目标 App",
                targetReady ? "已核验" : bound ? getString(target.label) : "内置认证目录",
                targetReady ? UiTheme.Tone.OK : UiTheme.Tone.NEUTRAL, false, !targetReady);
        LinearLayout appSummary = inset(identity);
        TextView rec = text(appSummary, "官方推荐 · ChatGPT", 14.5f, INK);
        rec.setTypeface(UiTheme.TYPE_SEMIBOLD);
        UiTheme.crisp(rec);
        text(appSummary, metadata.name() + " · " + metadata.group(), 12.5f, MUTED);
        text(appSummary, getText(target.description), 12.5f, targetReady ? UiTheme.APPLE_GREEN : MUTED);
        UiTheme.trimLastBottomMargin(appSummary);
        listAction(identity, "设置名称与分组", this::editIdentity);
        listAction(identity, "查看本机可启动应用", this::showInstalledCandidates);
        if (bound) {
            listAction(identity, "前往环境详情与隐私策略", () ->
                    startActivity(new Intent(this, EnvironmentDetailActivity.class)));
        }
        UiTheme.trimLastBottomMargin(identity);

        LinearLayout space = step(content, "02", "创建 Android 工作资料",
                waiting ? "等待系统" : workStatus(setup),
                bound ? UiTheme.Tone.OK : UiTheme.Tone.WARN, false, false);
        if (waiting) {
            text(space, "Android 正在启用工作资料。就绪后将打开工作资料中的斗之气三段。", 13, MUTED);
        } else {
            boolean showChecks = switch (setup) {
                case BOUND, ACTIVATION_PENDING, ENTRY_CANDIDATE, QUIET, CREATE -> false;
                default -> true;
            };
            CharSequence description = getText(setup.description);
            if (showChecks) description = description + "\n\n" + profile.workProfileChecks(setup);
            TextView workDescription = text(space, description, 13, bound ? UiTheme.APPLE_GREEN : MUTED);
            if (showChecks) workDescription.setTextIsSelectable(true);
            addWorkProfileAction(space, setup);
            if (!bound && PersonalRouteAccess.isAvailable(this)) {
                listAction(space, getText(R.string.personal_chatgpt_entry), () ->
                        startActivity(new Intent(this, PersonalRouteActivity.class)));
            }
        }
        UiTheme.trimLastBottomMargin(space);

        LinearLayout line = step(content, "03", "配置双跳和断线阻断",
                locked && configured ? "双跳已锁" : "关键防泄漏步",
                locked && configured ? UiTheme.Tone.OK : UiTheme.Tone.WARN, true, !(locked && configured));
        text(line, configured ? (locked ? "已配置线路并启用断线阻断。" : "已配置线路，待启用断线阻断。")
                : "进入专用工作资料后配置双跳并启用断线阻断。", 13, MUTED);
        if (bound) {
            if (locked && configured) {
                action(line, "配置线路与 VPN", false, this::openRouteSettings);
            } else {
                tonalAction(line, "配置线路与 VPN", this::openRouteSettings);
            }
            listAction(line, "网络环境检测", () -> startActivity(new Intent(this, NetworkCheckActivity.class)));
        }
        UiTheme.trimLastBottomMargin(line);

        addInstallStep(content, setup, waiting, configured, locked, target, signInReady);
    }

    private String workStatus(ProfileGate.WorkProfileSetup setup) {
        return switch (setup) {
            case BOUND -> "已绑定";
            case ACTIVATION_PENDING -> activationRetryRunning ? "激活中" : "待激活";
            case ENTRY_CANDIDATE -> "待核对绑定";
            case QUIET -> "已暂停";
            case CREATE -> "待创建";
            case PROFILE_TYPE_UNKNOWN, SYSTEM_STATUS_UNAVAILABLE -> "待核对系统";
            case SYSTEM_LOCKED -> "待解锁";
            case ORGANIZATION_MANAGED -> "组织管理";
            case SYSTEM_RESTRICTED, SYSTEM_PROVISIONING_DENIED -> "创建受限";
            default -> "暂不可用";
        };
    }

    private void addWorkProfileAction(LinearLayout block, ProfileGate.WorkProfileSetup setup) {
        switch (setup) {
            case BOUND -> { }
            case ACTIVATION_PENDING -> action(block, getText(R.string.work_setup_retry_activation), true,
                    this::retryActivation).setEnabled(!activationRetryRunning);
            case ENTRY_CANDIDATE -> action(block, getText(R.string.work_setup_open_candidate), true,
                    () -> tryAction(profile::enterWorkProfile));
            case CREATE -> action(block, "创建专用工作资料", true, () -> tryAction(() ->
                    startActivityForResult(profile.createProvisioningIntent(), PROVISION_WORK)));
            case QUIET, WRONG_PROFILE, ALREADY_MANAGED, PROFILE_TYPE_UNKNOWN, ORGANIZATION_MANAGED,
                    UNSUPPORTED, SYSTEM_SETUP_UNAVAILABLE, SYSTEM_RESTRICTED, SYSTEM_PROVISIONING_DENIED,
                    SYSTEM_STATUS_UNAVAILABLE -> {
                action(block, getText(R.string.environment_android_settings), true,
                        () -> tryAction(() -> profile.openWorkProfileSettings(this)));
                action(block, "重新检查工作资料", false, this::retry);
            }
            case SYSTEM_LOCKED -> action(block, "解锁后重新检查", true,
                    this::retry);
        }
    }

    private void retryActivation() {
        if (activationRetryRunning) return;
        activationRetryRunning = true;
        warning = null;
        render();
        new Thread(() -> {
            String failure = null;
            try {
                profile.retryPendingWorkProfileActivation();
            } catch (IllegalStateException unavailable) {
                failure = unavailable.getMessage();
            }
            String result = failure;
            runOnUiThread(() -> {
                activationRetryRunning = false;
                if (isFinishing() || isDestroyed()) return;
                warning = result;
                if (foreground) render();
            });
        }, "work-profile-activation-retry").start();
    }

    private void addInstallStep(LinearLayout content, ProfileGate.WorkProfileSetup setup, boolean waiting,
                                boolean configured, boolean locked, ProfileGate.TargetStatus target,
                                boolean signInReady) {
        boolean bound = setup == ProfileGate.WorkProfileSetup.BOUND;
        boolean playReady = bound && configured && locked && profile.hasPlayStack();
        boolean readyToCheck = playReady && signInReady;
        LinearLayout install = step(content, "04", "官方安装与登录",
                readyToCheck ? "可启动预检" : playReady ? "待完成安装与登录" : "待完成前置条件",
                readyToCheck ? UiTheme.Tone.OK : UiTheme.Tone.WARN, false, false);
        if (waiting) {
            text(install, "正在等待 Android 启用工作资料。", 13, MUTED);
        } else if (!bound) {
            text(install, "在专用工作资料中配置双跳、开启断线阻断，再由此打开该资料的 Google Play。", 13, MUTED);
        } else if (target == ProfileGate.TargetStatus.PAUSED || target == ProfileGate.TargetStatus.DISABLED) {
            text(install, getText(target.description), 13, MUTED);
            if (target == ProfileGate.TargetStatus.PAUSED) {
                action(install, getString(R.string.work_target_resume_action), true, () -> tryAction(() -> {
                    if (profile.resumePausedTarget()) retry();
                    else profile.openTargetAppSettings(this);
                }));
            } else {
                action(install, getString(R.string.work_target_settings_action), true, () ->
                        tryAction(() -> profile.openTargetAppSettings(this)));
            }
        } else if (!configured || !locked) {
            text(install, configured ? "先授权 VPN 并启用 Android 断线阻断。"
                    : "先在工作资料保存双跳线路，再授权 VPN 并启用 Android 断线阻断。", 13, MUTED);
            action(install, "打开线路与断线阻断设置", true, this::openRouteSettings);
        } else if (!playReady) {
            text(install, "请检查工作资料中的 Google Play 商店和 Play 服务是否已安装、启用。", 13, MUTED);
            action(install, "打开当前资料的应用设置", true, () -> tryAction(this::openLocalAppSettings));
            action(install, "重新检查安装条件", false, this::retry);
        } else if (target != ProfileGate.TargetStatus.VERIFIED) {
            text(install, getText(target.description), 13, MUTED);
            if (!target.canRepairInPlay()) {
                action(install, getString(R.string.work_target_retry_action), true, this::retry);
            } else {
                if (profile.canOpenWorkPlayStore()) {
                    action(install, "验证线路后打开 Google Play", true, () ->
                            startActivity(LaunchGateActivity.playIntent(this)));
                } else {
                    showPlayListingUnavailable(install);
                }
                if (!profile.hasWorkChrome() && profile.canOpenWorkChromeInPlayStore()) {
                    action(install, "验证线路后安装工作 Chrome", false, () ->
                            startActivity(LaunchGateActivity.chromeIntent(this)));
                }
            }
        } else if (!profile.hasWorkChrome()) {
            text(install, "登录回跳需要工作资料中的官方 Chrome。", 13, MUTED);
            if (profile.canOpenWorkChromeInPlayStore()) {
                action(install, "验证线路后安装工作 Chrome", true, () ->
                        startActivity(LaunchGateActivity.chromeIntent(this)));
            } else {
                showPlayListingUnavailable(install);
            }
        } else if (!profile.isDefaultBrowserChrome()) {
            text(install, "将工作资料的 Chrome 设为默认浏览器，登录回跳将通过此资料内的浏览器处理。",
                    13, MUTED);
            tonalAction(install, "将工作 Chrome 设为默认浏览器", () ->
                    tryAction(() -> new WorkPrivacyPolicy(this).openDefaultBrowserSettings(this)));
        } else if (readyToCheck) {
            text(install, "同一工作资料中的官方 ChatGPT 与默认浏览器均已核验。启动前将验证线路。", 13, ACCENT);
            action(install, "启动预检并打开 ChatGPT", true, () ->
                    startActivity(new Intent(this, LaunchGateActivity.class)));
        } else {
            text(install, "安装或登录条件发生变化，请重新检查。", 13, MUTED);
            action(install, "重新检查安装条件", false, this::retry);
        }
        UiTheme.trimLastBottomMargin(install);
    }

    private void showPlayListingUnavailable(LinearLayout install) {
        text(install, "当前工作资料的 Google Play 无法打开此应用页面。", 13, MUTED);
        action(install, "打开当前资料的应用设置", true, () -> tryAction(this::openLocalAppSettings));
        action(install, "重新检查安装条件", false, this::retry);
    }

    private void openRouteSettings() {
        tryAction(() -> startActivity(MainActivity.settingsIntent(this)));
    }

    private void openLocalAppSettings() {
        if (!profile.isBoundWorkProfile()) {
            throw new IllegalStateException("请在已绑定的工作资料中打开应用设置。");
        }
        Intent intent = new Intent(Settings.ACTION_APPLICATION_SETTINGS);
        ResolveInfo handler = getPackageManager().resolveActivity(intent,
                PackageManager.MATCH_DEFAULT_ONLY | PackageManager.MATCH_SYSTEM_ONLY);
        if (handler == null || handler.activityInfo == null || !handler.activityInfo.exported
                || handler.activityInfo.applicationInfo == null || "android".equals(handler.activityInfo.packageName)
                || !Process.myUserHandle().equals(UserHandle.getUserHandleForUid(handler.activityInfo.applicationInfo.uid))) {
            throw new IllegalStateException("当前资料未提供 Android 应用设置入口。");
        }
        intent.setComponent(new ComponentName(handler.activityInfo.packageName, handler.activityInfo.name));
        startActivity(intent);
    }

    private void retry() {
        warning = null;
        render();
    }

    private void addProgressStrip(LinearLayout content, boolean[] done) {
        int completed = 0;
        int active = -1;
        for (int i = 0; i < done.length; i++) {
            if (done[i]) completed++;
            else if (active == -1) active = i;
        }
        LinearLayout strip = card(content);
        strip.setPadding(dp(18), dp(13), dp(18), dp(14));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.bottomMargin = dp(9);
        strip.addView(head, hp);

        TextView label = UiTheme.cardHeading(this, "防泄漏配置进度", 14.5f, INK);
        head.addView(label, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(UiTheme.pill(this, completed + " / " + done.length + " 已就绪",
                completed == done.length ? UiTheme.Tone.OK : UiTheme.Tone.WARN));

        LinearLayout track = new LinearLayout(this);
        track.setOrientation(LinearLayout.HORIZONTAL);
        boolean dark = UiTheme.isDark(this);
        for (int i = 0; i < done.length; i++) {
            View seg = new View(this);
            int color = done[i] ? UiTheme.resolveColor(this, UiTheme.APPLE_GREEN)
                    : i == active ? UiTheme.primary(this)
                    : (dark ? 0xFF282C36 : 0xFFE4E6EC);
            seg.setBackground(UiTheme.fillRounded(this, color, 999));
            seg.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, dp(4), 1f);
            if (i > 0) sp.setMarginStart(dp(6));
            track.addView(seg, sp);
        }
        strip.addView(track, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private LinearLayout step(LinearLayout content, String num, String label,
                              String badgeText, UiTheme.Tone badgeTone, boolean highlight, boolean staticChip) {
        LinearLayout block = highlight ? accentCard(content) : card(content);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.bottomMargin = dp(8);
        block.addView(header, hp);

        boolean dark = UiTheme.isDark(this);
        TextView numBadge = UiTheme.tabular(new TextView(this));
        boolean completed = badgeTone == UiTheme.Tone.OK || "01".equals(num);
        boolean active = !completed && badgeTone == UiTheme.Tone.WARN;
        numBadge.setText(completed ? "✓" : num);
        numBadge.setTextSize(completed ? 13f : 12f);
        numBadge.setTypeface(UiTheme.TYPE_SEMIBOLD);
        UiTheme.crisp(numBadge);
        numBadge.setTextColor(completed ? UiTheme.resolveColor(this, UiTheme.APPLE_GREEN)
                : active ? UiTheme.primaryInk(this) : UiTheme.inkSecondary(this));
        numBadge.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable circle = UiTheme.fillRounded(this,
                completed ? (dark ? 0x2634D38B : 0x1A15804E)
                        : active ? (dark ? UiTheme.BLUE_SOFT_DARK : UiTheme.BLUE_SOFT)
                        : (dark ? UiTheme.BG_SECONDARY_BTN_DARK : UiTheme.BG_SECONDARY_BTN), 999);
        if (active) {
            circle.setStroke(Math.max(1, UiTheme.dp(this, .55f)), dark ? 0x3DFF852E : 0x26FF6B00);
        }
        numBadge.setBackground(circle);
        numBadge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(dp(28), dp(28));
        np.setMarginEnd(dp(10));
        header.addView(numBadge, np);

        TextView heading = UiTheme.cardHeading(this, label, 16f, INK);
        heading.setAccessibilityHeading(true);
        header.addView(heading, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        header.addView(staticChip ? UiTheme.chip(this, badgeText, badgeTone)
                : UiTheme.pill(this, badgeText, badgeTone));
        return block;
    }

    private void editIdentity() {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), dp(8), dp(20), dp(4));
        EditText name = new EditText(this);
        name.setHint("输入环境名称");
        name.setSingleLine();
        name.setText(metadata.name());
        UiTheme.addLabeledInput(this, fields, "环境名称", name);
        EditText group = new EditText(this);
        group.setHint("输入分组名称");
        group.setSingleLine();
        group.setText(metadata.group());
        UiTheme.addLabeledInput(this, fields, "环境分组", group);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("设置名称与分组").setView(fields)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton("保存", null).create();
        dialog.setOnShowListener(ignored -> {
            UiTheme.tintDialogButtons(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                try {
                    if (metadata.saveIdentity(name.getText().toString(), group.getText().toString())) {
                        dialog.dismiss();
                        render();
                    } else {
                        name.setError("无法保存，请重试");
                        TactileMotion.shakeError(name);
                    }
                } catch (IllegalArgumentException invalid) {
                    name.setError("环境名称和分组不能为空或包含控制字符");
                    TactileMotion.shakeError(name);
                }
            });
        });
        dialog.show();
    }

    private void showInstalledCandidates() {
        var launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        var packages = getPackageManager();
        var discovered = packages.queryIntentActivities(launcher, 0);
        var unique = new HashSet<String>();
        unique.add(getPackageName());
        unique.add(ProfileGate.TARGET_PACKAGE);
        var apps = discovered.stream().filter(item -> item.activityInfo != null)
                .sorted(Comparator.comparing(item -> item.loadLabel(packages).toString()))
                .filter(item -> unique.add(item.activityInfo.packageName)).limit(100)
                .map(item -> visibleLabel(item) + " · 待兼容性验收").toArray(CharSequence[]::new);
        CharSequence[] candidates = new CharSequence[apps.length + 1];
        candidates[0] = "官方 ChatGPT · " + getString(profile.targetStatus().description);
        System.arraycopy(apps, 0, candidates, 1, apps.length);
        var builder = new AlertDialog.Builder(this).setTitle("当前资料的桌面应用")
                .setPositiveButton(android.R.string.ok, null)
                .setItems(candidates, (dialog, which) -> showWarning(which == 0
                        ? getString(profile.targetStatus().description) : "此应用尚未通过准入验收。"));
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    private String visibleLabel(ResolveInfo info) {
        return info.loadLabel(getPackageManager()).toString();
    }

    private void showWarning(String reason) {
        warning = reason;
        message.setText(reason);
        message.setVisibility(reason == null || reason.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void tryAction(Runnable operation) {
        showWarning(null);
        try {
            operation.run();
        } catch (IllegalStateException failed) {
            showWarning(failed.getMessage());
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            showWarning("当前资料无法打开所选入口，请重新检查。");
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PROVISION_WORK) return;
        if (result == RESULT_OK) {
            warning = null;
            provisioningDeadline = SystemClock.elapsedRealtime() + PROVISION_WAIT_MILLIS;
        } else {
            warning = getString(R.string.environment_provisioning_cancelled);
            provisioningDeadline = 0;
        }
        if (foreground) {
            render();
            checkProvisioning();
        }
    }

    private void checkProvisioning() {
        profileHandler.removeCallbacks(checkProvisioning);
        if (!foreground || provisioningDeadline == 0) return;
        ProfileGate.WorkProfileSetup setup = profile.workProfileSetup();
        long remaining = provisioningDeadline - SystemClock.elapsedRealtime();
        if (setup == ProfileGate.WorkProfileSetup.ENTRY_CANDIDATE || setup == ProfileGate.WorkProfileSetup.BOUND) {
            provisioningDeadline = 0;
            render();
            if (remaining > 0 && setup == ProfileGate.WorkProfileSetup.ENTRY_CANDIDATE) {
                tryAction(profile::enterWorkProfile);
            }
            return;
        }
        if (remaining > 0) {
            profileHandler.postDelayed(checkProvisioning, Math.min(remaining, PROVISION_POLL_MILLIS));
            return;
        }
        provisioningDeadline = 0;
        warning = "Android 尚未报告工作资料已就绪。请查看第 2 步的状态。";
        render();
    }
}

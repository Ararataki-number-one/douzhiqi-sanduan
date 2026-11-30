package org.fingerprintphone.mvp;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.net.InetAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Tab 1 (环境): Calm personal double-hop workspace with single-active ChatGPT / Gemini switching. */
public final class PersonalRouteActivity extends PersonalVpnPage {
    private static final String PLAY = PersonalGoogleLogin.STORE_PACKAGE;
    private static final int EDIT_ROUTE = 71;
    private static final int REQUEST_NOTIFICATIONS = 72;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (foreground && !isFinishing()) {
                render();
                main.postDelayed(this, 1500);
            }
        }
    };

    private ProfileGate profile;
    private VpnController vpn;
    private WorkspaceNav.DockHost dockHost;
    private LinearLayout body;
    private volatile boolean foreground;
    private volatile int epoch;
    private boolean loaded;
    private RouteSummary route;
    private String message;
    private Operation running;
    private long operationGeneration;
    private Screen last;

    private record RouteSummary(String subscription, String entry, String exit, String server, String expected) {}

    private record Screen(PersonalTargetApp activeTarget, RouteSummary route, boolean loaded, boolean enabled,
                          boolean verified, boolean fenced, boolean consent, ProfileGate.TargetStatus target,
                          Operation operation, String message, String failure, String browserLabel,
                          GoogleLoginState googleLogin, boolean notificationsEnabled) {}

    private enum GoogleLoginState {
        OFF("未启用"), UNAVAILABLE("服务不可用"), PENDING("待核验"), READY("已接入双跳");

        final String label;

        GoogleLoginState(String label) { this.label = label; }

        boolean enabled() { return this == PENDING || this == READY; }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        WorkspaceNav.configureTabTransitions(this);
        profile = new ProfileGate(this);
        vpn = ((FingerprintApplication) getApplication()).vpnController();
        if (!PersonalRouteAccess.isAvailable(this)) {
            Toast.makeText(this, "请在已解锁的手机个人区打开斗之气三段。", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        UiTheme.DockScaffold scaffold = UiTheme.scaffoldWithDock(this);
        UiTheme.addBrandBar(this, scaffold.header, "环境", getString(R.string.app_name) + " · 个人双跳隔离");
        dockHost = new WorkspaceNav.DockHost(this, scaffold, WorkspaceNav.TAB_HOME);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        scaffold.content.addView(body, new LinearLayout.LayoutParams(-1, -2));
    }

    @Override protected void onResume() {
        super.onResume();
        if (isFinishing()) return;
        if (dockHost != null) dockHost.onResume();
        foreground = true;
        loadRoute();
        main.removeCallbacks(refresh);
        refresh.run();
    }

    @Override protected void onPause() {
        if (dockHost != null) dockHost.onPause();
        foreground = false;
        epoch++;
        main.removeCallbacks(refresh);
        super.onPause();
    }

    @Override protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    @Override public void finish() {
        super.finish();
        if (dockHost != null) WorkspaceNav.applyLegacyTabTransition(this);
    }

    private void loadRoute() {
        int observedEpoch = epoch;
        loaded = false;
        route = null;
        worker.execute(() -> {
            RouteSummary summary = null;
            String failure = null;
            try {
                var saved = vpn.personalRouteForEdit();
                ClashRoute applied = saved.route();
                if (applied != null) {
                    String server = PersonalEnvironmentEditorActivity.address(applied.exitHost(), applied.exitPort());
                    var binding = saved.binding();
                    summary = new RouteSummary(binding == null ? "原有入口订阅" : binding.subscriptionName(),
                            applied.entryLabel(),
                            binding == null ? "SOCKS5" : binding.fixedExitName(),
                            server, ip(applied.expectedEgress));
                }
            } catch (VpnController.Failure | RuntimeException e) {
                failure = PersonalEnvironmentEditorActivity.problem(e);
            }
            RouteSummary result = summary;
            String error = failure;
            runOnUiThread(() -> {
                if (!foreground || epoch != observedEpoch || isFinishing() || isDestroyed()) return;
                route = result;
                loaded = true;
                if (error != null) message = error;
                render();
            });
        });
    }

    private void render() {
        if (!foreground || body == null || isFinishing() || isDestroyed()) return;
        PersonalTargetApp activeTarget = PersonalTargetApp.selected(this);
        boolean enabled = PersonalRouteAccess.isEnabled(this);
        boolean verified = loaded && route != null && enabled && vpn.isVerifiedRouteReady();
        boolean fenced = enabled && !verified && vpn.isPersonalTrafficFenced();
        var target = profile.personalTargetStatus(activeTarget);
        String failure = enabled && running == null && !verified ? vpn.runtimeFailure() : null;
        String browserLabel = route == null ? null : loginBrowserLabel(verified);
        boolean googleLoginEnabled = vpn.isPersonalGoogleLoginEnabled();
        GoogleLoginState googleLogin = route != null || googleLoginEnabled
                ? googleLoginState(googleLoginEnabled) : null;
        boolean notificationsEnabled = PersonalScopeDialogs.notificationsEnabled(this);
        Screen next = new Screen(activeTarget, route, loaded, enabled, verified, fenced, waitingForVpn(),
                target, running, message, failure, browserLabel, googleLogin, notificationsEnabled);
        if (next.equals(last)) return;
        last = next;

        body.removeAllViews();
        boolean idle = running == null && !waitingForVpn();

        // Card 1: Featured Hero Environment Card (quiet pure-white surface + 3-row Route Timeline)
        LinearLayout hero = UiTheme.heroGlassCard(this, body);

        LinearLayout identity = new LinearLayout(this);
        identity.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams idLp = new LinearLayout.LayoutParams(-1, -2);
        idLp.bottomMargin = dp(12);
        hero.addView(identity, idLp);

        View avatar = UiTheme.environmentEmblem(this, "shield", UiTheme.PRIMARY, 44, 13);
        LinearLayout.LayoutParams avatarLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        avatarLp.setMarginEnd(dp(12));
        identity.addView(avatar, avatarLp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        identity.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView envTitle = new TextView(this);
        envTitle.setText(activeTarget.label + " · 个人区");
        envTitle.setTextSize(18.5f);
        envTitle.setLetterSpacing(-0.02f);
        envTitle.setTextColor(UiTheme.ink(this));
        envTitle.setTypeface(UiTheme.TYPE_TITLE);
        envTitle.setAccessibilityHeading(true);
        UiTheme.crisp(envTitle);
        titleCol.addView(envTitle);

        TextView envSub = new TextView(this);
        envSub.setText(activeTarget == PersonalTargetApp.GEMINI
                ? "官方 Gemini + Google 应用 · 单应用分流"
                : "官方 ChatGPT · 单应用分流");
        envSub.setTextSize(12.5f);
        envSub.setLetterSpacing(0.005f);
        envSub.setTextColor(UiTheme.inkSecondary(this));
        envSub.setTypeface(UiTheme.TYPE_REGULAR);
        UiTheme.crisp(envSub);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = dp(4);
        titleCol.addView(envSub, subLp);

        View pill = UiTheme.pill(this,
                verified ? "出口已核" : fenced ? "已暂停联网" : route == null ? "待配置" : "未连接",
                verified ? UiTheme.Tone.OK : fenced ? UiTheme.Tone.WARN : UiTheme.Tone.NEUTRAL);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
        pillLp.setMarginStart(dp(8));
        pillLp.topMargin = dp(2);
        identity.addView(pill, pillLp);

        // Single-active app selector: ChatGPT | Gemini
        Button[] targetButtons = new Button[2];
        int selectedIndex = activeTarget == PersonalTargetApp.GEMINI ? 1 : 0;
        LinearLayout targetBar = UiTheme.createSegmentedBar(this, hero,
                new String[]{PersonalTargetApp.CHATGPT.label, PersonalTargetApp.GEMINI.label},
                selectedIndex, targetButtons, index -> {
                    PersonalTargetApp chosen = index == 1 ? PersonalTargetApp.GEMINI : PersonalTargetApp.CHATGPT;
                    if (chosen != PersonalTargetApp.selected(this) && idle) {
                        switchTarget(chosen);
                    }
                });
        LinearLayout.LayoutParams tbLp = (LinearLayout.LayoutParams) targetBar.getLayoutParams();
        tbLp.topMargin = 0;
        tbLp.bottomMargin = dp(10);
        targetBar.setLayoutParams(tbLp);
        for (Button btn : targetButtons) btn.setEnabled(idle);

        // Sleek 3-row Route & Protection Timeline
        UiTheme.divider(this, hero);
        LinearLayout timeline = new LinearLayout(this);
        timeline.setOrientation(LinearLayout.VERTICAL);
        timeline.setPadding(0, dp(10), 0, dp(6));
        hero.addView(timeline, new LinearLayout.LayoutParams(-1, -2));

        String targetRowText = activeTarget == PersonalTargetApp.GEMINI
                ? "Gemini · Google 应用 · Play 服务" : "官方 ChatGPT · 仅放行当前应用";
        UiTheme.addRouteTimelineRow(this, timeline, 0, false, "目标", targetRowText, UiTheme.INK);

        String routeSummaryText = !loaded ? "正在读取配置…"
                : route == null ? "尚未配置双跳线路"
                : route.entry() + " → " + route.exit() + " (" + route.server() + ")";
        TextView routeView = UiTheme.tabular(UiTheme.addRouteTimelineRow(
                this, timeline, 1, false, "线路", routeSummaryText, UiTheme.INK));
        routeView.setMaxLines(2);
        routeView.setEllipsize(android.text.TextUtils.TruncateAt.END);

        String protectionText = verified ? "已连接 · 出口已核 (" + route.expected() + ")"
                : fenced ? "线路未通过 · " + activeTarget.label + " 已暂停联网"
                : route == null ? "请在下方或「线路」配置订阅与固定出口"
                : "已保存 · 待连接并核验出口";
        int protectionColor = verified ? UiTheme.APPLE_GREEN : fenced ? UiTheme.WARNING : UiTheme.INK_SECONDARY;
        UiTheme.addRouteTimelineRow(this, timeline, 2, true, "保护", protectionText, protectionColor);

        String bannerText = activeBanner(activeTarget, failure);
        if (bannerText != null) {
            UiTheme.Tone tone = failure != null || fenced ? UiTheme.Tone.WARN : UiTheme.Tone.INFO;
            UiTheme.banner(this, hero, bannerText, tone);
        }

        // Clean Primary + Secondary Action Row inside Hero Card
        LinearLayout cardActions = new LinearLayout(this);
        cardActions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams caLp = new LinearLayout.LayoutParams(-1, -2);
        caLp.topMargin = dp(4);
        hero.addView(cardActions, caLp);

        if (route == null) {
            Button setupBtn = UiTheme.createButton(this, "配置双跳网络", UiTheme.ButtonStyle.PRIMARY);
            setupBtn.setOnClickListener(v -> openEditor());
            setupBtn.setEnabled(idle && loaded);
            cardActions.addView(setupBtn, new LinearLayout.LayoutParams(-1, -2));
        } else {
            Button editBtn = UiTheme.createButton(this, "修改配置", UiTheme.ButtonStyle.SECONDARY);
            editBtn.setTextSize(14f);
            editBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
            editBtn.setSingleLine(true);
            editBtn.setOnClickListener(v -> openEditor());
            editBtn.setEnabled(idle && loaded);
            LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(0, -2, 1f);
            editLp.setMarginEnd(dp(8));
            cardActions.addView(editBtn, editLp);

            if (verified && target == ProfileGate.TargetStatus.VERIFIED) {
                Button openBtn = UiTheme.createButton(this, "打开 " + activeTarget.label, UiTheme.ButtonStyle.PRIMARY);
                openBtn.setTextSize(14f);
                openBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
                openBtn.setSingleLine(true);
                openBtn.setOnClickListener(v -> start(Operation.OPEN));
                openBtn.setEnabled(idle);
                cardActions.addView(openBtn, new LinearLayout.LayoutParams(0, -2, 1.25f));
            } else if (!verified && target == ProfileGate.TargetStatus.VERIFIED) {
                Button connectOpenBtn = UiTheme.createButton(this, "连接并打开 " + activeTarget.label, UiTheme.ButtonStyle.PRIMARY);
                connectOpenBtn.setTextSize(14f);
                connectOpenBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
                connectOpenBtn.setSingleLine(true);
                connectOpenBtn.setOnClickListener(v -> start(Operation.CONNECT_AND_OPEN));
                connectOpenBtn.setEnabled(idle);
                cardActions.addView(connectOpenBtn, new LinearLayout.LayoutParams(0, -2, 1.35f));
            } else if (!verified) {
                Button connectBtn = UiTheme.createButton(this, "连接并检测", UiTheme.ButtonStyle.PRIMARY);
                connectBtn.setTextSize(14f);
                connectBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
                connectBtn.setSingleLine(true);
                connectBtn.setOnClickListener(v -> start(Operation.CHECK));
                connectBtn.setEnabled(idle);
                cardActions.addView(connectBtn, new LinearLayout.LayoutParams(0, -2, 1.25f));
            } else {
                Button inspectBtn = UiTheme.createButton(this, "查看检测", UiTheme.ButtonStyle.PRIMARY);
                inspectBtn.setTextSize(14f);
                inspectBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
                inspectBtn.setSingleLine(true);
                inspectBtn.setOnClickListener(v -> dockHost.switchTo(WorkspaceNav.TAB_CHECK));
                inspectBtn.setEnabled(idle);
                cardActions.addView(inspectBtn, new LinearLayout.LayoutParams(0, -2, 1.25f));
            }
        }

        if (target != ProfileGate.TargetStatus.VERIFIED) {
            TextView tip = text(hero, ProfileGate.describeStatus(activeTarget, target), 13, MUTED);
            ((LinearLayout.LayoutParams) tip.getLayoutParams()).topMargin = dp(10);
            if (target.canRepairInPlay()) {
                String installPackage = target == ProfileGate.TargetStatus.HOST_MISSING
                        && activeTarget.hostPackage != null
                        ? activeTarget.hostPackage : activeTarget.primaryPackage;
                String installLabel = target == ProfileGate.TargetStatus.HOST_MISSING
                        ? "在 Google Play 查看 Google 应用"
                        : "在 Google Play 查看 " + activeTarget.label;
                externalAction(hero, installLabel, () -> openPlay(installPackage));
            }
            if (target == ProfileGate.TargetStatus.DISABLED || target == ProfileGate.TargetStatus.PAUSED) {
                externalAction(hero, activeTarget.label + " 应用设置", () ->
                        PersonalScopeDialogs.openSystemSettings(this, new Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", activeTarget.primaryPackage, null)), this::vpnMessage));
            }
        }
        UiTheme.trimLastBottomMargin(hero);

        // Card 2: Login Helpers & Connection Controls
        LinearLayout controls = card(body);
        UiTheme.sectionTitle(this, controls, "登录与分流");
        if (route != null) {
            listAction(controls, "首次登录浏览器 · " + next.browserLabel(), this::showLoginBrowser)
                    .setEnabled(idle && loaded);
        }
        if (next.googleLogin() != null) {
            listAction(controls, "Google 登录分流 · " + next.googleLogin().label, this::showGoogleLogin)
                    .setEnabled(idle && (loaded || next.googleLogin().enabled()));
        }
        if (verified || fenced) {
            dangerListAction(controls, "断开当前线路", () -> start(Operation.STOP)).setEnabled(idle);
        }
        if (route != null && !next.notificationsEnabled()) {
            listAction(controls, "开启状态栏通知 · 显示出口与一键断开", () ->
                    PersonalScopeDialogs.requestOrOpenNotificationSettings(this, REQUEST_NOTIFICATIONS)).setEnabled(idle);
        }
        listAction(controls, "分流范围与 VPN 设置",
                () -> PersonalScopeDialogs.showScopeDialog(this, this::vpnMessage)).setEnabled(idle);
        UiTheme.trimLastBottomMargin(controls);
    }

    private String activeBanner(PersonalTargetApp activeTarget, String failure) {
        if (running == Operation.STOP) return "正在断开个人区线路…";
        if (running == Operation.SWITCH_TARGET) return "正在切换至 " + activeTarget.label + " 并核验线路…";
        if (running == Operation.LOGIN_BROWSER) return "正在应用登录浏览器分流…";
        if (running == Operation.GOOGLE_LOGIN_ON) return "正在开启 Google 登录分流…";
        if (running == Operation.GOOGLE_LOGIN_OFF) return "正在关闭 Google 登录分流…";
        if (running == Operation.CONNECT_AND_OPEN) {
            return "正在连接并核验出口，通过后将自动打开 " + activeTarget.label + "…";
        }
        if (running == Operation.CHECK || running == Operation.OPEN || running == Operation.FIRST_LOGIN) {
            return "正在检测完整双跳线路…";
        }
        if (failure != null) return failure;
        return message;
    }

    private void openEditor() {
        message = null;
        startActivityForResult(new Intent(this, PersonalEnvironmentEditorActivity.class), EDIT_ROUTE);
    }

    private void switchTarget(PersonalTargetApp nextTarget) {
        if (!foreground || running != null || waitingForVpn()) return;
        boolean needsVpnConsent = PersonalRouteAccess.isEnabled(this)
                && (vpn.isVerifiedRouteReady() || vpn.isPersonalTrafficFenced());
        if (needsVpnConsent) {
            withPersonalVpn(() -> perform(Operation.SWITCH_TARGET, null, nextTarget));
        } else {
            perform(Operation.SWITCH_TARGET, null, nextTarget);
        }
    }

    private static String ip(InetAddress value) { return value == null ? "尚未测得" : value.getHostAddress(); }

    private String loginBrowserLabel(boolean verified) {
        var selected = PersonalLoginBrowser.selected(this);
        if (selected == null) return PersonalLoginBrowser.selectedPackage(this) == null ? "未启用" : "需重新选择";
        var defaultBrowser = PersonalLoginBrowser.defaultBrowser(this);
        if (defaultBrowser == null) return selected.name() + " · 默认浏览器待核验";
        if (!selected.equals(defaultBrowser)) return selected.name() + " 与默认浏览器不一致";
        return selected.name() + (verified ? " · 双跳已连接" : " · 已保存，待连接");
    }

    private void showLoginBrowser() {
        PersonalTargetApp activeTarget = PersonalTargetApp.selected(this);
        var browser = PersonalLoginBrowser.defaultBrowser(this);
        var selected = PersonalLoginBrowser.selected(this);
        var builder = new AlertDialog.Builder(this)
                .setTitle("首次登录浏览器")
                .setNegativeButton("关闭", null);
        if (browser == null) {
            String guidance = switch (PersonalLoginBrowser.defaultBrowserStatus(this)) {
                case UNTRUSTED_INSTALL -> "当前默认浏览器的安装来源未通过核验。请使用系统自带或从 Google Play 安装的 Chrome 或 Brave。";
                case CUSTOM_TABS_UNAVAILABLE -> "当前默认浏览器的登录页面功能不可用。请启用或更新浏览器，再回来连接双跳。";
                case UNAVAILABLE, READY -> "暂时无法核验当前默认浏览器。请确认已启用 Chrome 或 Brave，再重试。";
                case UNSUPPORTED_DEFAULT -> "请先将官方 Chrome 或 Brave 设为 Android 默认浏览器，再回来开启双跳。";
            };
            builder.setMessage(guidance)
                    .setPositiveButton("设置默认浏览器", (d, which) ->
                            PersonalScopeDialogs.openSystemSettings(this,
                                    new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS), this::vpnMessage));
        } else {
            boolean current = browser.equals(selected);
            boolean connected = current && vpn.isPersonalLoginBrowserReady(browser.packageName());
            String status = current ? browser.name() + (connected ? " 已通过双跳连接。" : " 的分流设置已保存，请先连接线路。")
                    : selected == null ? "当前默认浏览器是 " + browser.name() + "。"
                    : "当前默认浏览器是 " + browser.name() + "，分流仍选的是 " + selected.name() + "。";
            builder.setMessage(status
                            + "\n\n开启后，该浏览器的所有标签页与 " + activeTarget.label
                            + " 一起走所选双跳。登录成功后可在这里关闭浏览器分流。");
            if (connected && profile.personalTargetStatus(activeTarget) == ProfileGate.TargetStatus.VERIFIED)
                builder.setPositiveButton("打开 " + activeTarget.label + " 登录",
                        (d, which) -> startFirstLogin(browser.packageName()));
            else if (current && !connected) builder.setPositiveButton("连接并检测", (d, which) -> start(Operation.CHECK));
            else if (!current) builder.setPositiveButton(selected == null ? "启用并连接" : "切换并连接", (d, which) ->
                    withPersonalVpn(() -> perform(Operation.LOGIN_BROWSER, browser.packageName(), null)));
        }
        if (PersonalLoginBrowser.selectedPackage(this) != null)
            builder.setNeutralButton("关闭浏览器分流", (d, which) ->
                    perform(Operation.LOGIN_BROWSER, null, null));
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    private GoogleLoginState googleLoginState(boolean enabled) {
        if (enabled) return vpn.isPersonalGoogleLoginReady() ? GoogleLoginState.READY : GoogleLoginState.PENDING;
        return vpn.hasPersonalGoogleLoginService() ? GoogleLoginState.OFF : GoogleLoginState.UNAVAILABLE;
    }

    private void showGoogleLogin() {
        PersonalTargetApp activeTarget = PersonalTargetApp.selected(this);
        var state = googleLoginState(vpn.isPersonalGoogleLoginEnabled());
        var builder = new AlertDialog.Builder(this).setTitle("Google 登录分流");
        if (state == GoogleLoginState.UNAVAILABLE) {
            builder.setMessage("当前个人区没有可加入双跳的 Google Play 服务。请检查该服务是否已安装并启用。")
                    .setPositiveButton("知道了", null);
        } else if (state.enabled()) {
            boolean storeIncluded = PersonalGoogleLogin.selectedStoreUid(this) >= 0;
            String readyMessage = storeIncluded
                    ? "Google Play 服务与 Google Play 商店（用于登录与 Play Integrity 校验）已接入当前双跳。登录完成后，可以在这里关闭分流。"
                    : "Google Play 服务已接入当前双跳（未检测到可分流的 Google Play 商店）。登录完成后，可以在这里关闭分流。";
            builder.setMessage(state == GoogleLoginState.READY
                            ? readyMessage
                            : "已请求加入 Google Play 服务与 Google Play 商店，正在等待线路核验。可以在这里关闭分流。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("关闭分流", (d, which) -> perform(Operation.GOOGLE_LOGIN_OFF));
        } else {
            String geminiHint = activeTarget == PersonalTargetApp.GEMINI
                    ? "Gemini 运行时已自动包含 Google Play 服务；开启本开关还会额外接入 Google Play 商店（用于 Play Integrity 校验）。"
                    : "开启后，个人区的 Google Play 服务与 Google Play 商店（用于登录与 Play Integrity 校验）会走当前双跳。手机上其他应用通过这两项发出的流量也可能走这条线路。";
            builder.setMessage(geminiHint
                            + "\n\n登录完成后可手动关闭。手动断开线路或应用进程重启后，此开关会关闭。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("开启并连接", (d, which) ->
                            withPersonalVpn(() -> perform(Operation.GOOGLE_LOGIN_ON)));
        }
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    private void start(Operation action) {
        if (!foreground || waitingForVpn()) return;
        if (action == Operation.STOP) {
            perform(action);
            return;
        }
        if (running != null) return;
        if (action == Operation.OPEN) {
            if (vpn.isVerifiedRouteReady()) perform(action);
            else vpnMessage("线路需要重新检测，请先连接并检测。");
        } else if (route != null) {
            withPersonalVpn(() -> perform(action));
        }
    }

    private void startFirstLogin(String browserPackage) {
        if (!foreground || running != null || waitingForVpn()) return;
        if (firstLoginReady(browserPackage)) perform(Operation.FIRST_LOGIN, browserPackage, null);
        else vpnMessage("登录浏览器或线路已变化，请重新检查「首次登录浏览器」。");
    }

    private boolean firstLoginReady(String browserPackage) {
        var browser = PersonalLoginBrowser.defaultBrowser(this);
        return browser != null && browser.packageName().equals(browserPackage)
                && vpn.isPersonalLoginBrowserReady(browserPackage);
    }

    private void perform(Operation action) {
        perform(action, null, null);
    }

    private void perform(Operation action, String browserPackage, PersonalTargetApp switchTo) {
        if (!foreground || running != null || isFinishing() || isDestroyed()) return;
        int at = epoch;
        long generation = ++operationGeneration;
        PersonalTargetApp targetForOp = switchTo != null ? switchTo : PersonalTargetApp.selected(this);
        running = action;
        message = null;
        render();
        worker.execute(() -> {
            String error = null;
            try {
                if (action == Operation.STOP) vpn.stopPersonalRoute();
                else if (action == Operation.GOOGLE_LOGIN_OFF) vpn.applyPersonalGoogleLogin(false);
                else if (action == Operation.SWITCH_TARGET) vpn.applyPersonalTargetApp(targetForOp);
                else if (!foreground || epoch != at) throw new VpnController.Failure("请返回本页再次确认连接。");
                else if (action == Operation.CHECK) vpn.confirmRouteAfterReview();
                else if (action == Operation.CONNECT_AND_OPEN) vpn.confirmRouteAndAuthorizeLaunch();
                else if (action == Operation.LOGIN_BROWSER) vpn.applyPersonalLoginBrowser(browserPackage);
                else if (action == Operation.GOOGLE_LOGIN_ON) vpn.applyPersonalGoogleLogin(true);
                else {
                    if (action == Operation.FIRST_LOGIN && !firstLoginReady(browserPackage))
                        throw new VpnController.Failure("登录浏览器或线路已变化，请重新检查「首次登录浏览器」。");
                    vpn.probe(true);
                }
            } catch (VpnController.Failure | RuntimeException e) {
                error = PersonalEnvironmentEditorActivity.problem(e);
            }
            String result = error;
            runOnUiThread(() -> {
                if (generation != operationGeneration || isFinishing() || isDestroyed()) return;
                running = null;
                if (result != null) {
                    message = result;
                } else if (action == Operation.SWITCH_TARGET) {
                    message = vpn.isVerifiedRouteReady()
                            ? "已切换至 " + targetForOp.label + "，当前仅放行该目标。"
                            : "已切换目标为 " + targetForOp.label + "。";
                } else if (action == Operation.LOGIN_BROWSER) {
                    message = browserPackage == null ? "浏览器分流已关闭。"
                            : "浏览器分流已连接。请在「首次登录浏览器」内打开 " + targetForOp.label + " 登录。";
                } else if (action == Operation.GOOGLE_LOGIN_ON) {
                    message = vpn.isPersonalGoogleLoginReady()
                            ? (PersonalGoogleLogin.selectedStoreUid(this) >= 0
                                    ? "Google Play 服务与 Google Play 商店已接入双跳。"
                                    : "Google Play 服务已接入双跳（未检测到可分流的 Google Play 商店）。")
                            : "已请求 Google 登录分流，等待线路核验。";
                } else if (action == Operation.GOOGLE_LOGIN_OFF) {
                    message = "Google 登录分流已关闭。";
                } else if (result == null && (action == Operation.OPEN || action == Operation.FIRST_LOGIN
                        || action == Operation.CONNECT_AND_OPEN)) {
                    if (foreground && at == epoch && hasWindowFocus()) {
                        try {
                            if (action == Operation.FIRST_LOGIN && !firstLoginReady(browserPackage))
                                message = "登录浏览器或线路已变化，请重新检查「首次登录浏览器」。";
                            else profile.launchPersonalTarget(this, targetForOp);
                        } catch (RuntimeException e) {
                            message = e.getMessage();
                        }
                    } else if (action == Operation.CONNECT_AND_OPEN) {
                        message = "已连接 · 出口已核，可随时打开 " + targetForOp.label + "。";
                    }
                }
                render();
            });
        });
    }

    @Override protected void vpnMessage(String value) { message = value; render(); }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == EDIT_ROUTE && result == RESULT_OK && data != null) {
            message = data.getStringExtra(PersonalEnvironmentEditorActivity.RESULT_DETAIL);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATIONS) render();
    }

    private enum Operation {
        CHECK, OPEN, CONNECT_AND_OPEN, FIRST_LOGIN, LOGIN_BROWSER, GOOGLE_LOGIN_ON, GOOGLE_LOGIN_OFF, SWITCH_TARGET, STOP
    }

    private void openPlay(String packageName) {
        if (!foreground || running != null) return;
        Intent listing = new Intent(Intent.ACTION_VIEW,
                Uri.parse("market://details?id=" + packageName)).setPackage(PLAY);
        if (!PersonalScopeDialogs.openScopedSystemActivity(this, listing)) {
            vpnMessage(getString(R.string.personal_route_play_unavailable));
        }
    }
}

package org.fingerprintphone.mvp;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.UserHandle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.net.InetAddress;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Streamlined personal double-hop home screen supporting single-active ChatGPT / Gemini switching. */
public final class PersonalRouteActivity extends PersonalVpnPage {
    private static final String PLAY = PersonalGoogleLogin.STORE_PACKAGE;
    private static final int EDIT_ROUTE = 71;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService serviceWorker = Executors.newSingleThreadExecutor();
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
    private volatile boolean foreground;
    private volatile int epoch;
    private boolean loaded;
    private RouteSummary route;
    private String message;
    private Operation running;
    private Future<?> pendingServiceCheck;
    private long operationGeneration;
    private List<ChatGptServiceProbe.Result> serviceResults = List.of();
    private Screen last;

    private record RouteSummary(String subscription, String entry, String exit, String server, String expected) {}
    private record Screen(PersonalTargetApp activeTarget, RouteSummary route, boolean loaded, boolean enabled,
                          boolean verified, boolean fenced, boolean consent, ProfileGate.TargetStatus target,
                          Operation operation, String message, String failure, PersonalNetworkEvidence evidence,
                          List<ChatGptServiceProbe.Result> services, String browserLabel,
                          GoogleLoginState googleLogin) {}

    private enum GoogleLoginState {
        OFF("未启用"), UNAVAILABLE("服务不可用"), PENDING("待核验"), READY("已接入双跳");

        final String label;

        GoogleLoginState(String label) { this.label = label; }

        boolean enabled() { return this == PENDING || this == READY; }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        profile = new ProfileGate(this);
        vpn = ((FingerprintApplication) getApplication()).vpnController();
        if (!PersonalRouteAccess.isAvailable(this)) {
            Toast.makeText(this, "请在已解锁的手机个人区打开斗之气三段。", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (isFinishing()) return;
        foreground = true;
        loadRoute();
        main.removeCallbacks(refresh);
        refresh.run();
    }

    @Override protected void onPause() {
        foreground = false;
        epoch++;
        cancelServiceCheck();
        main.removeCallbacks(refresh);
        super.onPause();
    }

    @Override protected void onDestroy() {
        serviceWorker.shutdownNow();
        worker.shutdown();
        super.onDestroy();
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
        if (!foreground || isFinishing() || isDestroyed()) return;
        PersonalTargetApp activeTarget = PersonalTargetApp.selected(this);
        boolean enabled = PersonalRouteAccess.isEnabled(this);
        boolean verified = loaded && route != null && enabled && vpn.isVerifiedRouteReady();
        boolean fenced = enabled && !verified && vpn.isPersonalTrafficFenced();
        if (!verified) serviceResults = List.of();
        var target = profile.personalTargetStatus(activeTarget);
        var evidence = loaded && route != null && enabled ? vpn.personalNetworkEvidence() : null;
        String failure = enabled && running == null && !verified ? vpn.runtimeFailure() : null;
        String browserLabel = route == null ? null : loginBrowserLabel(verified);
        boolean googleLoginEnabled = vpn.isPersonalGoogleLoginEnabled();
        GoogleLoginState googleLogin = route != null || googleLoginEnabled
                ? googleLoginState(googleLoginEnabled) : null;
        Screen next = new Screen(activeTarget, route, loaded, enabled, verified, fenced, waitingForVpn(),
                target, running, message, failure, evidence, serviceResults, browserLabel, googleLogin);
        if (next.equals(last)) return;
        last = next;

        UiTheme.DockScaffold scaffold = UiTheme.scaffoldWithHeader(this, null, null, false);
        LinearLayout brandBar = UiTheme.addBrandBar(this, scaffold.header,
                getString(R.string.app_name), "个人双跳 · ChatGPT / Gemini");
        Button updateLink = UiTheme.linkButton(this, getText(R.string.update_entry),
                () -> startActivity(new Intent(this, UpdateActivity.class)));
        brandBar.addView(updateLink, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)));
        LinearLayout content = scaffold.content;
        PersonalNetworkNav.add(this, content, 0);

        boolean idle = running == null && !waitingForVpn();
        LinearLayout environment = card(content);
        LinearLayout envHead = new LinearLayout(this);
        envHead.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ehLp = new LinearLayout.LayoutParams(-1, -2);
        ehLp.bottomMargin = dp(10);
        environment.addView(envHead, ehLp);
        android.widget.TextView envTitle = UiTheme.cardHeading(this, activeTarget.label + " · 个人区", 16.5f, INK);
        envTitle.setAccessibilityHeading(true);
        envHead.addView(envTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        envHead.addView(UiTheme.pill(this,
                verified ? "出口已核" : fenced ? "已暂停联网" : route == null ? "待配置" : "未连接",
                verified ? UiTheme.Tone.OK : fenced ? UiTheme.Tone.WARN : UiTheme.Tone.NEUTRAL));

        // Single-active app selector: ChatGPT | Gemini
        Button[] targetButtons = new Button[2];
        int selectedIndex = activeTarget == PersonalTargetApp.GEMINI ? 1 : 0;
        LinearLayout targetBar = UiTheme.createSegmentedBar(this, environment,
                new String[]{PersonalTargetApp.CHATGPT.label, PersonalTargetApp.GEMINI.label},
                selectedIndex, targetButtons, index -> {
                    PersonalTargetApp chosen = index == 1 ? PersonalTargetApp.GEMINI : PersonalTargetApp.CHATGPT;
                    if (chosen != PersonalTargetApp.selected(this) && idle) {
                        cancelServiceCheck();
                        switchTarget(chosen);
                    }
                });
        LinearLayout.LayoutParams tbLp = (LinearLayout.LayoutParams) targetBar.getLayoutParams();
        tbLp.topMargin = 0;
        tbLp.bottomMargin = dp(10);
        targetBar.setLayoutParams(tbLp);
        for (Button btn : targetButtons) btn.setEnabled(idle);

        String status = running == Operation.STOP ? "正在断开…"
                : running == Operation.SWITCH_TARGET ? "正在切换至 " + activeTarget.label + " 并核验线路…"
                : running == Operation.LOGIN_BROWSER ? "正在应用登录浏览器分流…"
                : running == Operation.GOOGLE_LOGIN_ON ? "正在开启 Google 登录分流…"
                : running == Operation.GOOGLE_LOGIN_OFF ? "正在关闭 Google 登录分流…"
                : running == Operation.CHECK || running == Operation.OPEN || running == Operation.FIRST_LOGIN
                ? "正在检测完整线路…"
                : !loaded ? "正在读取配置…" : route == null ? "尚未配置网络"
                : verified ? "已连接 · 出口已核验（仅放行 " + activeTarget.label + "）"
                : fenced ? "线路未通过 · " + activeTarget.label + " 已暂停联网" : "已保存 · 未连接";
        UiTheme.banner(this, environment, status, verified ? UiTheme.Tone.OK : fenced ? UiTheme.Tone.WARN : UiTheme.Tone.INFO);
        if (route != null) {
            row(environment, "入口订阅", route.subscription(), true);
            row(environment, "入口节点", route.entry(), true);
            UiTheme.tabular(row(environment, "固定出口", route.exit() + " · " + route.server(), false));
            listAction(environment, "首次登录浏览器 · " + next.browserLabel(), this::showLoginBrowser)
                    .setEnabled(idle && loaded);
        }
        if (next.googleLogin() != null) {
            boolean canClose = next.googleLogin().enabled() && running == Operation.CHECK_SERVICES;
            listAction(environment, "Google 登录分流 · " + next.googleLogin().label, this::showGoogleLogin)
                    .setEnabled((idle || canClose) && (loaded || next.googleLogin().enabled()));
        }
        action(environment, getText(R.string.personal_environment_edit), route == null, () -> {
            message = null;
            startActivityForResult(new Intent(this, PersonalEnvironmentEditorActivity.class), EDIT_ROUTE);
        }).setEnabled(idle && loaded);
        if (route != null && verified && target == ProfileGate.TargetStatus.VERIFIED) {
            action(environment, "打开 " + activeTarget.label, true, () -> start(Operation.OPEN)).setEnabled(idle);
        }
        if (route != null && !verified) {
            action(environment, "连接并检测", true, () -> start(Operation.CHECK)).setEnabled(idle);
        }
        if (target != ProfileGate.TargetStatus.VERIFIED) {
            text(environment, ProfileGate.describeStatus(activeTarget, target), 13, MUTED);
            if (target.canRepairInPlay()) {
                String installPackage = target == ProfileGate.TargetStatus.HOST_MISSING
                        && activeTarget.hostPackage != null
                        ? activeTarget.hostPackage : activeTarget.primaryPackage;
                String installLabel = target == ProfileGate.TargetStatus.HOST_MISSING
                        ? "在 Google Play 查看 Google 应用"
                        : "在 Google Play 查看 " + activeTarget.label;
                externalAction(environment, installLabel, () -> openPlay(installPackage));
            }
            if (target == ProfileGate.TargetStatus.DISABLED || target == ProfileGate.TargetStatus.PAUSED) {
                externalAction(environment, activeTarget.label + " 应用设置", () -> openSystemSettings(new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", activeTarget.primaryPackage, null))));
            }
        }
        UiTheme.trimLastBottomMargin(environment);

        LinearLayout exitCard = card(content);
        UiTheme.sectionTitle(this, exitCard, "出口 IP");
        android.widget.TextView observedView = row(exitCard, "实际出口 IP",
                evidence == null ? "尚未测得" : ip(evidence.observedEgress()), route != null);
        if (evidence != null && evidence.observedEgress() != null) UiTheme.mono(observedView);
        if (route != null) {
            android.widget.TextView expectedView = row(exitCard, "预期出口 IP", route.expected(), false);
            if (!"尚未测得".equals(route.expected())) UiTheme.mono(expectedView);
        }
        if (evidence != null && evidence.expectedMatch() != null) {
            android.widget.TextView matchView = text(exitCard,
                    evidence.expectedMatch() ? "与预期出口一致" : "与预期出口不一致", 13.5f,
                    evidence.expectedMatch() ? UiTheme.APPLE_GREEN : WARNING);
            matchView.setTypeface(UiTheme.TYPE_SEMIBOLD);
        }
        UiTheme.trimLastBottomMargin(exitCard);

        LinearLayout report = card(content);
        UiTheme.sectionTitle(this, report, "连接检测");
        listAction(report, "验证码提交诊断", this::showLoginTrafficDiagnostic);
        if (running == Operation.CHECK || running == Operation.OPEN || running == Operation.FIRST_LOGIN
                || running == Operation.SWITCH_TARGET) {
            text(report, "正在通过所选入口和固定出口发起 HTTPS 请求…", 13.5f, MUTED);
        } else if (evidence == null) {
            text(report, "暂无当前线路的检测结果", 13.5f, MUTED);
        } else {
            UiTheme.tabular(text(report, "最近检测 · "
                    + DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(evidence.checkedAtMillis())),
                    12.5f, MUTED));
            row(report, "个人区 VPN", check(evidence.vpn()), true);
            row(report, "探针域名解析", timed(evidence.dns(), evidence.dnsMillis()), true);
            String http = evidence.httpStatus() > 0 ? " · HTTP " + evidence.httpStatus() : "";
            row(report, "双跳 HTTPS", timed(evidence.https(), evidence.httpsMillis()) + http,
                    evidence.primaryIssue() != null || evidence.fallbackAttempted());
            if (evidence.primaryIssue() != null)
                row(report, "首选探针", evidence.primaryIssue().label(), evidence.fallbackAttempted());
            if (evidence.fallbackAttempted()) row(report, "备用探针", evidence.fallbackIssue() != null
                    ? evidence.fallbackIssue().label() : check(evidence.https()), false);
            if (evidence.failureStage() != null)
                UiTheme.banner(this, report, stage(evidence), UiTheme.Tone.WARN);
        }
        if (failure != null) {
            UiTheme.banner(this, report, failure, UiTheme.Tone.WARN);
        } else if (message != null) UiTheme.banner(this, report, message, UiTheme.Tone.INFO);
        if (running == Operation.CHECK_SERVICES)
            text(report, "正在通过个人区 VPN 检测 " + activeTarget.label + " 服务…", 13.5f, MUTED);
        for (var service : next.services()) {
            String statusLabel = service.issue() == null ? "收到 HTTP " + service.status() : service.issue().label();
            row(report, service.host(), statusLabel + " · " + service.elapsedMillis() + " ms", true);
        }
        if (verified)
            listAction(report, "检测 " + activeTarget.label + " 服务", () -> start(Operation.CHECK_SERVICES)).setEnabled(idle);
        if (verified) listAction(report, "重新检测", () -> start(Operation.CHECK)).setEnabled(idle);
        if (verified || fenced || running == Operation.CHECK_SERVICES)
            listAction(report, "断开线路", () -> start(Operation.STOP)).setEnabled(idle || running == Operation.CHECK_SERVICES);
        listAction(report, "分流范围与 VPN 设置", this::showScope).setEnabled(idle);
        UiTheme.trimLastBottomMargin(report);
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

    private android.widget.TextView row(LinearLayout card, String label, String value, boolean divider) {
        return UiTheme.kvRow(this, card, label, value, divider);
    }

    private static String ip(InetAddress value) { return value == null ? "尚未测得" : value.getHostAddress(); }

    private static String check(PersonalNetworkEvidence.Check check) {
        return switch (check) {
            case PASSED -> "通过";
            case FAILED -> "失败";
            case NOT_TESTED -> "未测";
            case NOT_REQUIRED -> "无需检测";
        };
    }

    private static String timed(PersonalNetworkEvidence.Check check, long ms) {
        return check(check) + (ms >= 0 ? " · " + ms + " ms" : "");
    }

    private static String stage(PersonalNetworkEvidence evidence) {
        return switch (evidence.failureStage()) {
            case PRECHECK -> "尚未开始线路检测。";
            case VPN -> "无法建立或确认本应用的 VPN。";
            case DNS -> "当前 VPN 未能解析探针域名。";
            case HTTPS -> "完整线路的 HTTPS 检测未通过。单凭此结果无法定位哪一跳中断。";
            case EXIT -> Boolean.FALSE.equals(evidence.expectedMatch())
                    ? "观测出口与配置不符，线路未放行。" : "未取得有效的公网出口 IP。";
            case TRAFFIC -> "未确认 VPN 的双向探针流量。";
            case NETWORK_CHANGED -> "检测期间网络发生变化，请重新连接。";
            case REVIEW, RELEASE -> "尚未完成线路放行，请重新检测。";
        };
    }

    private void showScope() {
        PersonalTargetApp activeTarget = PersonalTargetApp.selected(this);
        String traffic = activeTarget == PersonalTargetApp.GEMINI
                ? "当前仅放行 Gemini（含必需宿主 Google 应用与 Google Play 服务）以及斗之气三段走所选双跳，不会放行 ChatGPT。"
                : "当前仅放行官方 ChatGPT 与斗之气三段走所选双跳，不会放行 Gemini。";
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("分流范围与 VPN 设置")
                .setMessage(traffic + "\n\n"
                        + getString(R.string.personal_route_scope_disconnect) + "\n\n"
                        + getString(R.string.personal_route_scope_lockdown))
                .setPositiveButton("Android VPN 设置", (d, which) -> openSystemSettings(new Intent(Settings.ACTION_VPN_SETTINGS)))
                .setNegativeButton("关闭", null).create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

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
                            openSystemSettings(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)));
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
                    .setPositiveButton("关闭分流", (d, which) -> {
                        cancelServiceCheck();
                        perform(Operation.GOOGLE_LOGIN_OFF);
                    });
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

    private void showLoginTrafficDiagnostic() {
        PersonalTargetApp activeTarget = PersonalTargetApp.selected(this);
        var snapshot = PersonalLoginTrafficCapture.snapshot();
        var builder = new AlertDialog.Builder(this).setTitle("验证码提交诊断").setNegativeButton("关闭", null);
        boolean recording = snapshot != null && snapshot.running();
        boolean canStart = running == null && !waitingForVpn() && vpn.isVerifiedRouteReady();
        if (recording) {
            String state = snapshot.cuePlayed()
                    ? "提示音已发出，正在记录之后的流量。等记录结束后，再打开这里查看。"
                    : "正在倒计时。请切回 " + activeTarget.label + "，听到提示音时提交一次。";
            builder.setMessage(state)
                    .setPositiveButton(snapshot.cuePlayed() ? "提前结束" : "取消记录", (dialog, which) -> {
                        PersonalLoginTrafficCapture.finish();
                        showLoginTrafficDiagnostic();
                    });
        } else if (snapshot != null) {
            String report = loginTrafficReport(snapshot);
            builder.setMessage(report).setNeutralButton("复制结果", (dialog, which) -> copyLoginTrafficReport(report));
            if (canStart) builder.setPositiveButton("再次倒计时", (dialog, which) -> beginLoginTrafficDiagnostic());
        } else {
            long switchSeconds = PersonalLoginTrafficCapture.CUE_MILLIS / 1000
                    - PersonalLoginTrafficCapture.BEFORE_SECONDS;
            String instructions = "先让 " + activeTarget.label + " 停在待提交页面，再从最近任务切回这里。请打开媒体音量。\n\n"
                    + "点「开始倒计时」后，在 " + switchSeconds + " 秒内切回 " + activeTarget.label + "。听到提示音时提交一次，"
                    + "等待 " + PersonalLoginTrafficCapture.AFTER_SECONDS + " 秒，再回这里查看结果。";
            builder.setMessage(canStart ? instructions : "请先连接并核验个人区双跳。\n\n" + instructions);
            if (canStart) builder.setPositiveButton("开始倒计时", (dialog, which) -> beginLoginTrafficDiagnostic());
        }
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    private void beginLoginTrafficDiagnostic() {
        if (running != null || waitingForVpn() || !vpn.isVerifiedRouteReady()) {
            Toast.makeText(this, "请先连接并核验个人区双跳。", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            if (!SubmitDiagnosticCue.isAudible(this)) {
                Toast.makeText(this, "请打开媒体音量，再开始倒计时。", Toast.LENGTH_LONG).show();
                return;
            }
            var scope = WorkNetworkApps.personalScope(this, profile);
            if (vpn.isVerifiedRouteReady() && PersonalLoginTrafficCapture.start(
                    scope.targetUid(), scope.hostUid(), scope.targetApp().label,
                    scope.googleUid(), scope.browser() == null ? -1 : scope.browser().uid(),
                    scope.storeUid(), Process.myUid(),
                    SubmitDiagnosticCue::play, vpn::diagnosticLifecycleSnapshot)) {
                Toast.makeText(this, "倒计时已开始。切回 " + scope.targetApp().label + "，听到提示音再提交。",
                        Toast.LENGTH_LONG).show();
                return;
            }
        } catch (RuntimeException unavailable) {
            // The package allowlist may change between showing and confirming the dialog.
        }
        Toast.makeText(this, "无法开始记录。请检查线路状态或查看正在进行的记录。", Toast.LENGTH_LONG).show();
    }

    private static String loginTrafficReport(PersonalLoginTrafficCapture.Snapshot snapshot) {
        if (!snapshot.cuePlayed()) {
            return "本次没有有效提示音，无法生成逐秒结果。若没有取消记录，请检查媒体音量后重试。";
        }
        String targetName = snapshot.targetLabel() == null || snapshot.targetLabel().isBlank()
                ? "ChatGPT" : snapshot.targetLabel();
        boolean complete = !snapshot.timeline().isEmpty()
                && snapshot.timeline().stream().allMatch(PersonalLoginTrafficCapture.Second::covered);
        StringBuilder result = new StringBuilder(complete ? "记录窗口完整" : "记录窗口不完整");
        result.append("\n个人区 VPN · ")
                .append(snapshot.observedTunnel() ? "观测到数据包" : "未观测到数据包");
        appendTrafficCounts(result, targetName, snapshot.chatGpt(), snapshot.chatGptReplyFlows());
        if (snapshot.googleIncluded()) {
            appendTrafficCounts(result, "Google Play 服务", snapshot.google(), snapshot.googleReplyFlows());
        } else {
            result.append("\n\nGoogle Play 服务未纳入本次观察");
        }
        if (snapshot.storeIncluded()) {
            appendTrafficCounts(result, "Google Play 商店", snapshot.store(), snapshot.storeReplyFlows());
        } else {
            result.append("\n\nGoogle Play 商店未纳入本次观察");
        }
        if (snapshot.browserIncluded()) {
            appendTrafficCounts(result, "登录浏览器", snapshot.browser(), snapshot.browserReplyFlows());
        } else {
            result.append("\n\n登录浏览器未纳入本次观察");
        }
        result.append("\n\n非 443、DNS 与中继计数");
        var meta = snapshot.tunnelMeta();
        result.append("\nDNS(53) 查询 ").append(meta.dnsQueries())
                .append(" · 回复 ").append(meta.dnsReplies())
                .append(" · 未转发 ").append(meta.dnsBlocked())
                .append("\nDoT(853) 包数 ").append(meta.dot853Packets())
                .append(" · HTTP(80) ").append(meta.http80TcpPackets())
                .append(" · 其他端口 TCP ").append(meta.otherPortTcpPackets())
                .append(" / UDP ").append(meta.otherPortUdpPackets())
                .append(" · 非443未转发 ").append(meta.otherPortBlocked())
                .append("\n管理器443包 ").append(meta.manager443Packets())
                .append(" · 其他UID 443包 ").append(meta.otherUid443Packets())
                .append(" · 未归属包 ").append(snapshot.unattributedPackets())
                .append("\nIPv6 快拒 ").append(meta.ipv6FastRejects())
                .append(" · Fake-IPv6包 ").append(meta.fakeIpv6TcpPackets())
                .append(" · 非Fake-IPv6包 ").append(meta.otherIpv6TcpPackets())
                .append("\n中继 EAGAIN 重试 ").append(meta.relayWriteRetries())
                .append(" · 写丢弃 ").append(meta.relayWriteDrops());
        var unattr = snapshot.unattributed443();
        if (snapshot.unattributedPackets() > 0 && unattr != null) {
            result.append("\n未归属443 TCP 上行 ").append(unattr.tcpUpBytes())
                    .append(" B / 下行 ").append(unattr.tcpDownBytes())
                    .append(" B · SYN ").append(unattr.tcpSynSent())
                    .append("/").append(unattr.tcpSynAckRecv())
                    .append(" · RST ").append(unattr.tcpRstRecv() + unattr.tcpRstSent())
                    .append(" · FIN ").append(unattr.tcpFinPackets())
                    .append(" · IPv6 ").append(unattr.ipv6TcpPackets())
                    .append(" · UDP443 ").append(unattr.udp443Sent());
        }
        appendLifecycleSummary(result, snapshot.lifecycle());
        appendTrafficTimeline(result, snapshot, targetName);
        result.append("\n\n0 秒以提示音为准。仅记录包头/连接元数据与阶段计数，不含载荷、地址、域名或凭据。");
        return result.toString();
    }

    private static void appendLifecycleSummary(StringBuilder result,
                                               PersonalLoginTrafficCapture.LifecycleSummary lifecycle) {
        if (lifecycle == null || !lifecycle.available()) return;
        result.append("\n\n窗口内线路生命周期")
                .append("\n通道重建 ").append(lifecycle.routeGenerationChanged() ? "是" : "否")
                .append(" · 底层网络切换 ").append(lifecycle.transportEpochChanged() ? "是" : "否")
                .append(" · 默认网络epoch +").append(lifecycle.networkEpochDelta())
                .append("\n续期 ").append(lifecycle.leaseRenewals())
                .append(" · 阻断 ").append(lifecycle.verifyBlocks())
                .append(" · 停转发 ").append(lifecycle.forwardingStops())
                .append(" · TUN重挂 ").append(lifecycle.tunAttaches())
                .append(" · 底层回调 ").append(lifecycle.underlayCallbacks())
                .append(" · 应用变更 ").append(lifecycle.packageChanges());
        if (!lifecycle.recentStages().isEmpty()) {
            result.append("\n阶段记录");
            for (String stage : lifecycle.recentStages()) {
                result.append("\n  ").append(stage);
            }
        }
    }

    private void copyLoginTrafficReport(String report) {
        var clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) {
            Toast.makeText(this, "剪贴板暂不可用。", Toast.LENGTH_SHORT).show();
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("验证码提交诊断", report));
        Toast.makeText(this, "已复制诊断计数。", Toast.LENGTH_SHORT).show();
    }

    private static void appendTrafficCounts(StringBuilder result, String app, PersonalLoginTrafficCapture.Counts counts,
                                            int replyFlows) {
        result.append("\n\n").append(app).append("\nTCP 数据上行 ").append(counts.tcpUpBytes())
                .append(" B · 下行 ").append(counts.tcpDownBytes()).append(" B")
                .append("\n提示音后，同一 TCP 连接先发后收 ").append(replyFlows).append(" 条")
                .append("\nUDP 443 尝试 ").append(counts.udp443Sent())
                .append(" · 未转发 ").append(counts.blockedPackets())
                .append("\n握手 SYN ").append(counts.tcpSynSent())
                .append(" / SYN-ACK ").append(counts.tcpSynAckRecv())
                .append(" · RST 收").append(counts.tcpRstRecv())
                .append("/发").append(counts.tcpRstSent())
                .append(" · FIN ").append(counts.tcpFinPackets())
                .append(" · IPv6包 ").append(counts.ipv6TcpPackets())
                .append("\n提示音后 新建SYN ").append(counts.postCueSynSent())
                .append(" / SYN-ACK ").append(counts.postCueSynAckRecv())
                .append(" · RST ").append(counts.postCueRst())
                .append(" · FIN ").append(counts.postCueFin());
    }

    private static void appendTrafficTimeline(StringBuilder result, PersonalLoginTrafficCapture.Snapshot snapshot,
                                              String targetName) {
        result.append("\n\n逐秒 TCP 上行/下行（字节）\n").append(targetName);
        if (snapshot.googleIncluded()) result.append(" · Google Play 服务");
        if (snapshot.storeIncluded()) result.append(" · Google Play 商店");
        if (snapshot.browserIncluded()) result.append(" · 登录浏览器");
        for (var second : snapshot.timeline()) {
            int from = second.relativeSecond();
            result.append('\n').append(relativeSecondLabel(from)).append('～').append(relativeSecondLabel(from + 1)).append(" 秒  ");
            if (!second.covered()) {
                result.append("未完整记录");
                continue;
            }
            appendSecondBytes(result, second.chatGpt());
            if (snapshot.googleIncluded()) appendSecondBytes(result.append(" · "), second.google());
            if (snapshot.storeIncluded()) appendSecondBytes(result.append(" · "), second.store());
            if (snapshot.browserIncluded()) appendSecondBytes(result.append(" · "), second.browser());
        }
    }

    private static String relativeSecondLabel(int second) {
        return second > 0 ? "+" + second : Integer.toString(second);
    }

    private static void appendSecondBytes(StringBuilder result, PersonalLoginTrafficCapture.Counts counts) {
        result.append(counts.tcpUpBytes()).append('/').append(counts.tcpDownBytes());
    }

    private void start(Operation action) {
        if (!foreground || waitingForVpn()) return;
        if (action == Operation.STOP) {
            cancelServiceCheck();
            perform(action);
            return;
        }
        if (running != null) return;
        if (action == Operation.OPEN || action == Operation.CHECK_SERVICES) {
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

    private void cancelServiceCheck() {
        if (running != Operation.CHECK_SERVICES) return;
        operationGeneration++;
        if (pendingServiceCheck != null) pendingServiceCheck.cancel(true);
        pendingServiceCheck = null;
        running = null;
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
        serviceResults = List.of();
        render();
        Runnable work = () -> {
            String error = null;
            List<ChatGptServiceProbe.Result> services = List.of();
            try {
                if (action == Operation.STOP) vpn.stopPersonalRoute();
                else if (action == Operation.GOOGLE_LOGIN_OFF) vpn.applyPersonalGoogleLogin(false);
                else if (action == Operation.SWITCH_TARGET) vpn.applyPersonalTargetApp(targetForOp);
                else if (!foreground || epoch != at) throw new VpnController.Failure("请返回本页再次确认连接。");
                else if (action == Operation.CHECK) vpn.confirmRouteAfterReview();
                else if (action == Operation.CHECK_SERVICES) services = vpn.checkTargetServices(targetForOp);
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
            var completedServices = services;
            runOnUiThread(() -> {
                if (generation != operationGeneration || isFinishing() || isDestroyed()) return;
                running = null;
                if (action == Operation.CHECK_SERVICES) pendingServiceCheck = null;
                if (result != null && (action == Operation.LOGIN_BROWSER || action == Operation.CHECK_SERVICES
                        || action == Operation.FIRST_LOGIN || action == Operation.GOOGLE_LOGIN_ON
                        || action == Operation.GOOGLE_LOGIN_OFF || action == Operation.SWITCH_TARGET
                        || vpn.personalNetworkEvidence() == null))
                    message = result;
                else if (action == Operation.CHECK_SERVICES && foreground && at == epoch)
                    serviceResults = completedServices;
                else if (action == Operation.SWITCH_TARGET)
                    message = vpn.isVerifiedRouteReady()
                            ? "已切换至 " + targetForOp.label + "，当前仅放行该目标。"
                            : "已切换目标为 " + targetForOp.label + "。";
                else if (action == Operation.LOGIN_BROWSER) message = browserPackage == null ? "浏览器分流已关闭。"
                        : "浏览器分流已连接。请在「首次登录浏览器」内打开 " + targetForOp.label + " 登录。";
                else if (action == Operation.GOOGLE_LOGIN_ON)
                    message = vpn.isPersonalGoogleLoginReady()
                            ? (PersonalGoogleLogin.selectedStoreUid(this) >= 0
                                    ? "Google Play 服务与 Google Play 商店已接入双跳。"
                                    : "Google Play 服务已接入双跳（未检测到可分流的 Google Play 商店）。")
                            : "已请求 Google 登录分流，等待线路核验。";
                else if (action == Operation.GOOGLE_LOGIN_OFF) message = "Google 登录分流已关闭。";
                else if (result == null && (action == Operation.OPEN || action == Operation.FIRST_LOGIN)
                        && foreground && at == epoch && hasWindowFocus()) {
                    try {
                        if (action == Operation.FIRST_LOGIN && !firstLoginReady(browserPackage))
                            message = "登录浏览器或线路已变化，请重新检查「首次登录浏览器」。";
                        else profile.launchPersonalTarget(this, targetForOp);
                    } catch (RuntimeException e) {
                        message = e.getMessage();
                    }
                }
                render();
            });
        };
        if (action == Operation.CHECK_SERVICES) pendingServiceCheck = serviceWorker.submit(work);
        else worker.execute(work);
    }

    @Override protected void vpnMessage(String value) { message = value; render(); }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == EDIT_ROUTE && result == RESULT_OK && data != null) {
            message = data.getStringExtra(PersonalEnvironmentEditorActivity.RESULT_DETAIL);
        }
    }

    private enum Operation {
        CHECK, OPEN, FIRST_LOGIN, CHECK_SERVICES, LOGIN_BROWSER, GOOGLE_LOGIN_ON, GOOGLE_LOGIN_OFF, SWITCH_TARGET, STOP
    }

    private void openPlay(String packageName) {
        if (!foreground || running != null) return;
        Intent listing = new Intent(Intent.ACTION_VIEW,
                Uri.parse("market://details?id=" + packageName)).setPackage(PLAY);
        if (!openScopedSystemActivity(listing)) {
            vpnMessage(getString(R.string.personal_route_play_unavailable));
        }
    }

    private void openSystemSettings(Intent request) {
        if (foreground && !openScopedSystemActivity(request)) {
            vpnMessage(getString(R.string.personal_route_action_unavailable));
        }
    }

    private boolean openScopedSystemActivity(Intent request) {
        try {
            ResolveInfo handler = getPackageManager().resolveActivity(request,
                    PackageManager.MATCH_DEFAULT_ONLY | PackageManager.MATCH_SYSTEM_ONLY);
            if (handler == null || handler.activityInfo == null) return false;
            var activity = handler.activityInfo;
            if (!activity.enabled || !activity.exported || activity.applicationInfo == null
                    || "android".equals(activity.packageName)
                    || (request.getPackage() != null && !request.getPackage().equals(activity.packageName))
                    || !Process.myUserHandle().equals(UserHandle.getUserHandleForUid(activity.applicationInfo.uid))) return false;
            startActivity(request.setClassName(activity.packageName, activity.name));
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            return false;
        }
    }
}

package org.fingerprintphone.mvp;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.net.InetAddress;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Tab 3 (检测): Dedicated double-hop egress check, target service probe, and 18s login diagnostic. */
public final class PersonalCheckActivity extends PersonalVpnPage {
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
    private WorkspaceNav.DockHost dockHost;
    private LinearLayout body;
    private volatile boolean foreground;
    private volatile int epoch;
    private boolean loaded;
    private String expectedIp;
    private boolean hasRoute;
    private Operation running;
    private Future<?> pendingServiceCheck;
    private long operationGeneration;
    private String message;
    private List<ChatGptServiceProbe.Result> serviceResults = List.of();
    private Screen last;

    private record Screen(PersonalTargetApp activeTarget, boolean loaded, boolean hasRoute, String expectedIp,
                          boolean enabled, boolean verified, boolean fenced, boolean consent,
                          Operation operation, String message, String failure, PersonalNetworkEvidence evidence,
                          List<ChatGptServiceProbe.Result> services) {}

    private enum Operation { CHECK, CHECK_SERVICES, STOP }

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
        boolean topLevel = WorkspaceNav.isTopLevelWorkspace(this);
        UiTheme.DockScaffold scaffold = topLevel
                ? UiTheme.scaffoldWithDock(this, "连接检测", "实测双跳隧道、出口 IP、目标服务与登录诊断。", false)
                : UiTheme.scaffoldWithHeader(this, "连接检测", "实测双跳隧道、出口 IP、目标服务与登录诊断。", true);
        if (topLevel) {
            dockHost = new WorkspaceNav.DockHost(this, scaffold, WorkspaceNav.TAB_CHECK);
        }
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
        cancelServiceCheck();
        main.removeCallbacks(refresh);
        super.onPause();
    }

    @Override protected void onDestroy() {
        serviceWorker.shutdownNow();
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
        worker.execute(() -> {
            boolean saved = false;
            String expected = null;
            String error = null;
            try {
                var edit = vpn.personalRouteForEdit();
                ClashRoute applied = edit.route();
                if (applied != null) {
                    saved = true;
                    expected = ip(applied.expectedEgress);
                }
            } catch (VpnController.Failure | RuntimeException e) {
                error = PersonalEnvironmentEditorActivity.problem(e);
            }
            boolean routeExists = saved;
            String routeExpected = expected;
            String err = error;
            runOnUiThread(() -> {
                if (!foreground || epoch != observedEpoch || isFinishing() || isDestroyed()) return;
                hasRoute = routeExists;
                expectedIp = routeExpected;
                loaded = true;
                if (err != null) message = err;
                render();
            });
        });
    }

    private void render() {
        if (!foreground || body == null || isFinishing() || isDestroyed()) return;
        PersonalTargetApp activeTarget = PersonalTargetApp.selected(this);
        boolean enabled = PersonalRouteAccess.isEnabled(this);
        boolean verified = loaded && hasRoute && enabled && vpn.isVerifiedRouteReady();
        boolean fenced = enabled && !verified && vpn.isPersonalTrafficFenced();
        if (!verified) serviceResults = List.of();
        var evidence = loaded && hasRoute && enabled ? vpn.personalNetworkEvidence() : null;
        String failure = enabled && running == null && !verified ? vpn.runtimeFailure() : null;
        Screen next = new Screen(activeTarget, loaded, hasRoute, expectedIp, enabled, verified, fenced,
                waitingForVpn(), running, message, failure, evidence, serviceResults);
        if (next.equals(last)) return;
        last = next;

        body.removeAllViews();
        boolean idle = running == null && !waitingForVpn();

        // Card 1: Egress IP Overview
        LinearLayout exitCard = card(body);
        LinearLayout exitHead = new LinearLayout(this);
        exitHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ehLp = new LinearLayout.LayoutParams(-1, -2);
        ehLp.bottomMargin = dp(8);
        exitCard.addView(exitHead, ehLp);
        TextView exitTitle = UiTheme.cardHeading(this, "出口 IP", 16f, INK);
        exitTitle.setAccessibilityHeading(true);
        exitHead.addView(exitTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        exitHead.addView(UiTheme.pill(this,
                verified ? "出口已核" : fenced ? "已暂停联网" : !hasRoute ? "待配置" : "未连接",
                verified ? UiTheme.Tone.OK : fenced ? UiTheme.Tone.WARN : UiTheme.Tone.NEUTRAL));

        TextView observedView = UiTheme.kvRow(this, exitCard, "实际出口 IP",
                evidence == null ? "尚未测得" : ip(evidence.observedEgress()), hasRoute);
        if (evidence != null && evidence.observedEgress() != null) UiTheme.mono(observedView);
        if (hasRoute) {
            TextView expectedView = UiTheme.kvRow(this, exitCard, "预期出口 IP", expectedIp, false);
            if (expectedIp != null && !"尚未测得".equals(expectedIp)) UiTheme.mono(expectedView);
        }
        if (evidence != null && evidence.expectedMatch() != null) {
            TextView matchView = text(exitCard,
                    evidence.expectedMatch() ? "与预期出口一致" : "与预期出口不一致", 13.5f,
                    evidence.expectedMatch() ? UiTheme.APPLE_GREEN : WARNING);
            matchView.setTypeface(UiTheme.TYPE_SEMIBOLD);
        }
        UiTheme.trimLastBottomMargin(exitCard);

        // Card 2: Double-hop Tunnel Verification Details
        LinearLayout tunnel = card(body);
        UiTheme.sectionTitle(this, tunnel, "双跳隧道核验明细");
        UiTheme.kvRow(this, tunnel, "当前分流目标", activeTarget.label, true);
        if (running == Operation.CHECK) {
            text(tunnel, "正在通过所选入口和固定出口发起 HTTPS 探针…", 13.5f, MUTED);
        } else if (evidence == null) {
            UiTheme.kvRow(this, tunnel, "核验状态", hasRoute ? "尚未连接检测" : "请先在「线路」配置双跳网络", false);
        } else {
            UiTheme.tabular(UiTheme.kvRow(this, tunnel, "最近检测",
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(evidence.checkedAtMillis())), true));
            UiTheme.kvRow(this, tunnel, "个人区 VPN", check(evidence.vpn()), true);
            UiTheme.tabular(UiTheme.kvRow(this, tunnel, "探针域名解析",
                    timed(evidence.dns(), evidence.dnsMillis()), true));
            String http = evidence.httpStatus() > 0 ? " · HTTP " + evidence.httpStatus() : "";
            UiTheme.tabular(UiTheme.kvRow(this, tunnel, "双跳 HTTPS",
                    timed(evidence.https(), evidence.httpsMillis()) + http,
                    evidence.primaryIssue() != null || evidence.fallbackAttempted()));
            if (evidence.primaryIssue() != null) {
                UiTheme.kvRow(this, tunnel, "首选探针", evidence.primaryIssue().label(),
                        evidence.fallbackAttempted());
            }
            if (evidence.fallbackAttempted()) {
                UiTheme.kvRow(this, tunnel, "备用探针", evidence.fallbackIssue() != null
                        ? evidence.fallbackIssue().label() : check(evidence.https()), false);
            }
            if (evidence.failureStage() != null) {
                UiTheme.banner(this, tunnel, stage(evidence), UiTheme.Tone.WARN);
            }
        }
        if (failure != null) {
            UiTheme.banner(this, tunnel, failure, UiTheme.Tone.WARN);
        } else if (message != null) {
            UiTheme.banner(this, tunnel, message, UiTheme.Tone.INFO);
        }

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(-1, -2);
        arLp.topMargin = dp(8);
        tunnel.addView(actionRow, arLp);

        Button probeBtn = UiTheme.createButton(this,
                running == Operation.CHECK ? "正在检测…" : verified ? "重新检测" : "连接并检测",
                UiTheme.ButtonStyle.PRIMARY);
        probeBtn.setTextSize(14f);
        probeBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
        probeBtn.setEnabled(idle && loaded && hasRoute);
        probeBtn.setOnClickListener(v -> start(Operation.CHECK));
        actionRow.addView(probeBtn, new LinearLayout.LayoutParams(0, -2, 1.3f));

        if (verified || fenced || running == Operation.CHECK_SERVICES) {
            Button stopBtn = UiTheme.createButton(this, "断开线路", UiTheme.ButtonStyle.SECONDARY);
            stopBtn.setTextSize(14f);
            stopBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
            stopBtn.setEnabled(idle || running == Operation.CHECK_SERVICES);
            stopBtn.setOnClickListener(v -> start(Operation.STOP));
            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0, -2, 1f);
            stLp.setMarginStart(dp(8));
            actionRow.addView(stopBtn, stLp);
        }
        UiTheme.trimLastBottomMargin(tunnel);

        // Card 3: Target Service Probe & 18s Post-Cue Diagnostic
        LinearLayout diag = card(body);
        UiTheme.sectionTitle(this, diag, "服务与登录诊断");
        if (running == Operation.CHECK_SERVICES) {
            text(diag, "正在通过个人区 VPN 检测 " + activeTarget.label + " 服务…", 13.5f, MUTED);
        }
        for (var service : next.services()) {
            String statusLabel = service.issue() == null ? "收到 HTTP " + service.status() : service.issue().label();
            UiTheme.tabular(UiTheme.kvRow(this, diag, service.host(),
                    statusLabel + " · " + service.elapsedMillis() + " ms", true));
        }
        listAction(diag, "检测 " + activeTarget.label + " 服务", () -> start(Operation.CHECK_SERVICES))
                .setEnabled(idle && verified);
        listAction(diag, "验证码提交诊断", () ->
                PersonalScopeDialogs.showLoginTrafficDiagnostic(this, profile, vpn, idle));
        UiTheme.trimLastBottomMargin(diag);
    }

    private void start(Operation action) {
        if (!foreground || waitingForVpn()) return;
        if (action == Operation.STOP) {
            cancelServiceCheck();
            perform(action);
            return;
        }
        if (running != null) return;
        if (action == Operation.CHECK_SERVICES) {
            if (vpn.isVerifiedRouteReady()) perform(action);
            else vpnMessage("请先连接并核验个人区双跳。");
        } else if (hasRoute) {
            withPersonalVpn(() -> perform(action));
        }
    }

    private void cancelServiceCheck() {
        if (running != Operation.CHECK_SERVICES) return;
        operationGeneration++;
        if (pendingServiceCheck != null) pendingServiceCheck.cancel(true);
        pendingServiceCheck = null;
        running = null;
    }

    private void perform(Operation action) {
        if (!foreground || running != null || isFinishing() || isDestroyed()) return;
        int at = epoch;
        long generation = ++operationGeneration;
        PersonalTargetApp targetForOp = PersonalTargetApp.selected(this);
        running = action;
        message = null;
        serviceResults = List.of();
        render();
        Runnable work = () -> {
            String error = null;
            List<ChatGptServiceProbe.Result> services = List.of();
            try {
                if (action == Operation.STOP) vpn.stopPersonalRoute();
                else if (!foreground || epoch != at) throw new VpnController.Failure("请返回本页再次确认操作。");
                else if (action == Operation.CHECK) vpn.confirmRouteAfterReview();
                else if (action == Operation.CHECK_SERVICES) services = vpn.checkTargetServices(targetForOp);
            } catch (VpnController.Failure | RuntimeException e) {
                error = PersonalEnvironmentEditorActivity.problem(e);
            }
            String result = error;
            var completedServices = services;
            runOnUiThread(() -> {
                if (generation != operationGeneration || isFinishing() || isDestroyed()) return;
                running = null;
                if (action == Operation.CHECK_SERVICES) pendingServiceCheck = null;
                if (result != null && (action == Operation.CHECK_SERVICES || vpn.personalNetworkEvidence() == null)) {
                    message = result;
                } else if (action == Operation.CHECK_SERVICES && foreground && at == epoch) {
                    serviceResults = completedServices;
                }
                render();
            });
        };
        if (action == Operation.CHECK_SERVICES) pendingServiceCheck = serviceWorker.submit(work);
        else worker.execute(work);
    }

    @Override protected void vpnMessage(String value) { message = value; render(); }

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
}

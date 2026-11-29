package org.fingerprintphone.mvp;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class NetworkCheckActivity extends Activity {
    static final String EXTRA_PASSED = "networkCheckPassed";
    static final String EXTRA_DETAIL = "networkCheckDetail";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private WorkspaceNav.DockHost dockHost;
    private ProfileGate profile;
    private Button retry;
    private Button nextStep;
    private Runnable nextStepAction;
    private LinearLayout heroCard;
    private TextView summary;
    private TextView heroPill;
    private TextView detail;
    private TextView route;
    private TextView lockdown;
    private TextView vpn;
    private TextView coverage;
    private TextView dns;
    private TextView endpoint;
    private TextView https;
    private TextView exit;
    private TextView comparison;
    private boolean privateProfile;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        boolean topLevel = WorkspaceNav.isTopLevelWorkspace(this);
        if (topLevel) WorkspaceNav.configureTabTransitions(this);
        profile = new ProfileGate(this);
        privateProfile = PrivateProfileAccess.isEnabled(this);
        String subtitle = "实测隔离隧道默认路由、远端 DNS、HTTPS 与固定出口 IP。";
        UiTheme.DockScaffold scaffold = topLevel
                ? UiTheme.scaffoldWithDock(this, getText(R.string.network_check_title), subtitle, false)
                : UiTheme.scaffoldWithHeader(this, getText(R.string.network_check_title), subtitle, true);
        LinearLayout page = scaffold.content;
        if (topLevel) {
            dockHost = new WorkspaceNav.DockHost(this, scaffold, WorkspaceNav.TAB_CHECK, 0);
        }

        heroCard = UiTheme.card(this, page);
        LinearLayout heroRow = new LinearLayout(this);
        heroRow.setGravity(Gravity.CENTER_VERTICAL);
        heroCard.addView(heroRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        summary = UiTheme.cardHeading(this, getText(R.string.network_check_waiting), 16.5f, UiTheme.INK);
        summary.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        heroRow.addView(summary, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        heroPill = UiTheme.pill(this, "待命", UiTheme.Tone.INFO);
        heroRow.addView(heroPill);

        detail = UiTheme.banner(this, heroCard, "", UiTheme.Tone.WARN);
        detail.setVisibility(View.GONE);
        LinearLayout.LayoutParams dpDetail = (LinearLayout.LayoutParams) detail.getLayoutParams();
        dpDetail.topMargin = UiTheme.dp(this, 8);
        dpDetail.bottomMargin = 0;
        detail.setLayoutParams(dpDetail);

        LinearLayout report = UiTheme.card(this, page);
        UiTheme.sectionTitle(this, report, "九项隧道与出口核验明细");
        route = UiTheme.kvRow(this, report, getText(R.string.network_check_route),
                getText(R.string.network_check_untested), true);
        lockdown = UiTheme.kvRow(this, report, getText(R.string.network_check_lockdown),
                getText(R.string.network_check_untested), true);
        vpn = UiTheme.kvRow(this, report, getText(privateProfile
                        ? R.string.network_check_private_vpn : R.string.network_check_vpn),
                getText(R.string.network_check_untested), true);
        coverage = UiTheme.kvRow(this, report, getText(R.string.network_check_route_coverage),
                getText(R.string.network_check_untested), true);
        coverage.setTextSize(12.5f);
        dns = UiTheme.kvRow(this, report, getText(R.string.network_check_dns),
                getText(R.string.network_check_untested), true);
        endpoint = UiTheme.kvRow(this, report, getText(R.string.network_check_probe_endpoint),
                getText(R.string.network_check_untested), true);
        https = UiTheme.kvRow(this, report, getText(R.string.network_check_https),
                getText(R.string.network_check_untested), true);
        exit = UiTheme.kvRow(this, report, getText(R.string.network_check_exit),
                getText(R.string.network_check_untested), true);
        UiTheme.mono(exit);
        comparison = UiTheme.kvRow(this, report, getText(R.string.network_check_expected),
                getText(R.string.network_check_untested), false);

        LinearLayout actions = UiTheme.card(this, page);
        retry = UiTheme.button(this, actions, getText(R.string.network_check_again),
                UiTheme.ButtonStyle.PRIMARY, this::check);
        nextStep = UiTheme.button(this, actions, "前往配置线路与断线阻断",
                UiTheme.ButtonStyle.TONAL, () -> {
                    if (nextStepAction != null) nextStepAction.run();
                });
        nextStep.setVisibility(View.GONE);
        if (profile.isRouteProfile()) {
            UiTheme.button(this, actions, getText(R.string.udp_probe_title),
                    UiTheme.ButtonStyle.LIST_ROW, () ->
                            startActivity(new Intent(this, UdpTransportCheckActivity.class)));
        }
        UiTheme.trimLastBottomMargin(actions);
        if (state == null) check();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (dockHost != null) dockHost.onResume();
    }

    @Override
    protected void onPause() {
        if (dockHost != null) dockHost.onPause();
        super.onPause();
    }

    @Override
    public void finish() {
        super.finish();
        if (dockHost != null) WorkspaceNav.applyLegacyTabTransition(this);
    }

    private void check() {
        setResult(RESULT_CANCELED);
        retry.setEnabled(false);
        retry.setText("正在检测…");
        nextStep.setVisibility(View.GONE);
        nextStepAction = null;
        summary.setText(privateProfile ? R.string.network_check_private_running : R.string.network_check_running);
        summary.setTextColor(UiTheme.ink(this));
        heroPill.setText("检测中");
        UiTheme.applyPillTone(this, heroPill, UiTheme.Tone.WARN);
        TactileMotion.pulseStepDot(heroPill);
        detail.setText("");
        detail.setVisibility(View.GONE);
        for (TextView value : new TextView[]{route, lockdown, vpn, coverage, dns, endpoint, https, exit, comparison}) {
            value.setText(R.string.network_check_untested);
            value.setTextColor(UiTheme.inkMuted(this));
        }
        VpnController controller = ((FingerprintApplication) getApplication()).vpnController();
        worker.execute(() -> {
            VpnController.EnvironmentCheck result = controller.checkEnvironment();
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) showResult(result);
            });
        });
    }

    private void showResult(VpnController.EnvironmentCheck result) {
        int routeStatus = switch (result.routeMode()) {
            case MISSING -> R.string.network_check_route_missing;
            case UNREADABLE -> R.string.network_check_route_unreadable;
            case PROBE_ONLY -> R.string.network_check_route_probe;
            case APP -> R.string.network_check_route_saved;
        };
        route.setText(routeStatus);
        route.setTextColor(UiTheme.resolveColor(this,
                result.routeMode() == VpnController.RouteMode.APP ? UiTheme.APPLE_GREEN : UiTheme.WARNING));

        int lockdownStatus = privateProfile
                ? (result.lockdown() ? R.string.network_check_private_lock_observed : R.string.network_check_untested)
                : (result.lockdown() ? R.string.network_check_enabled : R.string.network_check_disabled);
        lockdown.setText(lockdownStatus);
        lockdown.setTextColor(UiTheme.resolveColor(this, result.lockdown() ? UiTheme.APPLE_GREEN : UiTheme.WARNING));

        if (result.lockdown()) {
            vpn.setText(result.vpnConnected() ? R.string.network_check_vpn_connected : R.string.network_check_vpn_missing);
            vpn.setTextColor(UiTheme.resolveColor(this, result.vpnConnected() ? UiTheme.APPLE_GREEN : UiTheme.WARNING));
        }
        if (result.coverage() != null) {
            var paths = result.coverage();
            coverage.setText(getString(R.string.network_check_route_coverage_result,
                    networkProperty(paths.ipv4Default()), networkProperty(paths.ipv6Default()),
                    networkProperty(paths.dnsConfigured())));
            coverage.setTextColor(UiTheme.ink(this));
        }
        if (result.endpoint() != null) {
            int dnsStatus = result.dnsResolved() ? R.string.network_check_dns_resolved
                    : result.dnsRequired() ? R.string.network_check_dns_failed : R.string.network_check_dns_not_needed;
            dns.setText(withDuration(getString(dnsStatus), result.dnsMillis()));
            dns.setTextColor(UiTheme.resolveColor(this,
                    result.dnsResolved() || !result.dnsRequired() ? UiTheme.INK : UiTheme.DANGER));
            showEndpoint(result);
        }
        if (result.httpsStatus() != 0) {
            https.setText(withDuration(getString(R.string.network_check_http_status,
                    result.httpsStatus()), result.httpsMillis()));
            https.setTextColor(UiTheme.resolveColor(this, result.httpsStatus() == 200 || result.httpsStatus() == 204
                    ? UiTheme.APPLE_GREEN : UiTheme.WARNING));
        } else if (result.endpoint() != null && (!result.dnsRequired() || result.dnsResolved())) {
            https.setText(withDuration(getString(R.string.network_check_http_no_response), result.httpsMillis()));
            https.setTextColor(UiTheme.resolveColor(this, UiTheme.DANGER));
        }
        if (result.observedEgress() != null) {
            exit.setText(result.observedEgress().getHostAddress());
            exit.setTextColor(UiTheme.ink(this));
            comparison.setText(result.expectedMatch() ? R.string.network_check_matches : R.string.network_check_mismatch);
            comparison.setTextColor(UiTheme.resolveColor(this,
                    result.expectedMatch() ? UiTheme.APPLE_GREEN : UiTheme.DANGER));
        }

        TactileMotion.stopPulse(heroPill);
        boolean ok = result.passed();
        summary.setText(ok ? R.string.network_check_passed : R.string.network_check_failed);
        summary.setTextColor(UiTheme.resolveColor(this, ok ? UiTheme.APPLE_GREEN : UiTheme.DANGER));
        heroPill.setText(ok ? "全部通过" : "存在异常");
        UiTheme.applyPillTone(this, heroPill, ok ? UiTheme.Tone.OK : UiTheme.Tone.DANGER);

        String detailText = result.detail();
        detail.setText(detailText);
        if (detailText == null || detailText.isEmpty()) {
            detail.setVisibility(View.GONE);
        } else {
            UiTheme.applyBannerTone(this, detail, ok ? UiTheme.Tone.OK : UiTheme.Tone.WARN);
            TactileMotion.animateReveal(detail);
        }

        retry.setText(R.string.network_check_again);
        retry.setEnabled(true);
        if (!privateProfile && profile.isBoundWorkProfile()) {
            if (!ok) {
                nextStep.setText("前往配置线路与断线阻断");
                nextStepAction = () -> startActivity(MainActivity.settingsIntent(this));
                TactileMotion.animateReveal(nextStep);
            } else if (profile.isTargetLaunchable()) {
                nextStep.setText("前往启动预检门禁");
                nextStepAction = () -> startActivity(new Intent(this, LaunchGateActivity.class));
                TactileMotion.animateReveal(nextStep);
            } else {
                nextStep.setText("查看环境详情与安装进度");
                nextStepAction = () -> {
                    if (dockHost != null) dockHost.switchTo(WorkspaceNav.TAB_DETAIL);
                    else startActivity(new Intent(this, EnvironmentWizardActivity.class));
                };
                TactileMotion.animateReveal(nextStep);
            }
        }
        Intent outcome = new Intent().putExtra(EXTRA_PASSED, ok)
                .putExtra(EXTRA_DETAIL, ok ? getString(R.string.network_check_passed) : detailText);
        setResult(RESULT_OK, outcome);
    }

    private String withDuration(String label, long durationMillis) {
        if (durationMillis < 0) return label;
        return getString(R.string.network_check_timed_result, label, durationMillis);
    }

    private String networkProperty(boolean observed) {
        return getString(observed ? R.string.network_check_network_property_present
                : R.string.network_check_network_property_absent);
    }

    private void showEndpoint(VpnController.EnvironmentCheck result) {
        int name = switch (result.endpoint()) {
            case CONTROLLED -> R.string.network_check_probe_controlled;
            case IPIFY -> R.string.network_check_probe_ipify;
            case AWS_CHECK_IP -> R.string.network_check_probe_aws;
        };
        endpoint.setTextColor(UiTheme.ink(this));
        if (result.primaryFailure() == null) {
            endpoint.setText(name);
            return;
        }
        int cause = switch (result.primaryFailure()) {
            case DNS -> R.string.network_check_probe_error_dns;
            case TIMEOUT -> R.string.network_check_probe_error_timeout;
            case TLS -> R.string.network_check_probe_error_tls;
            case CONNECTION -> R.string.network_check_probe_error_connection;
        };
        endpoint.setText(getString(R.string.network_check_probe_alternate, getString(name), getString(cause)));
    }

    @Override
    protected void onDestroy() {
        TactileMotion.stopPulse(heroPill);
        worker.shutdownNow();
        super.onDestroy();
    }
}

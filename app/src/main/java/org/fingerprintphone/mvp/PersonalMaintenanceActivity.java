package org.fingerprintphone.mvp;

import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Tab 4 (维护): Personal workspace status, split-tunnel system links, and same-signer updates. */
public final class PersonalMaintenanceActivity extends ProductPage {
    private static final int REQUEST_NOTIFICATIONS = 73;
    private VpnController vpn;
    private WorkspaceNav.DockHost dockHost;
    private LinearLayout body;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean topLevel = WorkspaceNav.isTopLevelWorkspace(this);
        if (topLevel) WorkspaceNav.configureTabTransitions(this);
        vpn = ((FingerprintApplication) getApplication()).vpnController();
        String subtitle = "查看当前个人区状态、分流入口与同签名覆盖升级。";
        UiTheme.DockScaffold scaffold = topLevel
                ? UiTheme.scaffoldWithDock(this, "维护与更新", subtitle, false)
                : UiTheme.scaffoldWithHeader(this, "维护与更新", subtitle, true);
        if (topLevel) {
            dockHost = new WorkspaceNav.DockHost(this, scaffold, WorkspaceNav.TAB_MAINTENANCE);
        }
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        scaffold.content.addView(body, new LinearLayout.LayoutParams(-1, -2));
    }

    @Override protected void onResume() {
        super.onResume();
        if (dockHost != null) dockHost.onResume();
        render();
    }

    @Override protected void onPause() {
        if (dockHost != null) dockHost.onPause();
        super.onPause();
    }

    @Override public void finish() {
        super.finish();
        if (dockHost != null) WorkspaceNav.applyLegacyTabTransition(this);
    }

    private void render() {
        if (body == null || isFinishing() || isDestroyed()) return;
        body.removeAllViews();

        PersonalTargetApp activeTarget = PersonalTargetApp.selected(this);
        boolean hasRoute = vpn.hasConfiguration();
        boolean enabled = PersonalRouteAccess.isEnabled(this);
        boolean verified = hasRoute && enabled && vpn.isVerifiedRouteReady();
        boolean fenced = enabled && !verified && vpn.isPersonalTrafficFenced();

        // Card 1: Current Profile Status
        LinearLayout summary = card(body);
        LinearLayout sumHead = new LinearLayout(this);
        sumHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(-1, -2);
        shLp.bottomMargin = dp(8);
        summary.addView(sumHead, shLp);
        TextView sumTitle = UiTheme.cardHeading(this, "当前资料状态", 16f, INK);
        sumTitle.setAccessibilityHeading(true);
        sumHead.addView(sumTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        sumHead.addView(UiTheme.chip(this, installedVersionChip(), UiTheme.Tone.NEUTRAL));

        UiTheme.kvRow(this, summary, "作用资料", "个人资料 · 单应用分流", true);
        UiTheme.kvRow(this, summary, "当前激活目标", activeTarget.label, true);
        TextView routeState = UiTheme.kvRow(this, summary, "加密配置",
                hasRoute ? "双跳配置已保存" : "待保存双跳线路", true);
        routeState.setTypeface(hasRoute ? UiTheme.TYPE_SEMIBOLD : UiTheme.TYPE_MEDIUM);
        routeState.setTextColor(UiTheme.resolveColor(this, hasRoute ? UiTheme.APPLE_GREEN : UiTheme.INK_SECONDARY));

        String statusText = verified ? "已连接 · 出口已核" : fenced ? "已暂停联网" : "未连接";
        TextView connState = UiTheme.kvRow(this, summary, "线路状态", statusText, false);
        connState.setTypeface(UiTheme.TYPE_SEMIBOLD);
        connState.setTextColor(UiTheme.resolveColor(this,
                verified ? UiTheme.APPLE_GREEN : fenced ? UiTheme.WARNING : UiTheme.INK_SECONDARY));
        UiTheme.trimLastBottomMargin(summary);

        // Card 2: Same-Signer Upgrade
        LinearLayout update = card(body);
        LinearLayout updateHead = new LinearLayout(this);
        updateHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams uhLp = new LinearLayout.LayoutParams(-1, -2);
        uhLp.bottomMargin = dp(6);
        update.addView(updateHead, uhLp);
        TextView updateTitle = UiTheme.cardHeading(this, "同签名覆盖升级", 16f, INK);
        updateTitle.setAccessibilityHeading(true);
        updateHead.addView(updateTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        updateHead.addView(UiTheme.chip(this, "SHA-256 校验", UiTheme.Tone.NEUTRAL));

        text(update, getText(R.string.environment_update_scope), 13, MUTED);
        action(update, getText(R.string.update_entry), false, () ->
                startActivity(new Intent(this, UpdateActivity.class)));
        UiTheme.trimLastBottomMargin(update);

        // Card 3: System & Split-Tunnel Shortcuts
        LinearLayout system = card(body);
        UiTheme.sectionTitle(this, system, "系统与分流设置");
        boolean notificationsOn = PersonalScopeDialogs.notificationsEnabled(this);
        listAction(system, "状态栏通知 · " + (notificationsOn ? "已开启" : "未开启"), () ->
                PersonalScopeDialogs.requestOrOpenNotificationSettings(this, REQUEST_NOTIFICATIONS));
        listAction(system, "分流范围与 VPN 设置", () ->
                PersonalScopeDialogs.showScopeDialog(this, null));
        externalAction(system, "Android VPN 设置", () ->
                PersonalScopeDialogs.openSystemSettings(this, new Intent(Settings.ACTION_VPN_SETTINGS), null));
        externalAction(system, "Android 默认浏览器设置", () ->
                PersonalScopeDialogs.openSystemSettings(this,
                        new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS), null));
        UiTheme.trimLastBottomMargin(system);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATIONS) render();
    }

    private String installedVersionChip() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            String ver = info.versionName == null ? "dev" : info.versionName;
            return "v" + ver + " · 构建 " + info.getLongVersionCode();
        } catch (PackageManager.NameNotFoundException unavailable) {
            return "本地构建";
        }
    }
}

package org.fingerprintphone.mvp;

import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class EnvironmentMaintenanceActivity extends ProductPage {
    private WorkspaceNav.DockHost dockHost;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean topLevel = WorkspaceNav.isTopLevelWorkspace(this);
        if (topLevel) WorkspaceNav.configureTabTransitions(this);
        ProfileGate profile = new ProfileGate(this);
        VpnController vpn = ((FingerprintApplication) getApplication()).vpnController();
        EnvironmentStore store = new EnvironmentStore(this);
        String subtitle = "管理当前资料的加密拓扑备份、版本核验与覆盖升级。";
        UiTheme.DockScaffold scaffold = topLevel
                ? UiTheme.scaffoldWithDock(this, getText(R.string.environment_maintenance), subtitle, false)
                : UiTheme.scaffoldWithHeader(this, getText(R.string.environment_maintenance), subtitle, true);
        LinearLayout content = scaffold.content;
        if (topLevel) {
            dockHost = new WorkspaceNav.DockHost(this, scaffold, WorkspaceNav.TAB_MAINTENANCE, 0);
        }

        // At-a-glance profile & installed version context card
        LinearLayout summary = card(content);
        LinearLayout sumHead = new LinearLayout(this);
        sumHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams shParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        shParams.bottomMargin = dp(8);
        summary.addView(sumHead, shParams);
        TextView sumTitle = UiTheme.cardHeading(this, "当前资料状态", 16f, INK);
        sumHead.addView(sumTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        sumHead.addView(UiTheme.chip(this, installedVersionChip(), UiTheme.Tone.NEUTRAL));

        boolean isPrivate = profile.isPrivateRouteProfile();
        boolean bound = profile.isBoundWorkProfile();
        String scopeLabel = isPrivate ? "私密空间 · " + store.name()
                : bound ? "工作资料 · " + store.name() : "个人资料 · 未绑定工作资料";
        UiTheme.kvRow(this, summary, "作用资料", scopeLabel, true);
        boolean hasRoute = profile.isRouteProfile() && vpn.hasConfiguration();
        TextView routeState = UiTheme.kvRow(this, summary, "加密配置",
                hasRoute ? "双跳配置已保存" : "待保存双跳线路", true);
        routeState.setTypeface(hasRoute ? UiTheme.TYPE_SEMIBOLD : UiTheme.TYPE_MEDIUM);
        routeState.setTextColor(UiTheme.resolveColor(this, hasRoute ? UiTheme.APPLE_GREEN : UiTheme.INK_SECONDARY));
        boolean locked = isPrivate ? vpn.isEnvironmentLockdownEnabled()
                : (bound && profile.isOwnAlwaysOnLockdownEnabled());
        TextView lockState = UiTheme.kvRow(this, summary, "断线阻断",
                locked ? "已启用" : "待核验", false);
        lockState.setTypeface(UiTheme.TYPE_SEMIBOLD);
        lockState.setTextColor(UiTheme.resolveColor(this, locked ? UiTheme.APPLE_GREEN : UiTheme.WARNING));
        UiTheme.trimLastBottomMargin(summary);

        // Card 1: Encrypted Backup & Restore
        LinearLayout backup = card(content);
        LinearLayout backupHead = new LinearLayout(this);
        backupHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams bhParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bhParams.bottomMargin = dp(6);
        backup.addView(backupHead, bhParams);
        TextView backupTitle = UiTheme.cardHeading(this, getText(R.string.environment_backup), 16f, INK);
        backupHead.addView(backupTitle, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        backupHead.addView(UiTheme.chip(this, "Argon2id · .dzq3", UiTheme.Tone.NEUTRAL));

        text(backup, getText(R.string.backup_description), 13, MUTED);
        action(backup, getText(isPrivate ? R.string.backup_open_private
                : R.string.environment_backup_open), false, () ->
                startActivity(new Intent(this, BackupActivity.class)))
                .setEnabled(profile.isRouteProfile());
        UiTheme.trimLastBottomMargin(backup);

        // Card 2: Same-Signer Upgrade
        LinearLayout update = card(content);
        LinearLayout updateHead = new LinearLayout(this);
        updateHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams uhParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        uhParams.bottomMargin = dp(6);
        update.addView(updateHead, uhParams);
        TextView updateTitle = UiTheme.cardHeading(this, "同签名覆盖升级", 16f, INK);
        updateHead.addView(updateTitle, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        updateHead.addView(UiTheme.chip(this, "SHA-256 校验", UiTheme.Tone.NEUTRAL));

        text(update, getText(R.string.environment_update_scope), 13, MUTED);
        action(update, getText(R.string.update_entry), false, () ->
                startActivity(new Intent(this, UpdateActivity.class)));
        UiTheme.trimLastBottomMargin(update);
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
}

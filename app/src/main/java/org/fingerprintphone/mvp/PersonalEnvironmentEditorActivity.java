package org.fingerprintphone.mvp;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Draft selections never start or reconfigure the VPN until Save and apply. */
public final class PersonalEnvironmentEditorActivity extends PersonalVpnPage {
    static final String ENVIRONMENT = "personal-chatgpt";
    static final String RESULT_DETAIL = "personalApplyDetail";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private PersonalNetworkLibrary library;
    private VpnController vpn;
    private PersonalNetworkLibrary.Snapshot catalog;
    private VpnController.PersonalRouteEdit baseline;
    private PersonalNetworkLibrary.Subscription subscription;
    private ClashRoute.Node node;
    private PersonalNetworkLibrary.FixedExit exit;
    private boolean busy;
    private String message;
    private int requests;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!PersonalRouteAccess.isAvailable(this)) { finish(); return; }
        library = new PersonalNetworkLibrary(this);
        vpn = ((FingerprintApplication) getApplication()).vpnController();
        if (getLastNonConfigurationInstance() instanceof Draft d) {
            baseline = d.baseline; subscription = d.subscription; node = d.node; exit = d.exit;
        } else if (state != null) {
            message = "页面已恢复，请核对当前保存的线路后再应用。";
        }
    }

    private record Draft(VpnController.PersonalRouteEdit baseline, PersonalNetworkLibrary.Subscription subscription,
                         ClashRoute.Node node, PersonalNetworkLibrary.FixedExit exit) {}

    @Override public Object onRetainNonConfigurationInstance() {
        return busy ? null : new Draft(baseline, subscription, node, exit);
    }

    @Override protected void onResume() {
        super.onResume();
        if (!isFinishing() && !busy) reload();
    }

    @Override protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    private void reload() {
        int request = ++requests;
        // Keep the original baseline across visits to a library, so another save cannot be overwritten.
        boolean initial = baseline == null;
        render();
        worker.execute(() -> {
            try {
                library.importLegacyRoute();
                VpnController.PersonalRouteEdit original = initial ? vpn.personalRouteForEdit() : null;
                PersonalNetworkLibrary.Snapshot snapshot = library.load();
                runOnUiThread(() -> {
                    if (!active(request)) return;
                    catalog = snapshot;
                    if (initial) {
                        baseline = original;
                        initializeDraft();
                    } else {
                        refreshSelections();
                    }
                    render();
                });
            } catch (VpnController.Failure | RuntimeException e) {
                runOnUiThread(() -> {
                    if (!active(request)) return;
                    catalog = null;
                    vpnMessage(problem(e));
                });
            }
        });
    }

    private boolean active(int request) { return request == requests && !isDestroyed() && !isFinishing(); }

    private void initializeDraft() {
        subscription = null; node = null; exit = null;
        ClashRoute applied = baseline.route();
        if (applied == null) return;
        var binding = baseline.binding();
        if (binding == null) {
            subscription = catalog.matchingSubscription(applied);
            exit = catalog.matchingExit(applied);
        } else {
            subscription = findSubscription(binding.subscriptionId());
            exit = findExit(binding.fixedExitId());
            if (exit != null && !PersonalNetworkLibrary.matchesExit(exit, applied)) {
                exit = null;
                message = "库中的出口配置已更新，请重新选择。";
            }
        }
        if (subscription != null) {
            for (ClashRoute.Node candidate : subscription.nodes()) {
                if (applied.isSelectedEntry(candidate)) { node = candidate; break; }
            }
        }
    }

    private void refreshSelections() {
        if (subscription != null) {
            var fresh = findSubscription(subscription.id());
            if (fresh == null || !fresh.revision().equals(subscription.revision())) {
                node = null;
                message = "入口订阅有更新，请重新选择节点。";
            }
            subscription = fresh;
        }
        if (exit != null) {
            var fresh = findExit(exit.id());
            if (fresh == null || !fresh.revision().equals(exit.revision())) {
                exit = null;
                message = "固定出口有更新，请重新选择出口。";
            } else exit = fresh;
        }
    }

    private PersonalNetworkLibrary.Subscription findSubscription(String id) {
        for (var item : catalog.subscriptions()) if (item.id().equals(id)) return item;
        return null;
    }

    private PersonalNetworkLibrary.FixedExit findExit(String id) {
        for (var item : catalog.exits()) if (item.id().equals(id)) return item;
        return null;
    }

    private void render() {
        LinearLayout page = page("编辑环境网络", "个人区 · " + PersonalTargetApp.selected(this).label, true);
        LinearLayout form = card(page);
        boolean canEdit = catalog != null && !busy && !waitingForVpn();
        editRow(form, "入口订阅", subscription == null ? "选择订阅" : subscription.name(),
                subscription != null, true, this::pickSubscription, canEdit);
        editRow(form, "入口选择", node == null ? "手动指定节点" : node.label(),
                node != null, true, this::pickNode, canEdit);
        editRow(form, "固定出口", exit == null ? "选择 SOCKS5 出口" : exit.name() + " · " + address(exit.host(), exit.port()),
                exit != null, false, this::pickExit, canEdit);
        if (message != null) UiTheme.banner(this, form, message, UiTheme.Tone.WARN);
        if (catalog == null && message != null) listAction(form, "重新读取配置", this::reload);
        TextView hint = text(form, "保存后会切换到这条线路并核验出口。Android 个人区同时只能使用一个 VPN。", 12.5f, MUTED);
        ((LinearLayout.LayoutParams) hint.getLayoutParams()).topMargin = dp(8);
        action(form, busy ? "正在应用并检测…" : getText(R.string.personal_environment_save_apply), true, this::save)
                .setEnabled(canEdit && subscription != null && node != null && exit != null);
        listAction(form, "取消", this::finish).setEnabled(!busy && !waitingForVpn());
        UiTheme.trimLastBottomMargin(form);
    }

    private void editRow(LinearLayout group, String label, String value, boolean selected, boolean showDivider,
                         Runnable click, boolean enabled) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(64));
        row.setPadding(dp(2), dp(10), dp(2), dp(10));
        row.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(UiTheme.isDark(this) ? 0x16FFFFFF : 0x10111827),
                null, UiTheme.fillRounded(this, android.graphics.Color.WHITE, 10)));
        LinearLayout copy = new LinearLayout(this);
        copy.setOrientation(LinearLayout.VERTICAL);
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        TextView labelView = new TextView(this);
        labelView.setText(label);
        labelView.setTextSize(12.5f);
        labelView.setLetterSpacing(0.01f);
        labelView.setTypeface(UiTheme.TYPE_MEDIUM);
        labelView.setTextColor(UiTheme.inkSecondary(this));
        UiTheme.crisp(labelView);
        copy.addView(labelView);
        TextView valueView = UiTheme.tabular(new TextView(this));
        valueView.setText(value);
        valueView.setTextSize(15.5f);
        valueView.setTypeface(selected ? UiTheme.TYPE_SEMIBOLD : UiTheme.TYPE_REGULAR);
        valueView.setTextColor(selected ? UiTheme.ink(this) : UiTheme.inkMuted(this));
        UiTheme.crisp(valueView);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(-1, -2);
        vp.topMargin = dp(4);
        copy.addView(valueView, vp);
        android.widget.ImageView arrow = new android.widget.ImageView(this);
        arrow.setImageDrawable(WorkspaceIcons.sized(this, "chevron-right", UiTheme.inkMuted(this), 15f));
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(dp(15), dp(15));
        ap.setMarginStart(dp(8));
        row.addView(arrow, ap);
        row.setFocusable(true);
        row.setContentDescription(label + "，" + value);
        row.setOnClickListener(v -> {
            TactileMotion.hapticTick(v);
            click.run();
        });
        row.setEnabled(enabled);
        group.addView(row, new LinearLayout.LayoutParams(-1, -2));
        if (showDivider) UiTheme.divider(this, group);
    }

    private void pickSubscription() {
        var items = catalog.subscriptions();
        String[] labels = items.stream().map(i -> i.name() + " · " + i.nodes().size() + " 个节点").toArray(String[]::new);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("选择入口订阅")
                .setNeutralButton("管理入口订阅", (d, w) -> startActivity(PersonalLibraryActivity.entriesIntent(this)))
                .setNegativeButton(android.R.string.cancel, null);
        if (labels.length == 0) builder.setMessage("请先在入口订阅中添加链接或导入文件。");
        else builder.setItems(labels, (d, index) -> {
            var selected = items.get(index);
            if (subscription == null || !selected.id().equals(subscription.id())) node = null;
            subscription = selected;
            message = null;
            render();
            pickNode();
        });
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    private void pickNode() {
        if (subscription == null) { pickSubscription(); return; }
        PersonalEntryPicker.showDraft(this, subscription.nodes(), node, selected -> {
            node = selected; message = null; render();
        });
    }

    private void pickExit() {
        var items = catalog.exits();
        String[] labels = items.stream().map(i -> i.name() + " · " + address(i.host(), i.port())).toArray(String[]::new);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("选择固定出口")
                .setNeutralButton("管理固定出口", (d, w) -> startActivity(PersonalLibraryActivity.exitsIntent(this)))
                .setNegativeButton(android.R.string.cancel, null);
        if (labels.length == 0) builder.setMessage("请先在固定出口中保存 SOCKS5 服务器。");
        else builder.setItems(labels, (d, index) -> { exit = items.get(index); message = null; render(); });
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    static String address(String host, int port) { return (host.contains(":") ? "[" + host + "]" : host) + ":" + port; }

    private void save() {
        if (busy || baseline == null || subscription == null || node == null || exit == null) return;
        withPersonalVpn(this::apply);
    }

    private void apply() {
        if (busy || isFinishing() || isDestroyed()) return;
        ++requests;
        var source = subscription; var selected = node; var target = exit;
        var baselineForSave = baseline;
        busy = true; message = null; render();
        worker.execute(() -> {
            try {
                ClashRoute route = library.buildRoute(source, selected, target);
                var binding = new RouteConfiguration.Binding(ENVIRONMENT, source.id(), target.id(), source.name(), target.name());
                var applied = vpn.saveAndConnectPersonalRoute(baselineForSave, route, binding);
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    busy = false;
                    if (applied.saved()) {
                        String outcome = applied.connected() ? null : "配置已保存，连接未完成。"
                                + (applied.evidence() == null && applied.detail() != null ? applied.detail() : "");
                        setResult(RESULT_OK, new Intent().putExtra(RESULT_DETAIL, outcome));
                        finish();
                    }
                    else vpnMessage(applied.detail());
                });
            } catch (VpnController.Failure | RuntimeException e) {
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    busy = false;
                    message = problem(e);
                    baseline = null; catalog = null;
                    reload();
                });
            }
        });
    }

    static String problem(Exception e) {
        return e instanceof VpnController.Failure && e.getMessage() != null ? e.getMessage() : "无法读取或保存当前网络配置，请重新检查。";
    }

    @Override protected void vpnMessage(String text) { message = text; render(); }
}

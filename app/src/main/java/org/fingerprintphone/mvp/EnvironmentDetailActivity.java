package org.fingerprintphone.mvp;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.UserManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class EnvironmentDetailActivity extends ProductPage {
    private static final int EXPORT_DIAGNOSTICS = 1;
    private static final int ENABLE_ALERTS = 2;
    private static final String WORK_GATE_SHORTCUT = "work-environment-gate";
    private static final String WORK_GATE_ACTION = "org.fingerprintphone.mvp.action.OPEN_WORK_GATE";
    private static final String[] TABS = {"概览", "权限共享", "固定线路", "环境诊断"};
    private ProfileGate profile;
    private WorkPrivacyPolicy privacy;
    private EnvironmentActions actions;
    private EnvironmentStore metadata;
    private VpnController vpn;
    private WorkspaceNav.DockHost dockHost;
    private Button[] tabButtons;
    private LinearLayout pageBody;
    private TextView feedback;
    private int currentTab;
    private boolean reviewing;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        boolean topLevel = WorkspaceNav.isTopLevelWorkspace(this);
        if (topLevel) WorkspaceNav.configureTabTransitions(this);
        profile = new ProfileGate(this);
        privacy = new WorkPrivacyPolicy(this);
        actions = new EnvironmentActions(this);
        metadata = new EnvironmentStore(this);
        vpn = ((FingerprintApplication) getApplication()).vpnController();
        currentTab = state == null ? 0 : state.getInt("tab", 0);

        String subtitle = metadata.name() + " · " + metadata.group();
        UiTheme.DockScaffold scaffold = topLevel
                ? UiTheme.scaffoldWithDock(this, "环境详情", subtitle, false)
                : UiTheme.scaffoldWithHeader(this, "环境详情", subtitle, true);
        pageBody = scaffold.content;
        if (topLevel) {
            dockHost = new WorkspaceNav.DockHost(this, scaffold, WorkspaceNav.TAB_DETAIL, 0);
        }

        // Crisp concentric recessed segmented control (keeps AGSL glass strictly on floating nav & orbs)
        tabButtons = new Button[TABS.length];
        UiTheme.createSegmentedBar(this, scaffold.header, TABS, currentTab, tabButtons, selection -> {
            if (currentTab != selection) {
                int direction = selection > currentTab ? 1 : -1;
                currentTab = selection;
                updateTabSelection();
                render();
                TactileMotion.animateSectionSwap(pageBody, direction);
                scaffold.scroll.scrollTo(0, 0);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (dockHost != null) dockHost.onResume();
        updateTabSelection();
        render();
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

    private void updateTabSelection() {
        if (tabButtons == null) return;
        for (int i = 0; i < tabButtons.length; i++) {
            UiTheme.setSegmentedTabSelected(tabButtons[i], i == currentTab);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("tab", currentTab);
    }

    private void render() {
        if (pageBody == null) return;
        pageBody.removeAllViews();
        LinearLayout content = pageBody;

        feedback = UiTheme.banner(this, content, "", UiTheme.Tone.INFO);
        feedback.setVisibility(View.GONE);

        if (!profile.isBoundWorkProfile() && currentTab != 3) {
            LinearLayout card = card(content);
            UiTheme.sectionTitle(this, card, "需在专用工作资料中操作");
            text(card, "此页的环境配置在专用工作资料中提供。", 14, MUTED);
            action(card, "进入工作资料", true, () -> perform(profile::enterWorkProfile))
                    .setEnabled(profile.canEnterWorkProfile());
            if (currentTab == 1) {
                listAction(card, "选择个人照片", () -> perform(() -> WorkPhotoImportActivity.open(this)))
                        .setEnabled(profile.canEnterWorkProfile());
            }
            UiTheme.trimLastBottomMargin(card);
            return;
        }
        switch (currentTab) {
            case 0 -> overview(content);
            case 1 -> permissions(content);
            case 2 -> route(content);
            case 3 -> diagnostics(content);
            default -> throw new IllegalStateException("Unknown environment tab");
        }
    }

    private void showFeedback(String text, UiTheme.Tone tone) {
        feedback.setText(text);
        if (text == null || text.isEmpty()) {
            feedback.setVisibility(View.GONE);
        } else {
            boolean wasHidden = feedback.getVisibility() != View.VISIBLE;
            UiTheme.applyBannerTone(this, feedback, tone);
            if (wasHidden) TactileMotion.animateReveal(feedback);
            else feedback.setVisibility(View.VISIBLE);
        }
    }

    private void overview(LinearLayout content) {
        LinearLayout info = card(content);
        WorkPrivacyPolicy.Snapshot protection = privacy.snapshot();
        ProfileGate.TargetStatus target = profile.targetStatus();
        boolean targetReady = target == ProfileGate.TargetStatus.VERIFIED;

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.bottomMargin = dp(10);
        info.addView(head, hp);
        TextView boundText = UiTheme.cardHeading(this, "Android 工作资料 · 已绑定", 16f, INK);
        head.addView(boundText, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(UiTheme.pill(this, getText(target.label),
                targetReady ? UiTheme.Tone.OK : UiTheme.Tone.WARN));

        LinearLayout box = inset(info);
        TextView appLine = text(box, "官方 ChatGPT · " + getString(target.description), 13.5f, INK);
        appLine.setTypeface(UiTheme.TYPE_SEMIBOLD);
        if (!protection.oemVerified() || protection.oemHidden() > 0) {
            UiTheme.tabular(text(box, protection.oemVerified()
                    ? getString(R.string.environment_oem_status, protection.oemHidden())
                    : "已知预装项的隐藏状态待核对", 12.5f, MUTED));
        }
        UiTheme.trimLastBottomMargin(box);

        if (target == ProfileGate.TargetStatus.DISABLED) {
            action(info, getString(R.string.work_target_settings_action), true, () ->
                    perform(() -> profile.openTargetAppSettings(this)));
        } else if (target == ProfileGate.TargetStatus.UNAVAILABLE) {
            action(info, getString(R.string.work_target_retry_action), true, this::render);
        } else if (!targetReady && target != ProfileGate.TargetStatus.PAUSED) {
            action(info, "查看目标应用和安装流程", true, () ->
                    startActivity(new Intent(this, EnvironmentWizardActivity.class)));
        }
        boolean paused = target == ProfileGate.TargetStatus.PAUSED;
        if (targetReady || paused) {
            UiTheme.twoColumnButtons(this, info,
                    "生成桌面专用图标", UiTheme.ButtonStyle.SECONDARY, () -> perform(this::requestShortcut),
                    paused ? getString(R.string.work_target_resume_action) : "暂停目标应用",
                    UiTheme.ButtonStyle.SECONDARY, () -> perform(() -> {
                        if (paused) {
                            if (profile.resumePausedTarget()) render();
                            else profile.openTargetAppSettings(this);
                        } else if (profile.targetStatus() == target && actions.pauseTarget(true)) {
                            render();
                        } else {
                            showFeedback("Android 未确认目标应用的暂停状态。", UiTheme.Tone.WARN);
                        }
                    }));
        } else {
            listAction(info, "生成桌面专用图标", () -> perform(this::requestShortcut));
        }
        if (targetReady || paused || target == ProfileGate.TargetStatus.DISABLED) {
            listAction(info, "查看目标应用和安装流程", () ->
                    startActivity(new Intent(this, EnvironmentWizardActivity.class)));
        }
        listAction(info, "编辑名称与分组", this::editIdentity);
        externalAction(info, "打开 Android 工作应用设置", () ->
                perform(() -> startActivity(new Intent(Settings.ACTION_SETTINGS))));
        UiTheme.trimLastBottomMargin(info);

        // Isolate destructive wipe in its own bottom danger card (Apple Settings safety separation)
        LinearLayout dangerCard = card(content);
        dangerCard.setPadding(dp(18), dp(6), dp(18), dp(6));
        dangerListAction(dangerCard, "彻底移除工作资料", this::confirmWipe);
        UiTheme.trimLastBottomMargin(dangerCard);
    }

    private void permissions(LinearLayout content) {
        var protection = privacy.snapshot();
        LinearLayout policyCard = card(content);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.bottomMargin = dp(8);
        policyCard.addView(head, hp);
        TextView title = UiTheme.cardHeading(this, "敏感权限与剪贴板策略", 16f, INK);
        head.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(UiTheme.pill(this, "定位" + permissionText(protection.location()),
                protection.location() == WorkPrivacyPolicy.PermissionMode.DENIED
                        ? UiTheme.Tone.OK : UiTheme.Tone.INFO));

        addSwitch(policyCard, "相机允许在工作资料内询问", protection.cameraMayAsk(),
                value -> privacy.setCameraMayAsk(value), true);
        addSwitch(policyCard, "麦克风允许在工作资料内询问", protection.microphoneMayAsk(),
                value -> privacy.setMicrophoneMayAsk(value), true);
        addSwitch(policyCard, "进入预检时清空工作剪贴板", protection.clearClipboardOnFocus(),
                value -> privacy.setClearClipboardOnFocus(value), false);

        LinearLayout boundaryBox = inset(policyCard);
        text(boundaryBox, "环境向个人侧剪贴板 · " + (protection.clipboardOutBlocked() ? "已阻断" : "未验证"),
                12.5f, protection.clipboardOutBlocked() ? UiTheme.APPLE_GREEN : MUTED);
        text(boundaryBox, "个人侧隐式分享传入 · " + (protection.inboundShareBlocked() ? "已阻断" : "未验证"),
                12.5f, protection.inboundShareBlocked() ? UiTheme.APPLE_GREEN : MUTED);
        text(boundaryBox, "登录回跳浏览器 · " + (profile.isDefaultBrowserChrome() ? "工作 Chrome（已就绪）"
                        : profile.hasWorkChrome() ? "待将工作 Chrome 设为默认浏览器" : "待安装工作 Chrome"),
                12.5f, profile.isDefaultBrowserChrome() ? UiTheme.APPLE_GREEN : MUTED);
        UiTheme.trimLastBottomMargin(boundaryBox);
        UiTheme.trimLastBottomMargin(policyCard);

        LinearLayout actionCard = card(content);
        UiTheme.sectionTitle(this, actionCard, "受控跨资料传入与语言时区");
        UiTheme.twoColumnButtons(this, actionCard,
                "接收一张个人照片", UiTheme.ButtonStyle.SECONDARY, () -> perform(() -> WorkPhotoImportActivity.open(this)),
                "核对隐私基线", UiTheme.ButtonStyle.SECONDARY, () -> perform(() -> {
                    privacy.applyBaseline();
                    render();
                }));
        externalAction(actionCard, "设置工作资料默认浏览器", () -> perform(() -> privacy.openDefaultBrowserSettings(this)));
        externalAction(actionCard, "设置 ChatGPT 语言", () -> perform(() -> privacy.openLanguageSettings(this, false)));
        externalAction(actionCard, "设置工作 Chrome 语言", () -> perform(() -> privacy.openLanguageSettings(this, true)));
        listAction(actionCard, "设置环境时区检查", this::editTimezone);
        UiTheme.trimLastBottomMargin(actionCard);
    }

    private void route(LinearLayout content) {
        LinearLayout block = card(content);
        boolean configured = vpn.hasConfiguration();
        boolean locked = profile.isOwnAlwaysOnLockdownEnabled();

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.bottomMargin = dp(10);
        block.addView(head, hp);
        TextView routeTitle = UiTheme.cardHeading(this, configured ? "固定双跳 · 已保存" : "固定双跳 · 待配置", 16f, INK);
        head.addView(routeTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(UiTheme.pill(this, locked ? "断线阻断生效" : "待启用锁定",
                locked ? UiTheme.Tone.OK : UiTheme.Tone.WARN));

        // Clean Vertical Double-Hop Route Timeline (matching yuanying-chat NetworkWorkspaceStyle)
        UiTheme.divider(this, block);
        LinearLayout timeline = new LinearLayout(this);
        timeline.setOrientation(LinearLayout.VERTICAL);
        timeline.setPadding(0, dp(10), 0, dp(8));
        block.addView(timeline, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        UiTheme.addRouteTimelineRow(this, timeline, 0, false, "隧道",
                locked ? "TUN 默认路由强锁 · 断线即阻断" : "TUN 隧道 · 待启用系统断线阻断",
                locked ? UiTheme.INK : WARNING, locked ? UiTheme.APPLE_GREEN : UiTheme.PRIMARY);
        UiTheme.addRouteTimelineRow(this, timeline, 1, false, "入口",
                configured ? "Clash 固定入口节点" : "尚未保存入口节点", UiTheme.INK);
        UiTheme.addRouteTimelineRow(this, timeline, 2, false, "固定出口",
                configured ? "固定 SOCKS5 · 单独核对公网 IP" : "尚未保存固定 SOCKS5 出口", UiTheme.INK);
        UiTheme.addRouteTimelineRow(this, timeline, 3, true, "放行范围",
                "管理器、已核验官方目标及必要系统组件", UiTheme.INK_SECONDARY);

        action(block, "网络环境检测", true, () -> {
            if (dockHost != null) dockHost.switchTo(WorkspaceNav.TAB_CHECK);
            else startActivity(new Intent(this, NetworkCheckActivity.class));
        });
        if (ReverificationState.isRequired(this) && configured && locked) {
            Button review = tonalAction(block, "重新确认工作线路", this::beginRouteReview);
            review.setEnabled(!reviewing);
        }
        listAction(block, "设置入口、出口与 VPN", () -> startActivity(MainActivity.settingsIntent(this)));
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            externalAction(block, "开启工作线路告警通知", () ->
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, ENABLE_ALERTS));
        }
        UiTheme.trimLastBottomMargin(block);
    }

    private void beginRouteReview() {
        if (reviewing) return;
        reviewing = true;
        render();
        showFeedback("正在核对隐私策略、断线阻断和实际公网出口。", UiTheme.Tone.INFO);
        worker.execute(() -> {
            String result;
            boolean ok = false;
            try {
                vpn.confirmRouteAfterReview();
                result = "工作线路与预期公网出口已确认。";
                ok = true;
            } catch (VpnController.Failure failed) {
                result = failed.getMessage();
            } catch (RuntimeException | LinkageError unavailable) {
                result = "暂时无法重新确认线路。";
            }
            String message = result;
            boolean passed = ok;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                reviewing = false;
                render();
                showFeedback(message, passed ? UiTheme.Tone.OK : UiTheme.Tone.WARN);
            });
        });
    }

    private void diagnostics(LinearLayout content) {
        LinearLayout info = card(content);
        UiTheme.sectionTitle(this, info, "跨资料信号对照与脱敏日志");
        text(info, "对照两侧的系统信号和密钥存储等级，导出的诊断 JSON 自动隐去代理凭据与中段 IP。", 13, MUTED);
        action(info, "查看与对照环境信号", true, () ->
                startActivity(new Intent(this, SignalDiagnosticsActivity.class)));
        listAction(info, getString(R.string.webrtc_title), () ->
                startActivity(new Intent(this, WebRtcDiagnosticsActivity.class)));
        listAction(info, "导出脱敏诊断", () -> startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, "douzhiqi-diagnostics.json"), EXPORT_DIAGNOSTICS));
        UiTheme.trimLastBottomMargin(info);

        if (profile.isBoundWorkProfile()) {
            LinearLayout probes = card(content);
            UiTheme.sectionTitle(this, probes, "隧道与传输探针");
            listAction(probes, getString(R.string.network_check_title), () -> {
                if (dockHost != null) dockHost.switchTo(WorkspaceNav.TAB_CHECK);
                else startActivity(new Intent(this, NetworkCheckActivity.class));
            });
            listAction(probes, getString(R.string.udp_probe_title), () ->
                    startActivity(new Intent(this, UdpTransportCheckActivity.class)));
            UiTheme.trimLastBottomMargin(probes);
        }
    }

    private void addSwitch(LinearLayout block, String label, boolean initial, SwitchAction setter, boolean showDivider) {
        Switch toggle = new Switch(this);
        toggle.setText(label);
        toggle.setMinHeight(dp(48));
        toggle.setMinimumHeight(dp(48));
        UiTheme.styleSwitch(toggle);
        toggle.setChecked(initial);
        boolean[] reverting = {false};
        toggle.setOnCheckedChangeListener((button, checked) -> {
            if (reverting[0]) return;
            TactileMotion.hapticTick(button);
            try {
                setter.save(checked);
            } catch (RuntimeException unavailable) {
                reverting[0] = true;
                button.setChecked(!checked);
                reverting[0] = false;
                TactileMotion.hapticReject(button);
                showFeedback("Android 未允许在当前资料执行该操作。", UiTheme.Tone.WARN);
            }
        });
        block.addView(toggle, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (showDivider) {
            UiTheme.divider(this, block);
        }
    }

    private void requestShortcut() {
        if (!profile.isBoundWorkProfile()) return;
        ShortcutManager shortcuts = getSystemService(ShortcutManager.class);
        if (shortcuts == null || !shortcuts.isRequestPinShortcutSupported()) {
            showFeedback("当前桌面不支持从工作资料固定快捷图标。", UiTheme.Tone.WARN);
            return;
        }
        ShortcutInfo shortcut = new ShortcutInfo.Builder(this, WORK_GATE_SHORTCUT)
                .setActivity(new ComponentName(this, MainActivity.class))
                .setShortLabel("ChatGPT 专用入口").setLongLabel(metadata.name()).setIntent(workGateIntent(this))
                .setIcon(Icon.createWithResource(this, R.drawable.ic_fingerprint_phone)).build();
        boolean accepted = shortcuts.requestPinShortcut(shortcut, null);
        showFeedback(accepted ? "请在系统桌面确认添加。" : "系统未接受添加请求。",
                accepted ? UiTheme.Tone.OK : UiTheme.Tone.WARN);
    }

    static void migrateLegacyWorkShortcut(Context context) {
        if (!new ProfileGate(context).isBoundWorkProfile()) return;
        ShortcutManager shortcuts = context.getSystemService(ShortcutManager.class);
        if (shortcuts == null) return;
        try {
            ComponentName legacyActivity = new ComponentName(context, MainActivity.class);
            for (ShortcutInfo pin : shortcuts.getPinnedShortcuts()) {
                if (!WORK_GATE_SHORTCUT.equals(pin.getId()) || pin.isImmutable() || !pin.isEnabled()) continue;
                Intent old = pin.getIntent();
                if (old != null && legacyActivity.equals(old.getComponent())
                        && Intent.ACTION_MAIN.equals(old.getAction()) && old.hasCategory(Intent.CATEGORY_LAUNCHER)) {
                    ShortcutInfo update = new ShortcutInfo.Builder(context, WORK_GATE_SHORTCUT)
                            .setIntent(workGateIntent(context)).build();
                    shortcuts.updateShortcuts(List.of(update));
                }
                return;
            }
        } catch (RuntimeException unavailable) {
            // Launcher availability and rate limits cannot block the ordinary work launcher.
        }
    }

    private static Intent workGateIntent(Context context) {
        return new Intent(context, LaunchGateActivity.class).setAction(WORK_GATE_ACTION)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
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
                        recreate();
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

    private void confirmWipe() {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), dp(8), dp(20), dp(4));
        EditText confirmation = new EditText(this);
        confirmation.setHint(metadata.name());
        confirmation.setSingleLine();
        UiTheme.addLabeledInput(this, fields, "输入当前环境名称以确认移除", confirmation, true);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("移除工作资料")
                .setMessage("会删除本应用管理的整个工作资料及本地数据，确认前可随时取消。")
                .setView(fields).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("移除", null).create();
        dialog.setOnShowListener(ignored -> {
            UiTheme.styleDialog(dialog, true);
            UiTheme.bindDangerConfirmation(dialog, confirmation, metadata.name());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                if (!metadata.name().equals(confirmation.getText().toString())) {
                    confirmation.setError("请输入当前环境名称");
                    TactileMotion.shakeError(confirmation);
                    return;
                }
                perform(actions::destroyWorkProfile);
                dialog.dismiss();
            });
        });
        dialog.show();
    }

    private void editTimezone() {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), dp(8), dp(20), dp(4));
        EditText time = new EditText(this);
        time.setSingleLine();
        time.setHint("例如 America/Los_Angeles");
        time.setText(metadata.expectedTimeZone());
        UiTheme.addLabeledInput(this, fields, "预期时区（留空则不限制）", time);
        CheckBox strict = new CheckBox(this);
        strict.setText("时区不同则拦截启动");
        strict.setChecked(metadata.strictTimeZone());
        UiTheme.styleCheckBox(strict);
        fields.addView(strict);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("时区策略").setView(fields)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton("保存", null).create();
        dialog.setOnShowListener(ignored -> {
            UiTheme.tintDialogButtons(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                try {
                    if (metadata.saveTimeZone(time.getText().toString(), strict.isChecked())) dialog.dismiss();
                    else {
                        time.setError("无法保存，请重试");
                        TactileMotion.shakeError(time);
                    }
                } catch (IllegalArgumentException invalid) {
                    time.setError("请输入有效的 IANA 时区，或留空");
                    TactileMotion.shakeError(time);
                }
            });
        });
        dialog.show();
    }

    private String permissionText(WorkPrivacyPolicy.PermissionMode mode) {
        return switch (mode) {
            case DENIED -> "已强制拒绝";
            case ASK -> "系统询问";
            case NOT_INSTALLED -> "目标应用尚未安装";
            case NOT_REQUESTED -> "目标应用未声明该权限";
            case UNAVAILABLE -> "未验证";
        };
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != EXPORT_DIAGNOSTICS || result != RESULT_OK || data == null || data.getData() == null) return;
        var destination = data.getData();
        try {
            UserManager users = getSystemService(UserManager.class);
            boolean work = profile.isBoundWorkProfile();
            JSONObject report = new JSONObject().put("formatVersion", 1).put("profile", work ? "work" : "personal")
                    .put("androidSdk", Build.VERSION.SDK_INT).put("systemTimeZone", ZoneId.systemDefault().getId())
                    .put("profileSerialKnown", users != null && users.getSerialNumberForUser(Process.myUserHandle()) >= 0)
                    .put("configuredRoute", work && vpn.hasConfiguration())
                    .put("workLockdown", work && profile.isOwnAlwaysOnLockdownEnabled());
            if (work) {
                var policy = privacy.snapshot();
                report.put("workPolicy", new JSONObject()
                        .put("clipboardOutBlocked", policy.clipboardOutBlocked())
                        .put("implicitShareInBlocked", policy.inboundShareBlocked())
                        .put("parentLinkingBlocked", policy.parentLinkingBlocked())
                        .put("contactsBlocked", policy.contactsBlocked())
                        .put("oemHiddenVerified", policy.oemVerified())
                        .put("oemHiddenCount", policy.oemHidden()));
                report.put("reviewRequired", ReverificationState.isRequired(this));
                report.put("recentVpnEvents", new JSONArray(vpn.recentNetworkEvents()));
                VpnController.ProbeDiagnostics last = vpn.lastProbeDiagnostics();
                if (last != null) report.put("lastManualNetworkCheck", probeReport(last));
            }
            try (var stream = getContentResolver().openOutputStream(destination, "w")) {
                if (stream == null) throw new java.io.IOException("Output unavailable");
                stream.write(report.toString(2).getBytes(StandardCharsets.UTF_8));
            }
            showFeedback("已导出脱敏诊断。", UiTheme.Tone.OK);
        } catch (Exception failed) {
            showFeedback("无法写入诊断文件。", UiTheme.Tone.DANGER);
        }
    }

    private static JSONObject probeReport(VpnController.ProbeDiagnostics result) throws org.json.JSONException {
        JSONObject probe = new JSONObject().put("timeUnixMillis", result.time())
                .put("routeMode", result.routeMode().name()).put("passed", result.passed());
        if (result.endpoint() != null) probe.put("endpointType", result.endpoint().name());
        if (result.primaryFailure() != null) probe.put("primaryFailure", result.primaryFailure().name());
        if (result.httpsStatus() > 0) probe.put("httpsStatus", result.httpsStatus());
        if (result.expectedMatch() != null) probe.put("observedEgressMatched", result.expectedMatch());
        if (result.dnsMillis() >= 0) probe.put("dnsLookupMillis", result.dnsMillis());
        if (result.httpsMillis() >= 0) probe.put("httpsResponseHeadersMillis", result.httpsMillis());
        if (result.coverage() != null) {
            probe.put("ipv4DefaultRoute", result.coverage().ipv4Default())
                    .put("ipv6DefaultRoute", result.coverage().ipv6Default())
                    .put("vpnDnsConfigured", result.coverage().dnsConfigured());
        }
        return probe;
    }

    private void perform(Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException unavailable) {
            showFeedback("Android 未允许在当前资料执行该操作。", UiTheme.Tone.WARN);
        }
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    @FunctionalInterface
    private interface SwitchAction {
        void save(boolean value);
    }
}

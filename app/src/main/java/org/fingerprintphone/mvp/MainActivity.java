package org.fingerprintphone.mvp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public class MainActivity extends Activity {
    private static final String OPEN_SETTINGS = "org.fingerprintphone.mvp.OPEN_SETTINGS";
    private static final int PROVISION_REQUEST = 1;
    private static final int VPN_CONSENT_REQUEST = 2;
    private static final int NETWORK_CHECK_REQUEST = 3;
    private static final long PROFILE_BIND_TIMEOUT_MILLIS = 30_000;
    private static final long PROFILE_BIND_INTERVAL_MILLIS = 500;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable refreshWaitingProfile = () -> refresh(null);
    private ProfileGate profile;
    private VpnController vpn;
    private EnvironmentStore environment;
    private EnvironmentActions environmentActions;
    private WorkspaceNav.DockHost dockHost;
    private ScrollView pageScroll;
    private LinearLayout card;
    private LinearLayout setupCard;
    private View setupDivider;
    private LinearLayout workspaceSection;
    private LinearLayout workspaceGroup;
    private LinearLayout setup;
    private LinearLayout capabilityRow;
    private TextView environmentTitle;
    private TextView environmentGroup;
    private TextView routeLabel;
    private TextView protectionLabel;
    private TextView statusLabel;
    private TextView message;
    private Button openButton;
    private Button settingsButton;
    private Button maintenanceButton;
    private Button provisionButton;
    private Button installButton;
    private Button loginBrowserButton;
    private Button configureButton;
    private Button consentButton;
    private Button lockdownButton;
    private Button probeButton;
    private Button groupFilter;
    private Button wizardButton;
    private boolean foreground;
    private boolean busy;
    private boolean autoOpenPending;
    private boolean privateSettings;
    private boolean shortcutMigrationQueued;
    private long profileBindingDeadline;
    private boolean launchAvailable;
    private int displayedStatus;
    private String actionDetail;
    private String routeFailureDetail;
    private String groupSelection;
    private String routeSummary;
    private VpnController.RouteMode routeMode;

    static Intent settingsIntent(Context context) {
        return new Intent(context, MainActivity.class).setAction(OPEN_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    /** Redirect a dev.27 editor restored from Android's task list to a new environment draft. */
    public static final class PersonalRouteEditor extends Activity {
        @Override protected void onCreate(Bundle state) {
            super.onCreate(state);
            startActivity(new Intent(this, PersonalEnvironmentEditorActivity.class));
            finish();
        }
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        profile = new ProfileGate(this);
        vpn = ((FingerprintApplication) getApplication()).vpnController();
        if (PrivateProfileAccess.isEnabled(this)) {
            if (OPEN_SETTINGS.equals(getIntent().getAction())) {
                privateSettings = true;
                createCompactRoutePage();
            } else {
                enterPrivateEnvironment();
            }
            return;
        }
        environment = new EnvironmentStore(this);
        environmentActions = new EnvironmentActions(this);
        autoOpenPending = state == null && isLauncherIntent(getIntent());
        if (state != null) {
            profileBindingDeadline = state.getLong("profileBindingDeadline");
            routeFailureDetail = state.getString("routeFailureDetail");
            groupSelection = state.getString("groupSelection");
        }

        UiTheme.DockScaffold dockScaffold = UiTheme.scaffoldWithDock(this);
        LinearLayout headerHost = dockScaffold.header;
        LinearLayout content = dockScaffold.content;
        pageScroll = dockScaffold.scroll;
        dockHost = new WorkspaceNav.DockHost(this, dockScaffold, WorkspaceNav.TAB_HOME, NETWORK_CHECK_REQUEST);

        // Clean Apple 30sp Workspace Header + Blue Link + 50dp Floating AGSL Liquid Glass '+' Orb
        LinearLayout brandBar = UiTheme.addBrandBar(this, headerHost, "环境",
                getString(R.string.app_name) + " · 独立资料隔离");
        groupFilter = UiTheme.linkButton(this, getText(R.string.environment_all_groups), this::showGroupFilter);
        groupFilter.setMaxWidth(dp(122));
        groupFilter.setSingleLine(true);
        groupFilter.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams gfParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(48));
        gfParams.setMarginEnd(dp(8));
        brandBar.addView(groupFilter, gfParams);

        wizardButton = UiTheme.glassIconButton(this, "plus", getText(R.string.environment_wizard_short),
                () -> startActivity(new Intent(this, EnvironmentWizardActivity.class)));
        brandBar.addView(wizardButton, new LinearLayout.LayoutParams(dp(48), dp(48)));

        if (PersonalRouteAccess.isAvailable(this)) {
            LinearLayout personalCard = UiTheme.settingsGroup(this, content);
            UiTheme.settingsRowButton(this, personalCard, "shield", UiTheme.PRIMARY,
                    getText(R.string.personal_chatgpt_entry), false,
                    () -> startActivity(new Intent(this, PersonalRouteActivity.class)));
        }

        // Featured Environment Card (quiet pure-white face with whisper corner tints)
        card = UiTheme.heroGlassCard(this, content);
        TactileMotion.attachPress(card, 0.988f);
        card.setOnClickListener(view -> {
            TactileMotion.hapticTap(view);
            openEnvironment();
        });

        LinearLayout identity = new LinearLayout(this);
        identity.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams idParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        idParams.bottomMargin = dp(12);
        card.addView(identity, idParams);

        View avatar = UiTheme.environmentEmblem(this, "shield", UiTheme.PRIMARY, 44, 13);
        LinearLayout.LayoutParams avatarParams = new LinearLayout.LayoutParams(dp(44), dp(44));
        avatarParams.setMarginEnd(dp(12));
        identity.addView(avatar, avatarParams);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        identity.addView(titleCol, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        environmentTitle = new TextView(this);
        environmentTitle.setTextSize(18.5f);
        environmentTitle.setLetterSpacing(-0.02f);
        environmentTitle.setTextColor(UiTheme.ink(this));
        environmentTitle.setTypeface(UiTheme.TYPE_TITLE);
        UiTheme.crisp(environmentTitle);
        titleCol.addView(environmentTitle);

        environmentGroup = new TextView(this);
        environmentGroup.setTextSize(12.5f);
        environmentGroup.setLetterSpacing(0.005f);
        environmentGroup.setTextColor(UiTheme.inkSecondary(this));
        environmentGroup.setTypeface(UiTheme.TYPE_REGULAR);
        UiTheme.crisp(environmentGroup);
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        groupLp.topMargin = dp(4);
        titleCol.addView(environmentGroup, groupLp);

        statusLabel = UiTheme.pill(this, "", UiTheme.Tone.OK);
        LinearLayout.LayoutParams statusLayout = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        statusLayout.setMarginStart(dp(8));
        statusLayout.topMargin = dp(2);
        identity.addView(statusLabel, statusLayout);

        // Sleek Vertical Route & Protection Timeline (matching yuanying-chat NetworkWorkspaceStyle)
        UiTheme.divider(this, card);
        LinearLayout timeline = new LinearLayout(this);
        timeline.setOrientation(LinearLayout.VERTICAL);
        timeline.setPadding(0, dp(10), 0, dp(6));
        card.addView(timeline, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        UiTheme.addRouteTimelineRow(this, timeline, 0, false, "空间",
                "Android 工作资料 · 独立密钥", UiTheme.INK);
        routeLabel = UiTheme.tabular(UiTheme.addRouteTimelineRow(this, timeline, 1, false, "线路",
                "", UiTheme.INK));
        routeLabel.setMaxLines(2);
        routeLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        protectionLabel = UiTheme.addRouteTimelineRow(this, timeline, 2, true, "保护",
                "", UiTheme.APPLE_GREEN);

        capabilityRow = new LinearLayout(this);
        capabilityRow.setVisibility(View.GONE);
        card.addView(capabilityRow, new LinearLayout.LayoutParams(0, 0));

        message = UiTheme.banner(this, card, "", UiTheme.Tone.NEUTRAL);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        // Clean Primary & Secondary Actions inside Featured Card (zero plastic gloss)
        LinearLayout cardActions = new LinearLayout(this);
        cardActions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams caParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        caParams.topMargin = dp(4);
        card.addView(cardActions, caParams);

        Button details = UiTheme.createButton(this, getText(R.string.environment_details),
                UiTheme.ButtonStyle.SECONDARY);
        details.setTextSize(14f);
        details.setPadding(dp(10), dp(9), dp(10), dp(9));
        details.setSingleLine(true);
        details.setOnClickListener(v -> dockHost.switchTo(WorkspaceNav.TAB_DETAIL));
        LinearLayout.LayoutParams detailsParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        detailsParams.setMarginEnd(dp(8));
        cardActions.addView(details, detailsParams);

        openButton = UiTheme.createButton(this, getText(R.string.environment_open),
                UiTheme.ButtonStyle.PRIMARY);
        openButton.setTextSize(14f);
        openButton.setPadding(dp(10), dp(9), dp(10), dp(9));
        openButton.setSingleLine(true);
        openButton.setAutoSizeTextTypeUniformWithConfiguration(12, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        openButton.setOnClickListener(v -> openEnvironment());
        cardActions.addView(openButton, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.25f));

        // Self-contained expandable Environment Setup card (expands inline inside one card, zero detached popup card)
        setupCard = UiTheme.settingsGroup(this, content);
        settingsButton = UiTheme.settingsRowButton(this, setupCard, "settings", UiTheme.ICON_GRAPHITE,
                getText(R.string.environment_settings), false,
                () -> showSetup(setup.getVisibility() != View.VISIBLE, true));
        setupDivider = new View(this);
        setupDivider.setBackgroundColor(UiTheme.isDark(this) ? 0x1AFFFFFF : UiTheme.BORDER_SUBTLE);
        setupDivider.setAlpha(UiTheme.isDark(this) ? 1f : .55f);
        setupDivider.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams sdp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(.5f)));
        sdp.setMarginStart(dp(18));
        sdp.setMarginEnd(dp(18));
        setupCard.addView(setupDivider, sdp);

        setup = new LinearLayout(this);
        setup.setOrientation(LinearLayout.VERTICAL);
        setup.setPadding(dp(18), dp(12), dp(18), dp(10));
        setupCard.addView(setup, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        UiTheme.text(this, setup, "按防泄漏顺序依次完成专用资料、固定双跳锁定与官方装包。",
                12.5f, UiTheme.INK_SECONDARY);
        provisionButton = UiTheme.button(this, setup, getText(R.string.environment_create_profile),
                UiTheme.ButtonStyle.PRIMARY, () -> runLocal(() ->
                        startActivityForResult(profile.createProvisioningIntent(), PROVISION_REQUEST)));
        configureButton = UiTheme.button(this, setup, getText(R.string.environment_configure_route),
                UiTheme.ButtonStyle.LIST_ROW, this::showConfiguration);
        consentButton = UiTheme.button(this, setup, getText(R.string.environment_authorize_vpn),
                UiTheme.ButtonStyle.LIST_ROW, this::requestVpnConsent);
        lockdownButton = UiTheme.button(this, setup, getText(R.string.environment_enable_lockdown),
                UiTheme.ButtonStyle.LIST_ROW, () -> runLocal(() -> {
                    profile.enableOwnAlwaysOnLockdown();
                    refresh("工作资料已启用始终开启的 VPN 与断线阻断。");
                }));
        installButton = UiTheme.button(this, setup, getText(R.string.environment_open_play),
                UiTheme.ButtonStyle.LIST_ROW, () -> {
                    if (vpn.hasConfiguration() && profile.isOwnAlwaysOnLockdownEnabled()
                            && profile.canOpenWorkPlayStore()) {
                        startActivity(LaunchGateActivity.playIntent(this));
                    } else {
                        startActivity(new Intent(this, EnvironmentWizardActivity.class));
                    }
                });
        loginBrowserButton = UiTheme.button(this, setup, getText(R.string.environment_set_default_browser),
                UiTheme.ButtonStyle.LIST_ROW_EXTERNAL, () -> {
                    if (!profile.hasWorkChrome()) {
                        if (vpn.hasConfiguration() && profile.isOwnAlwaysOnLockdownEnabled()
                                && profile.canOpenWorkChromeInPlayStore()) {
                            startActivity(LaunchGateActivity.chromeIntent(this));
                        } else {
                            startActivity(new Intent(this, EnvironmentWizardActivity.class));
                        }
                    } else {
                        runLocal(() -> new WorkPrivacyPolicy(this).openDefaultBrowserSettings(this));
                    }
                });
        UiTheme.trimLastBottomMargin(setup);

        // Additional profile-scoped tools (omits redundant bottom-dock tabs on bound work profile)
        workspaceSection = UiTheme.settingsSection(this, content, "更多空间与维护", "本机资料");
        workspaceGroup = UiTheme.settingsGroup(this, content);
        UserManager users = getSystemService(UserManager.class);
        if (Build.VERSION.SDK_INT >= 35 && users != null && users.isSystemUser()) {
            UiTheme.settingsRowButton(this, workspaceGroup, "lock", UiTheme.ICON_GRAPHITE,
                    getText(R.string.environment_private_entry), false, this::showPrivateEnvironmentHelp);
        }
        maintenanceButton = UiTheme.settingsRowButton(this, workspaceGroup, "backup", UiTheme.ICON_GRAPHITE,
                getText(R.string.environment_maintenance), false, () -> dockHost.switchTo(WorkspaceNav.TAB_MAINTENANCE));
        boolean openSetupNow = OPEN_SETTINGS.equals(getIntent().getAction());
        showSetup(openSetupNow || (state != null && state.getBoolean("setupVisible")), false);
        if (openSetupNow && pageScroll != null) {
            pageScroll.post(this::scrollToSetup);
        }
    }

    private void createCompactRoutePage() {
        LinearLayout content = UiTheme.scaffold(this, getText(R.string.environment_private_route_title),
                "在当前私密空间独立配置并加密保存双跳节点与固定出口。", true);
        LinearLayout routeCard = UiTheme.card(this, content);
        UiTheme.sectionTitle(this, routeCard, "双跳线路与连通校验");
        message = UiTheme.banner(this, routeCard, getText(R.string.environment_private_route_help),
                UiTheme.Tone.INFO);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        configureButton = UiTheme.button(this, routeCard, getText(R.string.environment_configure_route),
                UiTheme.ButtonStyle.PRIMARY, this::showConfiguration);
        probeButton = UiTheme.button(this, routeCard, getText(R.string.network_check_title),
                UiTheme.ButtonStyle.LIST_ROW, () ->
                        startActivityForResult(new Intent(this, NetworkCheckActivity.class), NETWORK_CHECK_REQUEST));
        UiTheme.trimLastBottomMargin(routeCard);
    }

    private void enterPrivateEnvironment() {
        startActivity(new Intent(this, PrivateEnvironmentActivity.class));
        finish();
    }

    private void showPrivateEnvironmentHelp() {
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.environment_private_entry)
                .setMessage(R.string.environment_private_entry_message)
                .setPositiveButton(R.string.environment_android_settings, (d, which) ->
                        runLocal(() -> startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS))))
                .setNeutralButton(R.string.environment_private_open_home, (d, which) ->
                        runLocal(() -> startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))))
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isFinishing()) return;
        foreground = true;
        if (dockHost != null) dockHost.onResume();
        if (!busy) {
            refresh(null);
            readRouteMode();
            if (!privateSettings && !shortcutMigrationQueued && profile.isBoundWorkProfile()) {
                shortcutMigrationQueued = true;
                Context context = getApplicationContext();
                worker.execute(() -> EnvironmentDetailActivity.migrateLegacyWorkShortcut(context));
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (privateSettings) {
            if (!OPEN_SETTINGS.equals(intent.getAction())) enterPrivateEnvironment();
            return;
        }
        if (OPEN_SETTINGS.equals(intent.getAction())) {
            autoOpenPending = false;
            boolean alreadyOpen = setup != null && setup.getVisibility() == View.VISIBLE;
            showSetup(true, !alreadyOpen);
            if (alreadyOpen && pageScroll != null) pageScroll.post(this::scrollToSetup);
        } else if (!busy && isLauncherIntent(intent)) {
            autoOpenPending = true;
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (setup == null) return;
        state.putBoolean("setupVisible", setup.getVisibility() == View.VISIBLE);
        state.putLong("profileBindingDeadline", profileBindingDeadline);
        state.putString("groupSelection", groupSelection);
        if (!busy) {
            state.putString("routeFailureDetail", routeFailureDetail);
        }
    }

    @Override
    protected void onPause() {
        foreground = false;
        if (dockHost != null) dockHost.onPause();
        autoOpenPending = false;
        if (card != null) card.removeCallbacks(refreshWaitingProfile);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PROVISION_REQUEST) {
            if (result == RESULT_OK) {
                actionDetail = null;
                profileBindingDeadline = SystemClock.elapsedRealtime() + PROFILE_BIND_TIMEOUT_MILLIS;
                refresh(null);
            } else {
                profileBindingDeadline = 0;
                refresh(getString(R.string.environment_provisioning_cancelled));
            }
        } else if (request == VPN_CONSENT_REQUEST) {
            refresh(result == RESULT_OK
                    ? "工作资料 VPN 授权成功。下一步启用断线阻断。"
                    : "工作资料 VPN 授权待完成。");
        } else if (request == NETWORK_CHECK_REQUEST && result == RESULT_OK && data != null) {
            String detail = data.getStringExtra(NetworkCheckActivity.EXTRA_DETAIL);
            routeFailureDetail = data.getBooleanExtra(NetworkCheckActivity.EXTRA_PASSED, false) ? null : detail;
            refresh(detail);
        }
    }

    private void refresh(String detail) {
        if (privateSettings) {
            if (detail != null) message.setText(detail);
            configureButton.setEnabled(!busy && canEditCurrentRoute());
            if (probeButton != null) probeButton.setEnabled(!busy && vpn.hasConfiguration());
            return;
        }
        environmentTitle.setText(environment.name());
        environmentGroup.setText(getString(R.string.environment_app_and_group, environment.group()));
        if (groupSelection != null && !groupSelection.equals(environment.group())) groupSelection = null;
        groupFilter.setText(groupSelection == null ? getText(R.string.environment_all_groups) : groupSelection);
        var workSetup = profile.workProfileSetup();
        boolean bound = workSetup == ProfileGate.WorkProfileSetup.BOUND;
        boolean quiet = workSetup == ProfileGate.WorkProfileSetup.QUIET;
        boolean configured = bound && vpn.hasConfiguration();
        boolean locked = bound && profile.isOwnAlwaysOnLockdownEnabled();
        boolean paused = bound && environmentActions.isTargetPaused();
        boolean target = bound && profile.isTargetLaunchable();
        boolean playAvailable = bound && !target && profile.canOpenWorkPlayStore();
        boolean signInReady = target && profile.isWorkSignInReady();
        boolean mayEnter = workSetup == ProfileGate.WorkProfileSetup.ENTRY_CANDIDATE;
        boolean activationPending = workSetup == ProfileGate.WorkProfileSetup.ACTIVATION_PENDING;
        long bindingTimeRemaining = profileBindingDeadline - SystemClock.elapsedRealtime();
        boolean autoEnterCreatedProfile = foreground && mayEnter && bindingTimeRemaining > 0;
        if (bound || autoEnterCreatedProfile || bindingTimeRemaining <= 0) {
            profileBindingDeadline = 0;
        }
        boolean waitingForWork = profileBindingDeadline != 0;
        boolean mayProvision = !waitingForWork && workSetup == ProfileGate.WorkProfileSetup.CREATE;
        boolean hasSettings = bound || mayProvision;
        launchAvailable = configured && locked && signInReady && routeMode == VpnController.RouteMode.APP;
        boolean runtimeReady = bound && configured && locked && vpn.isVerifiedRouteReady();
        String runtimeFailure = configured && locked ? vpn.runtimeFailure() : null;
        wizardButton.setContentDescription(getText(mayProvision
                ? R.string.environment_new : R.string.environment_wizard_short));
        if (!configured || !locked || routeMode == VpnController.RouteMode.UNREADABLE) {
            routeFailureDetail = null;
        }

        provisionButton.setVisibility(mayProvision ? View.VISIBLE : View.GONE);
        for (Button button : new Button[]{configureButton, consentButton, lockdownButton}) {
            button.setVisibility(bound ? View.VISIBLE : View.GONE);
        }
        installButton.setVisibility(bound && !target && !paused ? View.VISIBLE : View.GONE);
        installButton.setText(playAvailable && configured && locked
                ? R.string.environment_open_play : R.string.work_target_install_requirements);
        boolean needLoginBrowser = bound && target && !paused && !signInReady;
        boolean hasChrome = needLoginBrowser && profile.hasWorkChrome();
        loginBrowserButton.setVisibility(needLoginBrowser ? View.VISIBLE : View.GONE);
        if (needLoginBrowser) {
            loginBrowserButton.setText(hasChrome
                    ? R.string.environment_set_default_browser
                    : configured && locked && profile.canOpenWorkChromeInPlayStore()
                    ? R.string.environment_install_work_chrome : R.string.work_target_install_requirements);
            loginBrowserButton.setEnabled(!busy);
        }
        provisionButton.setEnabled(!busy && mayProvision);
        configureButton.setEnabled(!busy && bound);
        consentButton.setEnabled(!busy && configured && !locked);
        lockdownButton.setEnabled(!busy && configured && !locked);
        UiTheme.setButtonEndIcon(this, consentButton,
                locked ? UiTheme.IconKind.CHECK : UiTheme.IconKind.CHEVRON_RIGHT,
                UiTheme.resolveColor(this, locked ? UiTheme.APPLE_GREEN : UiTheme.INK_MUTED), 15f);
        UiTheme.setButtonEndIcon(this, lockdownButton,
                locked ? UiTheme.IconKind.CHECK : UiTheme.IconKind.CHEVRON_RIGHT,
                UiTheme.resolveColor(this, locked ? UiTheme.APPLE_GREEN : UiTheme.INK_MUTED), 15f);
        installButton.setEnabled(!busy);
        if (setupCard != null) setupCard.setVisibility(hasSettings ? View.VISIBLE : View.GONE);
        settingsButton.setVisibility(hasSettings ? View.VISIBLE : View.GONE);
        settingsButton.setEnabled(!busy);
        if (maintenanceButton != null) {
            // Keep on personal profile (u0) for direct upgrade discovery; avoid dock redundancy on bound work profile
            maintenanceButton.setVisibility(bound ? View.GONE : View.VISIBLE);
            maintenanceButton.setEnabled(!busy);
        }
        UiTheme.syncSettingsDividers(workspaceGroup);
        boolean hasWorkspaceTools = false;
        for (int i = 0; i < workspaceGroup.getChildCount(); i++) {
            View child = workspaceGroup.getChildAt(i);
            if (!"settings-divider".equals(child.getTag()) && child.getVisibility() == View.VISIBLE) {
                hasWorkspaceTools = true;
                break;
            }
        }
        workspaceGroup.setVisibility(hasWorkspaceTools ? View.VISIBLE : View.GONE);
        if (workspaceSection != null) workspaceSection.setVisibility(hasWorkspaceTools ? View.VISIBLE : View.GONE);
        if (!hasSettings) showSetup(false);
        openButton.setEnabled(!busy && !waitingForWork);
        card.setClickable(openButton.isEnabled());
        openButton.setText(paused ? R.string.environment_details
                : quiet ? R.string.environment_android_settings
                : bound && launchAvailable ? R.string.environment_open
                : mayEnter ? R.string.work_setup_open_candidate
                : waitingForWork ? R.string.environment_status_binding
                : activationPending ? R.string.work_setup_retry_activation
                : hasSettings ? R.string.environment_finish_setup : R.string.work_setup_help);
        if (configured && routeSummary != null) routeLabel.setText(routeSummary);
        else routeLabel.setText(configured ? R.string.environment_route_bound
                : mayEnter || quiet ? R.string.environment_route_work_only : R.string.environment_route_missing);
        UiTheme.setRouteTimelineRowLast(routeLabel, !bound);
        if (protectionLabel.getParent() instanceof View) {
            ((View) protectionLabel.getParent()).setVisibility(bound ? View.VISIBLE : View.GONE);
        }
        protectionLabel.setVisibility(bound ? View.VISIBLE : View.GONE);
        protectionLabel.setText(locked ? R.string.environment_lockdown_checked : R.string.environment_lockdown_pending);
        protectionLabel.setTextColor(UiTheme.resolveColor(this, locked ? UiTheme.APPLE_GREEN : UiTheme.WARNING));
        capabilityRow.setVisibility(View.GONE);

        int status;
        int explanation;
        if (busy) {
            status = R.string.environment_status_checking;
            explanation = R.string.status_ready;
        } else if (mayEnter) {
            status = R.string.environment_status_work_available;
            explanation = workSetup.description;
        } else if (quiet) {
            status = R.string.environment_status_work_quiet;
            explanation = R.string.environment_work_quiet_description;
        } else if (waitingForWork) {
            status = R.string.environment_status_binding;
            explanation = R.string.environment_provisioning_result;
        } else if (activationPending) {
            status = R.string.work_setup_retry_activation;
            explanation = workSetup.description;
        } else if (!bound) {
            status = mayProvision ? R.string.environment_status_create : R.string.environment_status_unavailable;
            explanation = workSetup.description;
        } else if (paused) {
            status = R.string.environment_status_target_paused;
            explanation = R.string.environment_target_paused_detail;
        } else if (!configured || routeMode == VpnController.RouteMode.MISSING) {
            status = R.string.environment_status_route_missing;
            explanation = target || playAvailable ? R.string.status_route_missing
                    : R.string.environment_route_missing_play_unavailable;
        } else if (routeMode == VpnController.RouteMode.UNREADABLE) {
            status = R.string.environment_status_route_unreadable;
            explanation = R.string.environment_route_unreadable_description;
        } else if (!locked) {
            status = R.string.environment_status_lockdown;
            explanation = R.string.status_lockdown_missing;
        } else if (ReverificationState.isRequired(this)) {
            status = R.string.environment_status_reverify;
            explanation = R.string.environment_reverify_description;
        } else if (routeMode == null) {
            status = R.string.environment_status_checking;
            explanation = R.string.environment_reading_route_description;
        } else if (!runtimeReady && (runtimeFailure != null || routeFailureDetail != null)) {
            status = R.string.environment_status_check_failed;
            explanation = R.string.status_ready;
        } else if (routeMode == VpnController.RouteMode.PROBE_ONLY) {
            status = R.string.environment_status_probe_only;
            explanation = R.string.status_probe_only;
        } else if (!target) {
            status = R.string.environment_status_app_missing;
            explanation = profile.targetSetupDescription();
        } else if (!signInReady) {
            status = R.string.environment_status_login;
            explanation = R.string.status_sign_in_browser;
        } else if (runtimeReady) {
            status = R.string.environment_status_verified;
            explanation = R.string.status_ready;
        } else {
            status = R.string.environment_status_check_before_open;
            explanation = R.string.status_ready;
        }
        statusLabel.setText(status);
        UiTheme.Tone tone = status == R.string.environment_status_check_failed
                || status == R.string.environment_status_route_unreadable
                ? UiTheme.Tone.DANGER
                : status == R.string.environment_status_unavailable
                || status == R.string.environment_status_work_quiet
                || status == R.string.environment_status_target_paused
                || status == R.string.environment_status_lockdown
                || status == R.string.environment_status_reverify
                ? UiTheme.Tone.WARN
                : status == R.string.environment_status_verified
                ? UiTheme.Tone.OK
                : UiTheme.Tone.INFO;
        UiTheme.applyPillTone(this, statusLabel, tone);

        if (detail != null) actionDetail = detail;
        else if (status != displayedStatus) actionDetail = null;
        displayedStatus = status;
        String diagnostic = detail != null ? detail
                : status == R.string.environment_status_check_failed
                ? (runtimeFailure == null ? routeFailureDetail : runtimeFailure) : actionDetail;
        message.setText(diagnostic == null ? getText(explanation) : diagnostic);
        UiTheme.applyBannerTone(this, message, tone == UiTheme.Tone.OK ? UiTheme.Tone.NEUTRAL : tone);
        UiTheme.trimLastBottomMargin(setup);

        card.removeCallbacks(refreshWaitingProfile);
        if (autoEnterCreatedProfile) {
            runLocal(profile::enterWorkProfile);
        } else if (foreground && waitingForWork) {
            card.postDelayed(refreshWaitingProfile, PROFILE_BIND_INTERVAL_MILLIS);
        }
    }

    private void showGroupFilter() {
        String group = environment.group();
        CharSequence[] values = {getText(R.string.environment_all_groups), group};
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.environment_filter_title)
                .setSingleChoiceItems(values, groupSelection == null ? 0 : 1, (d, selected) -> {
                    groupSelection = selected == 0 ? null : group;
                    d.dismiss();
                    refresh(null);
                }).create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    private void showSetup(boolean expanded) {
        showSetup(expanded, false);
    }

    private void showSetup(boolean expanded, boolean animate) {
        settingsButton.setText(expanded ? R.string.environment_hide_settings : R.string.environment_settings);
        UiTheme.setButtonEndIcon(this, settingsButton,
                expanded ? UiTheme.IconKind.CHEVRON_UP : UiTheme.IconKind.CHEVRON_DOWN,
                UiTheme.resolveColor(this, expanded ? UiTheme.PRIMARY : UiTheme.INK_MUTED), 14.5f);
        if (setupDivider != null) setupDivider.setVisibility(expanded ? View.VISIBLE : View.GONE);
        if (!animate) {
            setup.setVisibility(expanded ? View.VISIBLE : View.GONE);
            setup.setAlpha(1f);
            setup.setTranslationY(0f);
            return;
        }
        if (expanded) {
            TactileMotion.animateExpand(setup, this::scrollToSetup);
        } else {
            TactileMotion.animateCollapse(setup);
        }
    }

    private void scrollToSetup() {
        View target = setupCard != null ? setupCard : setup;
        if (pageScroll != null && target != null && setup != null && setup.getVisibility() == View.VISIBLE) {
            int targetY = Math.max(0, target.getTop() - dp(20));
            if (pageScroll.getScrollY() < targetY) {
                pageScroll.smoothScrollTo(0, targetY);
            }
        }
    }

    private void openEnvironment() {
        if (busy) return;
        switch (profile.workProfileSetup()) {
            case BOUND -> {
                if (environmentActions.isTargetPaused()) {
                    if (dockHost != null) dockHost.switchTo(WorkspaceNav.TAB_DETAIL);
                    else startActivity(new Intent(this, EnvironmentDetailActivity.class));
                } else if (profile.isTargetLaunchable()) {
                    startActivity(new Intent(this, LaunchGateActivity.class));
                } else {
                    showSetup(true, true);
                }
            }
            case ENTRY_CANDIDATE -> runLocal(profile::enterWorkProfile);
            case QUIET -> runLocal(() -> profile.openWorkProfileSettings(this));
            default -> startActivity(new Intent(this, EnvironmentWizardActivity.class));
        }
    }

    private static boolean isLauncherIntent(Intent intent) {
        return intent != null && Intent.ACTION_MAIN.equals(intent.getAction())
                && intent.hasCategory(Intent.CATEGORY_LAUNCHER);
    }

    private void handleEnvironmentEntry() {
        if (!foreground || busy) return;
        if (autoOpenPending) {
            autoOpenPending = false;
            if (profile.isBoundWorkProfile()) openEnvironment();
        }
    }

    private void requestVpnConsent() {
        runLocal(() -> {
            Intent intent = profile.createVpnConsentIntent();
            if (intent == null) {
                refresh("工作资料 VPN 已授权。下一步启用断线阻断。");
            } else {
                startActivityForResult(intent, VPN_CONSENT_REQUEST);
            }
        });
    }

    private void showConfiguration() {
        if (!canEditCurrentRoute()) {
            refresh("请在已绑定且开启的工作资料中配置专用线路。");
            return;
        }
        if (privateSettings) {
            loadClashSettings();
            return;
        }

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.environment_configure_route)
                .setItems(new CharSequence[]{getText(R.string.route_option_clash), getText(R.string.route_option_wireguard)},
                        (d, choice) -> {
                            if (choice == 0) loadClashSettings();
                            else showWireGuardConfiguration();
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    private void loadClashSettings() {
        ClashRoute[] saved = new ClashRoute[1];
        String[] warning = new String[1];
        runInBackground(getString(R.string.route_clash_read_saved), () -> {
            try {
                saved[0] = vpn.savedClashConfiguration();
            } catch (VpnController.Failure unreadable) {
                warning[0] = unreadable.getMessage();
            }
        }, () -> {
            refresh(warning[0]);
            if (!foreground || !canEditCurrentRoute() || warning[0] != null) return;
            if (saved[0] == null) showNewClashRoute();
            else showClashSettings(saved[0]);
        });
    }

    private void showClashSettings(ClashRoute current) {
        LinearLayout fields = routeFields();
        LinearLayout box = UiTheme.insetBox(this, fields);
        addSection(box, R.string.route_clash_entry_section);
        UiTheme.text(this, box, current.entryLabel(), 14.5f, UiTheme.INK);
        UiTheme.divider(this, box);
        addSection(box, R.string.route_clash_exit_section);
        String host = current.exitHost();
        if (host.contains(":")) host = "[" + host + "]";
        TextView exitView = UiTheme.mono(UiTheme.text(this, box, getString(R.string.route_clash_exit_summary, host, current.exitPort()),
                14f, UiTheme.INK));
        UiTheme.trimLastBottomMargin(box);
        showSecureDialog(new AlertDialog.Builder(this)
                .setTitle(R.string.route_option_clash)
                .setView(wrapFields(fields))
                .setNeutralButton(R.string.route_clash_edit_entry, (ignored, which) -> showEditEntry(current))
                .setPositiveButton(R.string.route_clash_edit_exit, (ignored, which) -> showEditExit(current))
                .setNegativeButton(android.R.string.cancel, null)
                .create());
    }

    private LinearLayout routeFields() {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), dp(8), dp(20), dp(8));
        fields.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        return fields;
    }

    private void addSection(LinearLayout fields, int label) {
        TextView title = UiTheme.text(this, fields, getText(label), 13f, UiTheme.PRIMARY_INK);
        title.setAccessibilityHeading(true);
        title.setLetterSpacing(0.02f);
        title.setTypeface(UiTheme.TYPE_SEMIBOLD);
        UiTheme.crisp(title);
    }

    private ScrollView wrapFields(LinearLayout fields) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(fields);
        return scroll;
    }

    private EditText addSubscriptionField(LinearLayout fields) {
        return addField(fields, getString(R.string.route_clash_subscription),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    }

    private ExitFields addExitFields(LinearLayout fields, ClashRoute current) {
        EditText host = addField(fields, getString(R.string.route_clash_host),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText port = addField(fields, getString(R.string.route_clash_port), InputType.TYPE_CLASS_NUMBER);
        EditText username = addField(fields, getString(current == null ? R.string.route_clash_username
                        : R.string.route_clash_username_keep),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText password = addField(fields, getString(current == null ? R.string.route_clash_password
                        : R.string.route_clash_password_keep),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText expected = addField(fields, getString(current == null ? R.string.route_clash_expected_ip
                        : R.string.route_clash_expected_ip_keep),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (current != null) {
            host.setText(current.exitHost());
            port.setText(String.format(Locale.ROOT, "%d", current.exitPort()));
        }
        return new ExitFields(host, port, username, password, expected);
    }

    private void showNewClashRoute() {
        LinearLayout fields = routeFields();
        addSection(fields, R.string.route_clash_entry_section);
        EditText subscription = addSubscriptionField(fields);
        addSection(fields, R.string.route_clash_exit_section);
        ExitFields exit = addExitFields(fields, null);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.route_option_clash)
                .setView(wrapFields(fields))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.route_clash_choose_node, (ignored, which) -> {
                    ExitInput input = exit.read();
                    chooseClashNode(subscription.getText().toString(), node -> ClashRoute.create(node,
                            input.host(), input.port(), input.username(), input.password(), input.expected()));
                })
                .create();
        dialog.setOnDismissListener(ignored -> {
            subscription.getText().clear();
            exit.clear();
        });
        showSecureDialog(dialog);
    }

    private void showEditEntry(ClashRoute current) {
        LinearLayout fields = routeFields();
        EditText subscription = addSubscriptionField(fields);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(R.string.route_clash_edit_entry)
                .setView(wrapFields(fields))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.route_clash_choose_node, (ignored, which) ->
                        chooseClashNode(subscription.getText().toString(), current::withEntry));
        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(ignored -> subscription.getText().clear());
        showSecureDialog(dialog);
    }

    private void showEditExit(ClashRoute current) {
        LinearLayout fields = routeFields();
        ExitFields exit = addExitFields(fields, current);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.route_clash_edit_exit)
                .setView(wrapFields(fields))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.route_clash_save_exit, (ignored, which) -> {
                    ExitInput input = exit.read();
                    saveClashRoute(() -> {
                        synchronized (vpn) {
                            vpn.saveClashConfiguration(current.withExit(input.host(), input.port(),
                                    input.username(), input.password(), input.expected()));
                        }
                    });
                })
                .create();
        dialog.setOnDismissListener(ignored -> exit.clear());
        showSecureDialog(dialog);
    }

    private void showSecureDialog(AlertDialog dialog) {
        if (dialog.getWindow() != null) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    private void chooseClashNode(String subscription, NodeRoute selection) {
        List<ClashRoute.Node> choices = new ArrayList<>();
        runInBackground(getString(R.string.route_clash_reading),
                () -> choices.addAll(ClashRoute.fetchNodes(subscription)),
                () -> showClashNodeChoices(choices, node -> saveClashRoute(() ->
                        vpn.saveClashConfiguration(selection.build(node)))));
    }

    private void showClashNodeChoices(List<ClashRoute.Node> choices, Consumer<ClashRoute.Node> select) {
        refresh(getString(R.string.route_clash_select_node));
        if (!foreground || !canEditCurrentRoute()) return;
        CharSequence[] labels = choices.stream().map(ClashRoute.Node::label).toArray(CharSequence[]::new);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.route_clash_select_node)
                .setItems(labels, (ignored, index) -> select.accept(choices.get(index)))
                .setNegativeButton(android.R.string.cancel, (ignored, index) -> {
                    actionDetail = null;
                    refresh(null);
                })
                .create();
        showSecureDialog(dialog);
    }

    private void saveClashRoute(VpnWork save) {
        runInBackground(getString(R.string.route_clash_saving), save, () -> {
            routeFailureDetail = null;
            onRouteSaved(false);
        });
    }

    private void onRouteSaved(boolean testMode) {
        routeMode = testMode ? VpnController.RouteMode.PROBE_ONLY : VpnController.RouteMode.APP;
        refresh(privateSettings ? getString(R.string.environment_private_route_saved) : profile.isOwnAlwaysOnLockdownEnabled()
                ? "线路已更新。请运行网络环境检测。"
                : "线路已在本机保存。请授权工作资料 VPN。");
        readRouteMode();
    }

    private void showWireGuardConfiguration() {
        LinearLayout fields = routeFields();
        EditText tunnel = addField(fields, "本机 WireGuard 配置",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        tunnel.setMinLines(4);
        tunnel.setMaxLines(7);
        EditText endpoint = addField(fields, "受控 HTTPS 探针地址",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText egress = addField(fields, "预期出口 IP 地址",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        CheckBox probeOnly = new CheckBox(this);
        probeOnly.setText("仅探针测试环境");
        probeOnly.setChecked(true);
        UiTheme.styleCheckBox(probeOnly);
        fields.addView(probeOnly);
        UiTheme.text(this, fields, "仅在完成真实线路验收后取消勾选。配置保存在本机。", 12.5f, UiTheme.INK_MUTED);
        ScrollView form = new ScrollView(this);
        form.addView(fields);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("专用线路")
                .setView(form)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存在本机", (ignored, which) -> {
                    String wireGuard = tunnel.getText().toString();
                    String probeUrl = endpoint.getText().toString();
                    String egressIp = egress.getText().toString();
                    boolean testMode = probeOnly.isChecked();
                    routeFailureDetail = null;
                    runInBackground("正在校验线路配置…",
                            () -> vpn.saveConfiguration(wireGuard, probeUrl, egressIp, testMode),
                            () -> onRouteSaved(testMode));
                }).create();
        dialog.setOnDismissListener(ignored -> {
            tunnel.getText().clear();
            endpoint.getText().clear();
            egress.getText().clear();
        });
        showSecureDialog(dialog);
    }

    private boolean canEditCurrentRoute() {
        return profile.isRouteProfile();
    }

    private void readRouteMode() {
        if (!canEditCurrentRoute() || !vpn.hasConfiguration()) {
            routeMode = VpnController.RouteMode.MISSING;
            routeSummary = null;
            refresh(null);
            handleEnvironmentEntry();
            return;
        }
        worker.execute(() -> {
            VpnController.RouteMode saved = vpn.routeMode();
            String summary = summarizeRoute();
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                routeMode = saved;
                routeSummary = summary;
                refresh(null);
                handleEnvironmentEntry();
            });
        });
    }

    private String summarizeRoute() {
        try {
            ClashRoute route = vpn.savedClashConfiguration();
            if (route == null) return null;
            String address = route.expectedEgress.getHostAddress();
            int point = address.lastIndexOf('.');
            String masked = point >= 0 && point + 1 < address.length()
                    ? "*." + address.substring(point + 1) : "IPv6";
            return route.entryLabel() + " \u2192 SOCKS5 · 出口\u00A0" + masked;
        } catch (VpnController.Failure unreadable) {
            return null;
        }
    }

    private void runLocal(Runnable operation) {
        try {
            operation.run();
        } catch (IllegalStateException blocked) {
            refresh(blocked.getMessage());
        } catch (RuntimeException unavailable) {
            refresh("当前工作资料无法完成此操作。");
        }
    }

    private void runInBackground(String progress, VpnWork operation, Runnable success) {
        if (busy) return;
        busy = true;
        refresh(progress);
        worker.execute(() -> {
            String failure = null;
            try {
                operation.run();
            } catch (VpnController.Failure blocked) {
                failure = blocked.getMessage();
            } catch (RuntimeException unavailable) {
                failure = "当前资料的线路暂不可用。";
            }
            String detail = failure;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                busy = false;
                if (detail == null) success.run();
                else refresh(detail);
            });
        });
    }

    private EditText addField(LinearLayout form, String hint, int type) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setInputType(type);
        field.setSaveEnabled(false);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        UiTheme.addLabeledInput(this, form, hint, field);
        return field;
    }

    private int dp(float dp) {
        return UiTheme.dp(this, dp);
    }

    private record ExitInput(String host, String port, String username, String password, String expected) {}

    private record ExitFields(EditText host, EditText port, EditText username, EditText password, EditText expected) {
        ExitInput read() {
            return new ExitInput(host.getText().toString(), port.getText().toString(), username.getText().toString(),
                    password.getText().toString(), expected.getText().toString());
        }

        void clear() {
            for (EditText field : new EditText[]{host, port, username, password, expected}) field.getText().clear();
        }
    }

    @FunctionalInterface
    private interface NodeRoute {
        ClashRoute build(ClashRoute.Node node) throws VpnController.Failure;
    }

    @FunctionalInterface
    private interface VpnWork {
        void run() throws VpnController.Failure;
    }
}

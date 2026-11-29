package org.fingerprintphone.mvp;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.VpnService;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The app manages one independently configured environment in its current private profile. */
public final class PrivateEnvironmentActivity extends ProductPage {
    private static final int REQUEST_VPN_CONSENT = 1;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private EnvironmentStore metadata;
    private ProfileGate profile;
    private VpnController vpn;
    private int pendingOperation;
    private CharSequence feedback;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!PrivateProfileAccess.isEnabled(this)) return;
        metadata = new EnvironmentStore(this);
        profile = new ProfileGate(this);
        vpn = ((FingerprintApplication) getApplication()).vpnController();
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private boolean inPrivateEnvironment() {
        return metadata != null && PrivateProfileAccess.isEnabled(this);
    }

    private void render() {
        LinearLayout content = page(getText(R.string.private_environment_title),
                "Android 私密空间独立环境 · 本资料自有 Keystore 与双跳锁定", !isTaskRoot());
        if (!inPrivateEnvironment()) {
            UiTheme.banner(this, card(content), getText(R.string.private_environment_unavailable), UiTheme.Tone.WARN);
            return;
        }

        boolean configured = vpn.hasConfiguration();
        boolean lockdown = vpn.isEnvironmentLockdownEnabled();
        boolean needsReview = configured && ReverificationState.isRequired(this);
        boolean verified = configured && lockdown && !needsReview && vpn.isVerifiedRouteReady();
        boolean busy = pendingOperation != 0;

        // Identity Card (quiet featured surface + soft tonal emblem)
        LinearLayout identity = UiTheme.heroGlassCard(this, content);
        LinearLayout idRow = new LinearLayout(this);
        idRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams irp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        irp.bottomMargin = dp(8);
        identity.addView(idRow, irp);

        View avatar = UiTheme.environmentEmblem(this, "lock", UiTheme.APPLE_GREEN, 44, 14);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(dp(44), dp(44));
        ap.setMarginEnd(dp(12));
        idRow.addView(avatar, ap);

        LinearLayout nameCol = new LinearLayout(this);
        nameCol.setOrientation(LinearLayout.VERTICAL);
        idRow.addView(nameCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView nameHeading = UiTheme.cardHeading(this, metadata.name(), 18f, INK);
        nameHeading.setTypeface(UiTheme.TYPE_DISPLAY);
        nameHeading.setAccessibilityHeading(true);
        nameCol.addView(nameHeading);
        TextView groupRow = new TextView(this);
        groupRow.setText(getString(R.string.private_environment_group_row, metadata.group()));
        groupRow.setTextSize(12.5f);
        groupRow.setTextColor(UiTheme.inkSecondary(this));
        UiTheme.crisp(groupRow);
        LinearLayout.LayoutParams grpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        grpLp.topMargin = dp(3);
        nameCol.addView(groupRow, grpLp);

        idRow.addView(UiTheme.pill(this, verified ? "出口已核" : (needsReview ? "待重验" : "独立空间"),
                verified ? UiTheme.Tone.OK : (needsReview ? UiTheme.Tone.WARN : UiTheme.Tone.NEUTRAL)));

        text(identity, getText(R.string.private_environment_local_scope), 12.5f, MUTED);
        UiTheme.divider(this, identity);
        listAction(identity, getText(R.string.private_environment_edit), this::editIdentity).setEnabled(!busy);
        UiTheme.trimLastBottomMargin(identity);

        // Route Protection Card
        LinearLayout protection = card(content);
        heading(protection, getText(R.string.private_environment_protection_title));

        LinearLayout statusBox = inset(protection);
        int routeState = !configured ? R.string.private_environment_route_missing
                : verified ? R.string.private_environment_route_verified
                : needsReview ? R.string.private_environment_route_needs_review
                : R.string.private_environment_route_unverified;
        TextView routeView = text(statusBox, getText(routeState), 13.5f, verified ? UiTheme.APPLE_GREEN : INK);
        routeView.setTypeface(UiTheme.TYPE_SEMIBOLD);
        int lockdownState = lockdown ? R.string.private_environment_lockdown_enabled
                : !configured || needsReview ? R.string.private_environment_lockdown_first_review
                : R.string.private_environment_lockdown_unverified;
        TextView lockView = text(statusBox, getText(lockdownState), 13.5f, lockdown ? UiTheme.APPLE_GREEN : WARNING);
        lockView.setTypeface(UiTheme.TYPE_SEMIBOLD);
        UiTheme.trimLastBottomMargin(statusBox);

        text(protection, getText(R.string.private_environment_manual_steps), 12, MUTED);

        TextView message = UiTheme.banner(this, protection, busy ? getText(pendingOperation)
                : feedback == null ? "" : feedback, busy ? UiTheme.Tone.INFO : UiTheme.Tone.OK);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        message.setVisibility(message.length() == 0 ? View.GONE : View.VISIBLE);
        String failure = vpn.runtimeFailure();
        if (!busy && failure != null && !failure.contentEquals(message.getText())) {
            UiTheme.banner(this, protection, failure, UiTheme.Tone.WARN);
        }

        Button reviewBtn = action(protection, getText(R.string.private_environment_review),
                needsReview, this::reviewRoute);
        if (!needsReview) {
            UiTheme.styleButton(this, reviewBtn, UiTheme.ButtonStyle.TONAL, 999);
        }
        reviewBtn.setEnabled(configured && !busy);
        listAction(protection, getText(R.string.private_environment_route_settings),
                () -> open(MainActivity.settingsIntent(this))).setEnabled(!busy);
        listAction(protection, getText(R.string.private_environment_check),
                () -> open(new Intent(this, NetworkCheckActivity.class))).setEnabled(configured && !busy);
        listAction(protection, getText(R.string.private_environment_vpn_consent),
                this::requestVpnConsent).setEnabled(!busy);
        externalAction(protection, getText(R.string.private_environment_vpn_settings),
                () -> open(new Intent(Settings.ACTION_VPN_SETTINGS)));
        UiTheme.trimLastBottomMargin(protection);

        // Official Apps Card
        LinearLayout apps = card(content);
        heading(apps, getText(R.string.private_environment_apps));
        boolean target = profile.isTargetLaunchable();
        text(apps, getText(target ? R.string.private_environment_target_available
                : R.string.private_environment_target_unverified), 13, target ? ACCENT : MUTED);
        action(apps, getText(R.string.private_environment_launch), true,
                () -> open(new Intent(this, LaunchGateActivity.class))).setEnabled(target && !busy);
        listAction(apps, getText(R.string.private_environment_play),
                () -> open(LaunchGateActivity.playIntent(this))).setEnabled(profile.canOpenWorkPlayStore() && !busy);
        if (!profile.hasWorkChrome()) {
            listAction(apps, getText(R.string.private_environment_chrome),
                    () -> open(LaunchGateActivity.chromeIntent(this)))
                    .setEnabled(profile.canOpenWorkChromeInPlayStore() && !busy);
        } else if (!profile.isDefaultBrowserChrome()) {
            externalAction(apps, getText(R.string.private_environment_default_browser), () -> {
                try {
                    profile.openPrivateDefaultAppsSettings(this);
                } catch (IllegalStateException unavailable) {
                    feedback = unavailable.getMessage();
                    render();
                }
            }).setEnabled(!busy);
        }
        UiTheme.trimLastBottomMargin(apps);

        // Maintenance & Reset Card
        LinearLayout maint = card(content);
        heading(maint, "维护与安全重置");
        listAction(maint, getText(R.string.environment_maintenance),
                () -> open(new Intent(this, EnvironmentMaintenanceActivity.class))).setEnabled(!busy);
        Button reset = dangerListAction(maint, getText(R.string.private_environment_reset), this::confirmReset);
        reset.setEnabled(!busy);
        UiTheme.trimLastBottomMargin(maint);
    }

    private void editIdentity() {
        if (!inPrivateEnvironment() || pendingOperation != 0) return;
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), dp(8), dp(20), dp(4));
        EditText name = identityField(fields, R.string.private_environment_name, metadata.name(), 96);
        EditText group = identityField(fields, R.string.private_environment_group, metadata.group(), 48);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.private_environment_edit)
                .setView(fields)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.private_environment_save, null)
                .create();
        dialog.setOnShowListener(ignored -> {
            UiTheme.tintDialogButtons(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
                if (!inPrivateEnvironment()) {
                    dialog.dismiss();
                    render();
                    return;
                }
                try {
                    if (!metadata.saveIdentity(name.getText().toString(), group.getText().toString())) {
                        group.setError(getText(R.string.private_environment_save_failed));
                        TactileMotion.shakeError(group);
                        return;
                    }
                } catch (IllegalArgumentException invalid) {
                    group.setError(getText(R.string.private_environment_identity_invalid));
                    TactileMotion.shakeError(group);
                    return;
                }
                dialog.dismiss();
                report(R.string.private_environment_identity_saved);
            });
        });
        dialog.show();
    }

    @SuppressWarnings("deprecation")
    private void requestVpnConsent() {
        if (!inPrivateEnvironment()) return;
        try {
            Intent request = VpnService.prepare(this);
            if (request == null) {
                report(R.string.private_environment_consent_granted);
            } else {
                startActivityForResult(request, REQUEST_VPN_CONSENT);
            }
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            report(R.string.private_environment_consent_error);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQUEST_VPN_CONSENT && inPrivateEnvironment()) {
            report(result == RESULT_OK ? R.string.private_environment_consent_granted
                    : R.string.private_environment_consent_pending);
        }
    }

    private void reviewRoute() {
        runOperation(R.string.private_environment_review_running, R.string.private_environment_review_failed, () -> {
            vpn.confirmRouteAfterReview();
            return getText(R.string.private_environment_review_done);
        });
    }

    private void confirmReset() {
        if (!inPrivateEnvironment() || pendingOperation != 0) return;
        String expectedName = metadata.name();
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), dp(8), dp(20), dp(4));
        EditText confirmation = identityField(fields, R.string.private_environment_reset_type_name, "", 96, true);
        confirmation.setHint(expectedName);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.private_environment_reset)
                .setMessage(R.string.private_environment_reset_scope)
                .setView(fields)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.private_environment_reset_confirm, null)
                .create();
        dialog.setOnShowListener(ignored -> {
            UiTheme.styleDialog(dialog, true);
            UiTheme.bindDangerConfirmation(dialog, confirmation, expectedName);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
                if (!inPrivateEnvironment() || pendingOperation != 0) {
                    dialog.dismiss();
                    return;
                }
                if (!expectedName.equals(metadata.name())
                        || !expectedName.equals(confirmation.getText().toString())) {
                    confirmation.setError(getText(R.string.private_environment_reset_name_mismatch));
                    TactileMotion.shakeError(confirmation);
                    return;
                }
                dialog.dismiss();
                resetEnvironment();
            });
        });
        dialog.show();
    }

    private void resetEnvironment() {
        runOperation(R.string.private_environment_reset_running, R.string.private_environment_reset_failed, () -> {
            synchronized (vpn) {
                vpn.resetPrivateEnvironmentRoute();
                try {
                    if (metadata.resetPrivateMetadata()) return getText(R.string.private_environment_reset_done);
                } catch (RuntimeException unavailable) {
                    // The controller has already cleared the route and withdrawn forwarding.
                }
                return getText(R.string.private_environment_reset_partial);
            }
        });
    }

    private void runOperation(int progress, int fallback, EnvironmentOperation operation) {
        if (pendingOperation != 0 || !inPrivateEnvironment()) return;
        pendingOperation = progress;
        feedback = null;
        render();
        worker.execute(() -> {
            CharSequence result;
            try {
                result = operation.run();
            } catch (VpnController.Failure blocked) {
                result = blocked.getMessage();
            } catch (RuntimeException | LinkageError unavailable) {
                result = getText(fallback);
            }
            CharSequence message = result;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                pendingOperation = 0;
                feedback = message;
                render();
            });
        });
    }

    @FunctionalInterface
    private interface EnvironmentOperation {
        CharSequence run() throws VpnController.Failure;
    }

    private void open(Intent intent) {
        if (!inPrivateEnvironment()) return;
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            report(R.string.private_environment_activity_unavailable);
        }
    }

    private void report(int resource) {
        feedback = getText(resource);
        render();
    }

    private void heading(LinearLayout container, CharSequence title) {
        UiTheme.sectionTitle(this, container, title);
    }

    private EditText identityField(LinearLayout fields, int label, String value, int maxUnits) {
        return identityField(fields, label, value, maxUnits, false);
    }

    private EditText identityField(LinearLayout fields, int label, String value, int maxUnits, boolean dangerFocus) {
        text(fields, getText(label), 13, MUTED);
        EditText field = new EditText(this);
        field.setContentDescription(getText(label));
        field.setInputType(InputType.TYPE_CLASS_TEXT);
        field.setSingleLine(true);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxUnits)});
        field.setText(value);
        UiTheme.addInput(this, fields, field, dangerFocus);
        return field;
    }
}

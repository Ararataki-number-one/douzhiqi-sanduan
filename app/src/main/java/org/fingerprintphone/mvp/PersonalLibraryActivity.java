package org.fingerprintphone.mvp;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Tab 2 (线路) when top-level in Dock, or child modal resource manager from the route editor. */
public final class PersonalLibraryActivity extends ProductPage {
    private static final String EXITS = "personalLibraryExits";
    private static final String FILE_NAME = "personalLibraryFileName";
    private static final String FILE_ROW = "personalLibraryFileRow";
    private static final String FILE_REVISION = "personalLibraryFileRevision";
    private static final int PICK_SUBSCRIPTION = 1;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private PersonalNetworkLibrary library;
    private VpnController vpn;
    private WorkspaceNav.DockHost dockHost;
    private boolean topLevel;
    private PersonalNetworkLibrary.Snapshot snapshot;
    private ActiveRouteSummary activeRoute;
    private LinearLayout activeRouteHost;
    private TextView status;
    private LinearLayout items;
    private Button add;
    private boolean exitPage;
    private boolean busy;
    private FileRequest pendingFile;

    private record ActiveRouteSummary(String subscription, String entry, String exit, String server) {}

    static Intent entriesIntent(Context context) {
        return new Intent(context, PersonalLibraryActivity.class);
    }

    static Intent exitsIntent(Context context) {
        return entriesIntent(context).putExtra(EXITS, true);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!PersonalRouteAccess.isAvailable(this)) { finish(); return; }
        topLevel = WorkspaceNav.isTopLevelWorkspace(this);
        if (topLevel) WorkspaceNav.configureTabTransitions(this);
        library = new PersonalNetworkLibrary(this);
        vpn = ((FingerprintApplication) getApplication()).vpnController();
        exitPage = state != null ? state.getBoolean(EXITS, false) : getIntent().getBooleanExtra(EXITS, false);
        if (!exitPage && state != null && state.getString(FILE_NAME) != null) {
            pendingFile = new FileRequest(state.getString(FILE_ROW), state.getString(FILE_REVISION),
                    state.getString(FILE_NAME));
        }

        LinearLayout content;
        if (topLevel) {
            UiTheme.DockScaffold scaffold = UiTheme.scaffoldWithDock(this, "线路管理",
                    "配置当前双跳线路，管理入口订阅与固定 SOCKS5 出口。", false);
            dockHost = new WorkspaceNav.DockHost(this, scaffold, WorkspaceNav.TAB_ROUTES);
            content = scaffold.content;
            activeRouteHost = new LinearLayout(this);
            activeRouteHost.setOrientation(LinearLayout.VERTICAL);
            content.addView(activeRouteHost, new LinearLayout.LayoutParams(-1, -2));
        } else {
            content = page(getText(exitPage ? R.string.personal_library_exits : R.string.personal_library_entries),
                    exitPage ? "集中管理可复用的固定 SOCKS5 出口服务器。" : "导入或刷新 Clash 订阅与本地节点配置。", true);
        }

        // In-place switcher between 入口订阅 and 固定出口
        String[] segments = {getString(R.string.personal_library_entries), getString(R.string.personal_library_exits)};
        LinearLayout segBar = UiTheme.createSegmentedBar(this, content, segments, exitPage ? 1 : 0,
                new Button[2], next -> {
                    boolean wantExits = next == 1;
                    if (wantExits == exitPage || pendingFile != null) return;
                    exitPage = wantExits;
                    setNotice(null);
                    render();
                });
        LinearLayout.LayoutParams segLp = (LinearLayout.LayoutParams) segBar.getLayoutParams();
        segLp.topMargin = 0;
        segLp.bottomMargin = dp(10);
        segBar.setLayoutParams(segLp);

        add = action(content, getText(exitPage ? R.string.personal_library_add_exit : R.string.personal_library_add_entry),
                true, () -> { if (!busy && pendingFile == null) { if (exitPage) editExit(null); else editEntry(null); } });
        ((LinearLayout.LayoutParams) add.getLayoutParams()).bottomMargin = dp(10);
        status = UiTheme.banner(this, content, "", UiTheme.Tone.NEUTRAL);
        status.setVisibility(View.GONE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        content.addView(items, new LinearLayout.LayoutParams(-1, -2));
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        if (dockHost != null) dockHost.onResume();
        if (library != null && pendingFile == null) reload();
    }

    @Override protected void onPause() {
        if (dockHost != null) dockHost.onPause();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(EXITS, exitPage);
        if (pendingFile != null) {
            state.putString(FILE_NAME, pendingFile.name());
            state.putString(FILE_ROW, pendingFile.id());
            state.putString(FILE_REVISION, pendingFile.revision());
        }
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override public void finish() {
        super.finish();
        if (dockHost != null) WorkspaceNav.applyLegacyTabTransition(this);
    }

    private void reload() {
        submit(R.string.personal_library_loading, () -> {
            try {
                library.importLegacyRoute();
            } catch (VpnController.Failure unavailable) {
                return new Notice(unavailable.getMessage(), UiTheme.Tone.WARN);
            }
            return null;
        });
    }

    private ActiveRouteSummary readActiveRoute() {
        if (!topLevel || vpn == null) return null;
        try {
            var saved = vpn.personalRouteForEdit();
            ClashRoute applied = saved.route();
            if (applied == null) return null;
            var binding = saved.binding();
            return new ActiveRouteSummary(
                    binding == null ? "原有入口订阅" : binding.subscriptionName(),
                    applied.entryLabel(),
                    binding == null ? "SOCKS5" : binding.fixedExitName(),
                    PersonalEnvironmentEditorActivity.address(applied.exitHost(), applied.exitPort()));
        } catch (VpnController.Failure | RuntimeException ignored) {
            return null;
        }
    }

    private void renderActiveRoute() {
        if (activeRouteHost == null) return;
        activeRouteHost.removeAllViews();
        LinearLayout current = card(activeRouteHost);
        UiTheme.sectionTitle(this, current, "当前双跳线路");
        if (activeRoute == null) {
            text(current, "尚未绑定入口节点与固定 SOCKS5 出口。", 13.5f, MUTED);
        } else {
            UiTheme.kvRow(this, current, "入口订阅", activeRoute.subscription(), true);
            UiTheme.kvRow(this, current, "入口节点", activeRoute.entry(), true);
            UiTheme.tabular(UiTheme.kvRow(this, current, "固定出口",
                    activeRoute.exit() + " · " + activeRoute.server(), false));
        }
        action(current, getText(R.string.personal_environment_edit), activeRoute == null, () ->
                startActivity(new Intent(this, PersonalEnvironmentEditorActivity.class)))
                .setEnabled(!busy && pendingFile == null);
        UiTheme.trimLastBottomMargin(current);
    }

    private void render() {
        renderActiveRoute();
        add.setText(getText(exitPage ? R.string.personal_library_add_exit : R.string.personal_library_add_entry));
        add.setEnabled(!busy && pendingFile == null && snapshot != null);
        items.removeAllViews();
        if (snapshot == null) {
            if (!busy && pendingFile == null) listAction(items, getText(R.string.personal_library_retry), this::reload);
            return;
        }
        if (exitPage) {
            if (snapshot.exits().isEmpty()) empty(R.string.personal_library_no_exits);
            for (PersonalNetworkLibrary.FixedExit row : snapshot.exits()) {
                String host = row.host().contains(":") ? "[" + row.host() + "]" : row.host();
                String detail = getString(R.string.personal_library_exit_detail, host, row.port(),
                        getString(row.hasAuthentication() ? R.string.personal_library_auth_set : R.string.personal_library_no_auth));
                row(row.name(), detail, R.string.personal_library_edit, () -> editExit(row));
            }
        } else {
            if (snapshot.subscriptions().isEmpty()) empty(R.string.personal_library_no_entries);
            for (PersonalNetworkLibrary.Subscription row : snapshot.subscriptions()) {
                int source = switch (row.source()) {
                    case HTTPS -> R.string.personal_library_source_https;
                    case FILE -> R.string.personal_library_source_file;
                    case LEGACY -> R.string.personal_library_source_legacy;
                };
                row(row.name(), getString(R.string.personal_library_entry_detail, getString(source), row.nodes().size()),
                        R.string.personal_library_entry_actions, () -> entryActions(row));
            }
        }
    }

    private void empty(int label) {
        LinearLayout item = card(items);
        text(item, getText(label), 14, MUTED);
        UiTheme.trimLastBottomMargin(item);
    }

    private void row(String title, String detail, int actionLabel, Runnable callback) {
        LinearLayout item = card(items);
        UiTheme.sectionTitle(this, item, title);
        UiTheme.tabular(text(item, detail, 13, MUTED));
        Button edit = listAction(item, getText(actionLabel), callback);
        edit.setEnabled(!busy && pendingFile == null);
        edit.setContentDescription(getString(R.string.personal_library_row_action, getString(actionLabel), title));
        UiTheme.trimLastBottomMargin(item);
    }

    private void entryActions(PersonalNetworkLibrary.Subscription row) {
        List<CharSequence> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(getText(R.string.personal_library_edit_entry));
        actions.add(() -> editEntry(row));
        if (row.source() == PersonalNetworkLibrary.Source.HTTPS) {
            labels.add(getText(R.string.personal_library_refresh_link));
            actions.add(() -> submit(R.string.personal_library_fetching, () -> {
                library.refreshLink(row);
                return success(R.string.personal_library_saved_entry);
            }));
        }
        labels.add(getText(R.string.personal_library_update_file));
        actions.add(() -> pickFile(new FileRequest(row.id(), row.revision(), row.name())));
        labels.add(getText(R.string.personal_library_delete_entry));
        actions.add(() -> confirmDelete(row.name(), () -> library.deleteSubscription(row)));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(row.name())
                .setItems(labels.toArray(CharSequence[]::new), (ignored, which) -> actions.get(which).run())
                .setNegativeButton(android.R.string.cancel, null).create();
        show(dialog);
    }

    private void editEntry(PersonalNetworkLibrary.Subscription previous) {
        LinearLayout fields = fields();
        EditText name = field(fields, R.string.personal_library_subscription_name,
                previous == null ? "" : previous.name(), InputType.TYPE_CLASS_TEXT);
        EditText link = field(fields, previous == null ? R.string.personal_library_link : R.string.personal_library_new_link,
                "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(previous == null ? R.string.personal_library_add_entry : R.string.personal_library_edit_entry)
                .setView(scroll(fields)).setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.personal_library_pick_file, null)
                .setPositiveButton(R.string.personal_library_save_entry, null).create();
        dialog.setOnShowListener(ignored -> {
            UiTheme.tintDialogButtons(dialog);
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
                String title = name.getText().toString().trim();
                if (!checkName(name, title)) return;
                dialog.dismiss();
                pickFile(new FileRequest(previous == null ? null : previous.id(),
                        previous == null ? null : previous.revision(), title));
            });
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                String title = name.getText().toString().trim(), input = link.getText().toString();
                if (!checkName(name, title)) return;
                if (input.isBlank() && previous == null) {
                    link.setError(getString(R.string.personal_library_choose_source));
                    TactileMotion.shakeError(link);
                    return;
                }
                dialog.dismiss();
                submit(input.isBlank() ? R.string.personal_library_saving : R.string.personal_library_fetching, () -> {
                    library.saveLink(previous, title, input);
                    return success(R.string.personal_library_saved_entry);
                });
            });
        });
        dialog.setOnDismissListener(ignored -> link.getText().clear());
        showSecure(dialog);
    }

    private void editExit(PersonalNetworkLibrary.FixedExit previous) {
        LinearLayout fields = fields();
        EditText name = field(fields, R.string.personal_library_exit_name,
                previous == null ? "" : previous.name(), InputType.TYPE_CLASS_TEXT);
        EditText host = field(fields, R.string.personal_library_exit_host,
                previous == null ? "" : previous.host(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText port = field(fields, R.string.personal_library_exit_port,
                previous == null ? "" : Integer.toString(previous.port()), InputType.TYPE_CLASS_NUMBER);
        boolean hasAuth = previous != null && previous.hasAuthentication();
        EditText username = field(fields, hasAuth ? R.string.personal_library_username_keep : R.string.personal_library_username,
                "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText password = field(fields, hasAuth ? R.string.personal_library_password_keep : R.string.personal_library_password,
                "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        CheckBox clear = new CheckBox(this);
        if (hasAuth) {
            clear.setText(R.string.personal_library_clear_auth);
            UiTheme.styleCheckBox(clear);
            clear.setMinHeight(dp(48));
            clear.setSaveEnabled(false);
            clear.setOnCheckedChangeListener((button, checked) -> {
                username.setEnabled(!checked);
                password.setEnabled(!checked);
            });
            fields.addView(clear);
        }
        EditText expected = field(fields, R.string.personal_library_expected_ip,
                previous == null ? "" : previous.expectedIp(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(previous == null ? R.string.personal_library_add_exit : R.string.personal_library_edit_exit)
                .setView(scroll(fields)).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.personal_library_save_exit, null);
        if (previous != null) builder.setNeutralButton(R.string.personal_library_delete_exit,
                (dialog, which) -> confirmDelete(previous.name(), () -> library.deleteExit(previous)));
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> {
            UiTheme.tintDialogButtons(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                String title = name.getText().toString().trim();
                if (!checkName(name, title)) return;
                String address = host.getText().toString(), number = port.getText().toString();
                if (address.isBlank() || number.isBlank()) {
                    EditText bad = address.isBlank() ? host : port;
                    bad.setError(getString(R.string.personal_library_host_port_required));
                    TactileMotion.shakeError(bad);
                    return;
                }
                String user = username.getText().toString(), secret = password.getText().toString();
                String ip = expected.getText().toString();
                boolean clearAuth = clear.isChecked();
                dialog.dismiss();
                submit(R.string.personal_library_saving, () -> {
                    library.saveExit(previous, title, address, number, user, secret, ip, clearAuth);
                    return success(R.string.personal_library_saved_exit);
                });
            });
        });
        dialog.setOnDismissListener(ignored -> { username.getText().clear(); password.getText().clear(); });
        showSecure(dialog);
    }

    private void confirmDelete(String name, Deletion operation) {
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.personal_library_delete)
                .setMessage(getString(R.string.personal_library_confirm_delete, name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.personal_library_delete, (ignored, which) ->
                        submit(R.string.personal_library_saving, () -> {
                            operation.run();
                            return success(R.string.personal_library_deleted);
                        })).create();
        dialog.setOnShowListener(ignored -> UiTheme.styleDialog(dialog, true));
        dialog.show();
    }

    private void pickFile(FileRequest request) {
        if (busy || exitPage || pendingFile != null) return;
        pendingFile = request;
        try {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY, true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(picker, PICK_SUBSCRIPTION);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            pendingFile = null;
            setNotice(new Notice(getString(R.string.personal_entry_file_picker_unavailable), UiTheme.Tone.WARN));
        }
        render();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_SUBSCRIPTION || exitPage || pendingFile == null || isFinishing()) return;
        FileRequest request = pendingFile;
        pendingFile = null;
        if (resultCode != RESULT_OK) {
            render();
            return;
        }
        Uri uri = data == null ? null : data.getData();
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            setNotice(new Notice(getString(R.string.personal_entry_file_unreadable), UiTheme.Tone.WARN));
            render();
            return;
        }
        submit(R.string.personal_library_reading_file, () -> {
            try {
                InputStream input = getContentResolver().openInputStream(uri);
                if (input == null) throw new IOException();
                library.saveFile(request.id(), request.revision(), request.name(), input);
            } catch (IOException | SecurityException unavailable) {
                throw new VpnController.Failure(getString(R.string.personal_entry_file_unreadable));
            }
            return success(R.string.personal_library_saved_entry);
        });
    }

    private void submit(int progress, LibraryWork work) {
        if (busy || isFinishing()) return;
        busy = true;
        setNotice(new Notice(getString(progress), UiTheme.Tone.NEUTRAL));
        render();
        worker.execute(() -> {
            PersonalNetworkLibrary.Snapshot current = null;
            ActiveRouteSummary bound = null;
            Notice notice;
            try {
                notice = work.run();
                current = library.load();
                bound = readActiveRoute();
            } catch (VpnController.Failure blocked) {
                notice = new Notice(blocked.getMessage(), UiTheme.Tone.WARN);
            } catch (RuntimeException unavailable) {
                notice = new Notice(getString(R.string.personal_library_unavailable), UiTheme.Tone.WARN);
            }
            PersonalNetworkLibrary.Snapshot latest = current;
            ActiveRouteSummary routeSummary = bound;
            Notice feedback = notice;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (latest != null) snapshot = latest;
                activeRoute = routeSummary;
                busy = false;
                setNotice(feedback);
                render();
            });
        });
    }

    private void setNotice(Notice notice) {
        status.setVisibility(notice == null ? View.GONE : View.VISIBLE);
        if (notice == null) return;
        status.setText(notice.text());
        UiTheme.applyBannerTone(this, status, notice.tone());
    }

    private Notice success(int text) { return new Notice(getString(text), UiTheme.Tone.OK); }

    private boolean checkName(EditText field, String value) {
        if (!value.isEmpty() && value.codePointCount(0, value.length()) <= 80) return true;
        field.setError(getString(R.string.personal_library_name_required));
        field.requestFocus();
        TactileMotion.shakeError(field);
        return false;
    }

    private LinearLayout fields() {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), dp(8), dp(20), dp(8));
        fields.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        return fields;
    }

    private ScrollView scroll(LinearLayout fields) {
        ScrollView view = new ScrollView(this);
        view.addView(fields);
        return view;
    }

    private EditText field(LinearLayout fields, int label, String value, int type) {
        EditText input = new EditText(this);
        input.setInputType(type);
        input.setSaveEnabled(false);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setText(value);
        UiTheme.addLabeledInput(this, fields, getText(label), input);
        return input;
    }

    private void show(AlertDialog dialog) {
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    private void showSecure(AlertDialog dialog) {
        if (dialog.getWindow() != null) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private record FileRequest(String id, String revision, String name) { }
    private record Notice(String text, UiTheme.Tone tone) { }
    @FunctionalInterface private interface LibraryWork { Notice run() throws VpnController.Failure; }
    @FunctionalInterface private interface Deletion { void run() throws VpnController.Failure; }
}

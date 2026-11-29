package org.fingerprintphone.mvp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcel;
import android.os.Process;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class BackupActivity extends Activity {
    private static final int CREATE_BACKUP = 1;
    private static final int OPEN_BACKUP = 2;
    private static final int PAYLOAD_VERSION = 1;
    private static final String MIME_BINARY = "application/octet-stream";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ProfileGate profile;
    private EnvironmentStore environment;
    private VpnController vpn;
    private TextView scope;
    private TextView status;
    private Button exportButton;
    private Button importButton;
    private boolean busy;
    private boolean pickerOpen;
    private volatile boolean closed;
    private byte[] pendingExport;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        profile = new ProfileGate(this);
        initializeEnvironment();
        vpn = ((FingerprintApplication) getApplication()).vpnController();

        LinearLayout page = UiTheme.scaffold(this, getText(R.string.environment_backup),
                "导出或恢复加密配置包，恢复后自动进入待重验状态。", true);

        scope = UiTheme.banner(this, page, getText(R.string.backup_scope), UiTheme.Tone.WARN);

        LinearLayout backupCard = UiTheme.card(this, page);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams headParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        headParams.bottomMargin = dp(8);
        backupCard.addView(head, headParams);
        TextView cardTitle = UiTheme.cardHeading(this, "本地加密文件", 16f, UiTheme.INK);
        head.addView(cardTitle, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(UiTheme.chip(this, "Argon2id · .dzq3", UiTheme.Tone.NEUTRAL));

        UiTheme.text(this, backupCard, getText(R.string.backup_description), 13.5f, UiTheme.INK_SECONDARY);

        status = UiTheme.banner(this, backupCard, "", UiTheme.Tone.INFO);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);

        exportButton = UiTheme.button(this, backupCard, getText(R.string.backup_export),
                UiTheme.ButtonStyle.PRIMARY, () -> promptPassword(null));
        importButton = UiTheme.button(this, backupCard, getText(R.string.backup_import),
                UiTheme.ButtonStyle.SECONDARY, () -> showPicker(OPEN_BACKUP));
        UiTheme.trimLastBottomMargin(backupCard);
    }

    @Override
    protected void onResume() {
        super.onResume();
        initializeEnvironment();
        render();
    }

    @Override
    protected void onDestroy() {
        closed = true;
        worker.shutdown();
        wipe(pendingExport);
        pendingExport = null;
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private void showPicker(int request) {
        if (!canStart()) return;
        Intent picker = new Intent(request == CREATE_BACKUP
                ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(request == CREATE_BACKUP ? MIME_BINARY : "*/*")
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        if (request == CREATE_BACKUP) {
            picker.putExtra(Intent.EXTRA_TITLE, getString(R.string.backup_file_name, LocalDate.now()));
        }
        try {
            startActivityForResult(picker, request);
            pickerOpen = true;
            render();
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            wipe(pendingExport);
            pendingExport = null;
            setStatus(getText(R.string.backup_picker_unavailable), UiTheme.Tone.WARN);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != CREATE_BACKUP && request != OPEN_BACKUP) return;
        pickerOpen = false;
        render();
        Uri document = data == null ? null : data.getData();
        boolean localDocument = isLocalDocument(document);
        boolean usableDocument = result == RESULT_OK && localDocument && isBackupScope();
        if (request == CREATE_BACKUP) {
            byte[] encrypted = pendingExport;
            pendingExport = null;
            if (usableDocument && encrypted != null) {
                saveDocument(document, encrypted);
            } else {
                wipe(encrypted);
                if (result == RESULT_OK) {
                    setStatus(getText(localDocument
                            ? R.string.backup_export_interrupted : R.string.backup_local_document_required),
                            UiTheme.Tone.WARN);
                } else {
                    setStatus("", UiTheme.Tone.INFO);
                }
            }
        } else if (usableDocument) {
            promptPassword(document);
        } else if (result == RESULT_OK) {
            setStatus(getText(localDocument ? R.string.backup_read_failed : R.string.backup_local_document_required),
                    UiTheme.Tone.WARN);
        }
    }

    private void promptPassword(Uri source) {
        if (!canStart()) return;
        boolean exporting = source == null;
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(10), dp(20), dp(6));
        form.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        UiTheme.text(this, form, getText(exporting ? R.string.backup_export_confirm : R.string.backup_import_confirm),
                13.5f, UiTheme.INK_SECONDARY);
        EditText password = passwordField(form, R.string.backup_password);
        EditText confirmation = exporting ? passwordField(form, R.string.backup_password_confirm) : null;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(exporting ? R.string.backup_export : R.string.backup_import)
                .setView(form)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(exporting ? R.string.backup_choose_destination : R.string.backup_restore_action, null)
                .create();
        dialog.setOnDismissListener(ignored -> {
            password.getText().clear();
            if (confirmation != null) confirmation.getText().clear();
        });
        dialog.setOnShowListener(ignored -> {
            if (dialog.getWindow() != null) {
                dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            }
            UiTheme.tintDialogButtons(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
                char[] secret = copyPassword(password.getText());
                if (!EncryptedBackup.validPassword(secret)) {
                    Arrays.fill(secret, '\0');
                    password.setError(getString(R.string.backup_password_length));
                    TactileMotion.shakeError(password);
                    return;
                }
                if (confirmation != null) {
                    char[] repeated = copyPassword(confirmation.getText());
                    boolean matches = Arrays.equals(secret, repeated);
                    Arrays.fill(repeated, '\0');
                    if (!matches) {
                        Arrays.fill(secret, '\0');
                        confirmation.setError(getString(R.string.backup_password_mismatch));
                        TactileMotion.shakeError(confirmation);
                        return;
                    }
                }
                dialog.dismiss();
                if (exporting) prepareExport(secret);
                else restoreDocument(source, secret);
            });
        });
        dialog.show();
    }

    private void prepareExport(char[] password) {
        runWork(R.string.backup_encrypting, R.string.backup_export_failed, () -> {
            byte[] plaintext = null;
            try {
                requireBackupScope();
                JSONObject payload;
                synchronized (vpn) {
                    RouteConfiguration route = vpn.exportBackupConfiguration();
                    payload = new JSONObject().put("version", PAYLOAD_VERSION)
                            .put("environment", environment.exportMetadata())
                            .put("route", route == null ? JSONObject.NULL : route.toJson());
                }
                plaintext = payload.toString().getBytes(StandardCharsets.UTF_8);
                return EncryptedBackup.encrypt(plaintext, password);
            } finally {
                wipe(plaintext);
                Arrays.fill(password, '\0');
            }
        }, encrypted -> {
            if (!isBackupScope()) {
                wipe(encrypted);
                setStatus(getText(R.string.backup_scope), UiTheme.Tone.WARN);
                return;
            }
            pendingExport = encrypted;
            showPicker(CREATE_BACKUP);
        });
    }

    private void saveDocument(Uri target, byte[] encrypted) {
        runWork(R.string.backup_saving, R.string.backup_save_failed, () -> {
            try {
                requireLocalDocument(target);
                try (OutputStream output = getContentResolver().openOutputStream(target, "wt")) {
                    if (output == null) throw new IOException();
                    output.write(encrypted);
                }
                return null;
            } finally {
                wipe(encrypted);
            }
        }, ignored -> setStatus(getText(R.string.backup_exported), UiTheme.Tone.OK));
    }

    private void restoreDocument(Uri source, char[] password) {
        runWork(R.string.backup_decrypting, R.string.backup_read_failed, () -> {
            byte[] plaintext = null;
            try {
                requireLocalDocument(source);
                try (InputStream input = getContentResolver().openInputStream(source)) {
                    if (input == null) throw new IOException();
                    plaintext = EncryptedBackup.decrypt(input, password);
                }
                JSONTokener reader = new JSONTokener(StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(plaintext)).toString());
                Object parsed = reader.nextValue();
                if (!(parsed instanceof JSONObject payload) || payload.length() != 3
                        || !Integer.valueOf(PAYLOAD_VERSION).equals(payload.get("version"))
                        || reader.nextClean() != '\0') {
                    throw new JSONException("Unsupported backup payload");
                }
                JSONObject metadata = payload.getJSONObject("environment");
                Object routeRecord = payload.get("route");
                RouteConfiguration route = null;
                if (routeRecord instanceof JSONObject routeJson) {
                    route = RouteConfiguration.fromJson(routeJson.toString());
                } else if (routeRecord != JSONObject.NULL) {
                    throw new JSONException("Invalid route record");
                }
                environment.validateBackupMetadata(metadata);
                synchronized (vpn) {
                    requireBackupScope();
                    if (route == null) vpn.invalidateRuntimeVerification();
                    else vpn.replaceRestoredConfiguration(route);
                    try {
                        environment.restoreMetadata(metadata);
                    } catch (JSONException | RuntimeException writeFailed) {
                        return R.string.backup_partial_restore;
                    }
                }
                return route == null ? R.string.backup_restored_metadata : R.string.backup_restored;
            } finally {
                wipe(plaintext);
                Arrays.fill(password, '\0');
            }
        }, response -> {
            setResult(RESULT_OK);
            setStatus(getText(response), response == R.string.backup_partial_restore
                    ? UiTheme.Tone.WARN : UiTheme.Tone.OK);
        });
    }

    private <T> void runWork(int inProgress, int failed, BackupWork<T> action, Consumer<T> complete) {
        busy = true;
        setStatus(getText(inProgress), UiTheme.Tone.INFO);
        render();
        worker.execute(() -> {
            T value;
            try {
                value = action.run();
            } catch (Exception failure) {
                CharSequence error = errorMessage(failure, failed);
                runOnUiThread(() -> {
                    if (closed) return;
                    busy = false;
                    setStatus(error, UiTheme.Tone.DANGER);
                    render();
                });
                return;
            }
            runOnUiThread(() -> {
                if (closed) {
                    if (value instanceof byte[] bytes) wipe(bytes);
                    return;
                }
                busy = false;
                render();
                complete.accept(value);
            });
        });
    }

    private void setStatus(CharSequence text, UiTheme.Tone tone) {
        status.setText(text);
        if (text == null || text.length() == 0) {
            status.setVisibility(View.GONE);
        } else {
            boolean wasHidden = status.getVisibility() != View.VISIBLE;
            UiTheme.applyBannerTone(this, status, tone);
            if (wasHidden) TactileMotion.animateReveal(status);
            else status.setVisibility(View.VISIBLE);
        }
    }

    private CharSequence errorMessage(Exception failure, int fallback) {
        if (failure instanceof EncryptedBackup.Failure crypto) {
            return getText(switch (crypto.problem) {
                case PASSWORD -> R.string.backup_password_length;
                case FORMAT -> R.string.backup_invalid_file;
                case AUTHENTICATION -> R.string.backup_bad_password;
                case CRYPTO -> R.string.backup_crypto_unavailable;
            });
        }
        if (failure instanceof JSONException || failure instanceof CharacterCodingException) {
            return getText(R.string.backup_invalid_payload);
        }
        if (failure instanceof VpnController.Failure blocked && blocked.getMessage() != null) {
            return blocked.getMessage();
        }
        return getText(fallback);
    }

    private void initializeEnvironment() {
        if (environment == null && isBackupScope()) environment = new EnvironmentStore(this);
    }

    private void requireBackupScope() {
        if (closed || !isBackupScope() || environment == null) throw new SecurityException();
    }

    private void requireLocalDocument(Uri uri) {
        requireBackupScope();
        if (!isLocalDocument(uri)) throw new SecurityException();
    }

    private static boolean isLocalDocument(Uri uri) {
        return uri != null && ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()) && uri.getHost() != null
                && BackupDocumentScope.isCurrentUser(uri.getEncodedUserInfo(), BackupActivity::matchesCurrentUser);
    }

    private static boolean matchesCurrentUser(int requestedUser) {
        Parcel parcel = Parcel.obtain();
        try {
            Process.myUserHandle().writeToParcel(parcel, 0);
            if (parcel.dataSize() != Integer.BYTES) return false;
            parcel.setDataPosition(0);
            return parcel.readInt() == requestedUser;
        } finally {
            parcel.recycle();
        }
    }

    private boolean canStart() {
        return !busy && !pickerOpen && isBackupScope() && environment != null;
    }

    private boolean isBackupScope() {
        return profile.isRouteProfile();
    }

    private void render() {
        boolean allowed = isBackupScope() && environment != null;
        scope.setVisibility(allowed ? View.GONE : View.VISIBLE);
        boolean enabled = allowed && !busy && !pickerOpen;
        exportButton.setEnabled(enabled);
        importButton.setEnabled(enabled);
    }

    private EditText passwordField(LinearLayout form, int hint) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setFilters(new InputFilter[]{
                new InputFilter.LengthFilter(2 * EncryptedBackup.MAX_PASSWORD_CHARACTERS)
        });
        input.setSaveEnabled(false);
        UiTheme.addLabeledInput(this, form, getText(hint), input);
        return input;
    }

    private static char[] copyPassword(Editable input) {
        char[] password = new char[input.length()];
        input.getChars(0, input.length(), password, 0);
        return password;
    }

    private int dp(int size) {
        return UiTheme.dp(this, size);
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) Arrays.fill(bytes, (byte) 0);
    }

    @FunctionalInterface
    private interface BackupWork<T> {
        T run() throws Exception;
    }
}

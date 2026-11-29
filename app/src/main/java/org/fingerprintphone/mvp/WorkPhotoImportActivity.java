package org.fingerprintphone.mvp;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.CrossProfileApps;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.UserHandle;
import android.os.UserManager;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class WorkPhotoImportActivity extends Activity {
    private static final int PICK_PHOTO = 41;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextView status;
    private TextView sessionPill;
    private EditText codeInput;
    private Button choose;
    private Button cancel;
    private WorkPhotoImportBridge bridge;
    private boolean boundWork;
    private boolean busy;
    private boolean pickerOpen;
    private String pendingCode;

    static void open(Activity activity) {
        activity.startActivity(new Intent(activity, WorkPhotoImportActivity.class));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        bridge = new WorkPhotoImportBridge(this);
        boundWork = new ProfileGate(this).isBoundWorkProfile();
        UserManager users = getSystemService(UserManager.class);

        LinearLayout page = UiTheme.scaffold(this, getText(R.string.work_photo_title),
                "个人侧单向净化传入照片，自动擦除 EXIF 定位与参数。", true);

        LinearLayout card = UiTheme.card(this, page);
        if (users == null || (users.isManagedProfile() && !boundWork)) {
            UiTheme.banner(this, card, getText(R.string.work_photo_unbound), UiTheme.Tone.WARN);
            UiTheme.button(this, card, getText(R.string.work_photo_done),
                    UiTheme.ButtonStyle.SECONDARY, this::finish);
            UiTheme.trimLastBottomMargin(card);
            return;
        }
        if (boundWork) {
            LinearLayout head = new LinearLayout(this);
            head.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            hp.bottomMargin = UiTheme.dp(this, 8);
            card.addView(head, hp);
            TextView heading = UiTheme.cardHeading(this, "接收会话管理（工作资料侧）", 16f, UiTheme.INK);
            head.addView(heading, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            sessionPill = UiTheme.pill(this, "未开启", UiTheme.Tone.NEUTRAL);
            head.addView(sessionPill);

            UiTheme.text(this, card, getText(R.string.work_photo_work_instructions), 13.5f, UiTheme.INK_SECONDARY);
            status = UiTheme.banner(this, card, getText(R.string.work_photo_session_closed), UiTheme.Tone.INFO);
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            choose = UiTheme.button(this, card, getText(R.string.work_photo_arm),
                    UiTheme.ButtonStyle.PRIMARY, this::arm);
            cancel = UiTheme.button(this, card, getText(R.string.work_photo_cancel_session),
                    UiTheme.ButtonStyle.SECONDARY, this::cancel);
            UiTheme.button(this, card, getText(R.string.work_photo_personal),
                    UiTheme.ButtonStyle.LIST_ROW_EXTERNAL, this::openPersonal);
        } else {
            UiTheme.sectionTitle(this, card, "净化并发送（个人侧）");
            UiTheme.text(this, card, getText(R.string.work_photo_personal_instructions), 13.5f, UiTheme.INK_SECONDARY);
            status = UiTheme.banner(this, card, getText(R.string.work_photo_local_processing), UiTheme.Tone.INFO);
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            codeInput = new EditText(this);
            codeInput.setHint(R.string.work_photo_code);
            codeInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            codeInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
            codeInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            UiTheme.addLabeledInput(this, card, "一次性接收口令", codeInput);
            choose = UiTheme.button(this, card, getText(R.string.work_photo_select),
                    UiTheme.ButtonStyle.PRIMARY, this::pick);
        }
        UiTheme.trimLastBottomMargin(card);
        UiTheme.button(this, page, getText(R.string.work_photo_done),
                UiTheme.ButtonStyle.SECONDARY, this::finish);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (boundWork && !busy) showSession(bridge.activeCode());
    }

    private void arm() {
        if (busy) return;
        setBusy(true);
        worker.execute(() -> {
            String code = null;
            int message = 0;
            try {
                code = bridge.arm();
            } catch (RuntimeException rejected) {
                message = R.string.work_photo_unavailable;
            }
            String active = code;
            int error = message;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                setBusy(false);
                showSession(active);
                if (error != 0) {
                    status.setText(error);
                    UiTheme.applyBannerTone(this, status, UiTheme.Tone.WARN);
                }
            });
        });
    }

    private void cancel() {
        if (busy) return;
        setBusy(true);
        worker.execute(() -> {
            boolean closed = false;
            try {
                bridge.cancel();
                closed = true;
            } catch (RuntimeException rejected) {
                // Show whether Android confirmed the close below.
            }
            boolean succeeded = closed;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                setBusy(false);
                showSession(bridge.activeCode());
                if (!succeeded) {
                    status.setText(R.string.work_photo_close_failed);
                    UiTheme.applyBannerTone(this, status, UiTheme.Tone.WARN);
                }
            });
        });
    }

    private void showSession(String code) {
        if (status == null) return;
        if (code == null) {
            status.setText(R.string.work_photo_session_closed);
            UiTheme.applyBannerTone(this, status, UiTheme.Tone.NEUTRAL);
            if (sessionPill != null) {
                sessionPill.setText("未开启");
                UiTheme.applyPillTone(this, sessionPill, UiTheme.Tone.NEUTRAL);
            }
        } else {
            status.setText(getString(R.string.work_photo_session_open, code));
            UiTheme.applyBannerTone(this, status, UiTheme.Tone.OK);
            if (sessionPill != null) {
                sessionPill.setText("接收已就绪");
                UiTheme.applyPillTone(this, sessionPill, UiTheme.Tone.OK);
            }
        }
        cancel.setEnabled(!busy && code != null);
    }

    private void openPersonal() {
        CrossProfileApps profiles = getSystemService(CrossProfileApps.class);
        try {
            if (profiles != null) {
                List<UserHandle> targets = profiles.getTargetUserProfiles();
                if (targets.size() == 1 && (Build.VERSION.SDK_INT < 35 || !profiles.isProfile(targets.get(0)))) {
                    profiles.startMainActivity(new ComponentName(this, MainActivity.class), targets.get(0));
                    return;
                }
            }
        } catch (RuntimeException unavailable) {
            // The user can open the personal app directly from Android's launcher.
        }
        status.setText(R.string.work_photo_personal_manually);
        UiTheme.applyBannerTone(this, status, UiTheme.Tone.INFO);
    }

    private void pick() {
        if (pickerOpen || busy) return;
        String code = codeInput.getText().toString();
        if (!WorkPhotoImportBridge.validCode(code)) {
            status.setText(R.string.work_photo_invalid_code);
            UiTheme.applyBannerTone(this, status, UiTheme.Tone.WARN);
            TactileMotion.shakeError(codeInput);
            return;
        }
        pendingCode = code;
        pickerOpen = true;
        choose.setEnabled(false);
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*").putExtra(Intent.EXTRA_MIME_TYPES,
                        new String[]{"image/jpeg", "image/png", "image/webp"});
        try {
            startActivityForResult(picker, PICK_PHOTO);
        } catch (RuntimeException unavailable) {
            pickerOpen = false;
            pendingCode = null;
            choose.setEnabled(true);
            status.setText(R.string.work_photo_picker_unavailable);
            UiTheme.applyBannerTone(this, status, UiTheme.Tone.WARN);
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_PHOTO || boundWork) return;
        pickerOpen = false;
        choose.setEnabled(true);
        String code = pendingCode;
        pendingCode = null;
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        if (!WorkPhotoImportBridge.validCode(code)) {
            status.setText(R.string.work_photo_invalid_code);
            UiTheme.applyBannerTone(this, status, UiTheme.Tone.WARN);
            TactileMotion.shakeError(codeInput);
            return;
        }
        Uri inputUri = data.getData();
        setBusy(true);
        status.setText(R.string.work_photo_cleaning);
        UiTheme.applyBannerTone(this, status, UiTheme.Tone.INFO);
        worker.execute(() -> {
            byte[] original = null;
            byte[] cleaned = null;
            Uri staged = null;
            try (InputStream input = getContentResolver().openInputStream(inputUri)) {
                original = PhotoImportLimits.readBounded(input, PhotoImportLimits.MAX_SOURCE_BYTES);
                cleaned = WorkPhotoSanitizer.reencode(original);
                staged = WorkPhotoImportProvider.stage(this, cleaned);
            } catch (Exception unavailable) {
                // Never display the original URI, filename, provider data or an exception body.
            } finally {
                if (original != null) Arrays.fill(original, (byte) 0);
                if (cleaned != null) Arrays.fill(cleaned, (byte) 0);
            }
            Uri stagedPhoto = staged;
            runOnUiThread(() -> showDispatchResult(code, stagedPhoto));
        });
    }

    private void showDispatchResult(String code, Uri staged) {
        if (isDestroyed() || isFinishing()) {
            WorkPhotoImportProvider.discard(this, staged);
            return;
        }
        setBusy(false);
        if (staged == null) {
            status.setText(R.string.work_photo_cleaning_failed);
            UiTheme.applyBannerTone(this, status, UiTheme.Tone.DANGER);
        } else {
            boolean sent;
            try {
                sent = WorkPhotoImportBridge.sendFromPersonal(this, code, staged);
            } catch (RuntimeException unavailable) {
                sent = false;
            }
            if (!sent) WorkPhotoImportProvider.discard(this, staged);
            status.setText(sent ? R.string.work_photo_system_handoff : R.string.work_photo_no_handoff);
            UiTheme.applyBannerTone(this, status, sent ? UiTheme.Tone.OK : UiTheme.Tone.WARN);
        }
        codeInput.getText().clear();
    }

    private void setBusy(boolean value) {
        busy = value;
        if (choose != null) choose.setEnabled(!busy);
        if (cancel != null && busy) cancel.setEnabled(false);
    }

    @Override
    protected void onDestroy() {
        pendingCode = null;
        worker.shutdown();
        super.onDestroy();
    }
}

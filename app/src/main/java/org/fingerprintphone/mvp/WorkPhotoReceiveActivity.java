package org.fingerprintphone.mvp;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class WorkPhotoReceiveActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextView status;
    private TextView statePill;
    private Button done;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);

        LinearLayout page = UiTheme.scaffold(this, getText(R.string.work_photo_title),
                "工作资料单向接收并二次重编码净化传入照片。", false);
        LinearLayout card = UiTheme.card(this, page);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.bottomMargin = UiTheme.dp(this, 8);
        card.addView(head, hp);
        TextView title = UiTheme.cardHeading(this, "受控照片接收", 16f, UiTheme.INK);
        head.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        statePill = UiTheme.pill(this, "接收中", UiTheme.Tone.WARN);
        head.addView(statePill);
        TactileMotion.pulseStepDot(statePill);

        status = UiTheme.banner(this, card, getText(R.string.work_photo_receiving), UiTheme.Tone.INFO);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        done = UiTheme.button(this, card, getText(R.string.work_photo_done),
                UiTheme.ButtonStyle.PRIMARY, this::finish);
        done.setEnabled(false);
        UiTheme.trimLastBottomMargin(card);

        Intent handoff = getIntent();
        if (state != null || !new ProfileGate(this).isBoundWorkProfile() || handoff == null
                || !WorkPhotoImportBridge.action(this).equals(handoff.getAction())
                || !WorkPhotoImportBridge.MIME.equals(handoff.getType())
                || (handoff.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0
                || !WorkPhotoImportProvider.isPhotoUri(this, handoff.getData())) {
            showOutcome(R.string.work_photo_receive_rejected);
            return;
        }
        Uri source = handoff.getData();
        String code = handoff.getStringExtra(WorkPhotoImportBridge.EXTRA_CODE);
        handoff.removeExtra(WorkPhotoImportBridge.EXTRA_CODE);
        worker.execute(() -> receive(source, code));
    }

    private void receive(Uri source, String code) {
        byte[] transported = null;
        byte[] clean = null;
        int result = R.string.work_photo_receive_rejected;
        try {
            if (new WorkPhotoImportBridge(this).consume(code)) {
                try (InputStream input = getContentResolver().openInputStream(source)) {
                    transported = PhotoImportLimits.readBounded(input, PhotoImportLimits.MAX_TRANSFER_BYTES);
                }
                if (!PhotoImportLimits.hasNoPrivateJpegMetadata(transported)) throw new IOException();
                clean = WorkPhotoSanitizer.reencode(transported);
                saveToWorkPhotos(clean);
                result = R.string.work_photo_saved;
            }
        } catch (Exception unavailable) {
            result = R.string.work_photo_receive_failed;
        } finally {
            if (transported != null) Arrays.fill(transported, (byte) 0);
            if (clean != null) Arrays.fill(clean, (byte) 0);
        }
        int message = result;
        runOnUiThread(() -> showOutcome(message));
    }

    private void saveToWorkPhotos(byte[] jpeg) throws IOException {
        if (!new ProfileGate(this).isBoundWorkProfile()) throw new IOException("Work profile unavailable");
        ContentValues fields = new ContentValues();
        fields.put(MediaStore.Images.Media.DISPLAY_NAME, "work-photo-" + UUID.randomUUID() + ".jpg");
        fields.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        fields.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/斗之气三段");
        fields.put(MediaStore.Images.Media.IS_PENDING, 1);
        ContentResolver resolver = getContentResolver();
        Uri image = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), fields);
        if (image == null) throw new IOException("No work media destination");
        boolean published = false;
        try {
            try (OutputStream output = resolver.openOutputStream(image, "w")) {
                if (output == null) throw new IOException("No work media output");
                output.write(jpeg);
            }
            ContentValues complete = new ContentValues();
            complete.put(MediaStore.Images.Media.IS_PENDING, 0);
            published = resolver.update(image, complete, null, null) == 1;
            if (!published) throw new IOException("Could not publish work photo");
        } finally {
            if (!published) {
                try { resolver.delete(image, null, null); }
                catch (RuntimeException ignored) { /* The unpublished row is still pending. */ }
            }
        }
    }

    private void showOutcome(int message) {
        if (isDestroyed() || isFinishing()) return;
        TactileMotion.stopPulse(statePill);
        boolean saved = message == R.string.work_photo_saved;
        statePill.setText(saved ? "已保存" : "未接收");
        UiTheme.applyPillTone(this, statePill, saved ? UiTheme.Tone.OK : UiTheme.Tone.WARN);
        status.setText(message);
        UiTheme.applyBannerTone(this, status, saved ? UiTheme.Tone.OK : UiTheme.Tone.WARN);
        done.setEnabled(true);
        if (saved) TactileMotion.hapticConfirm(done);
        else TactileMotion.hapticReject(done);
    }

    @Override
    protected void onDestroy() {
        TactileMotion.stopPulse(statePill);
        worker.shutdown();
        new WorkPhotoImportBridge(this).closeConsumedReceiver();
        super.onDestroy();
    }
}

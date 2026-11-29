package org.fingerprintphone.mvp;

import android.annotation.SuppressLint;
import android.app.LocaleManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.UserManager;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.ZoneId;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SignalDiagnosticsActivity extends ProductPage {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ProfileGate profile;
    private String round = SignalComparison.newRound();
    private SignalComparison.Code peer;
    private int sampleGeneration;
    private TextView side;
    private TextView valModel;
    private TextView valHardware;
    private TextView valAbis;
    private TextView valAndroid;
    private TextView valWindow;
    private TextView valSysLocale;
    private TextView valAppLocale;
    private TextView valTimezone;
    private TextView valAndroidId;
    private TextView valKeyLevel;
    private TextView localCode;
    private EditText peerInput;
    private LinearLayout comparisonBox;
    private TextView comparison;
    private Button copyCode;
    private Button refreshCode;
    private Button compareCode;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        profile = new ProfileGate(this);
        LinearLayout content = page(getText(R.string.signals_title),
                "实测当前资料系统标识、语言时区与 Keystore 等级。", true);

        LinearLayout measurements = card(content);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.bottomMargin = dp(8);
        measurements.addView(head, hp);
        TextView mTitle = UiTheme.cardHeading(this, "当前资料读数", 16f, INK);
        head.addView(mTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        side = UiTheme.pill(this, getText(R.string.signals_measuring), UiTheme.Tone.INFO);
        head.addView(side);

        valModel = UiTheme.kvRow(this, measurements, getText(R.string.signals_model), "—", true);
        valHardware = UiTheme.kvRow(this, measurements, getText(R.string.signals_hardware), "—", true);
        valAbis = UiTheme.kvRow(this, measurements, getText(R.string.signals_abis), "—", true);
        valAndroid = UiTheme.kvRow(this, measurements, getText(R.string.signals_android), "—", true);
        valWindow = UiTheme.kvRow(this, measurements, "本窗口分辨率", "—", true);
        valSysLocale = UiTheme.kvRow(this, measurements, getText(R.string.signals_system_languages), "—", true);
        valAppLocale = UiTheme.kvRow(this, measurements, getText(R.string.signals_app_languages), "—", true);
        valTimezone = UiTheme.kvRow(this, measurements, getText(R.string.signals_timezone), "—", true);
        valAndroidId = UiTheme.kvRow(this, measurements, "ANDROID_ID 摘要", "—", true);
        UiTheme.mono(valAndroidId);
        valKeyLevel = UiTheme.kvRow(this, measurements, getText(R.string.signals_route_key), "—", false);
        valKeyLevel.setTypeface(UiTheme.TYPE_SEMIBOLD);
        UiTheme.trimLastBottomMargin(measurements);

        LinearLayout transfer = card(content);
        heading(transfer, R.string.signals_compare_title);
        text(transfer, getText(R.string.signals_compare_explanation), 13, MUTED);

        LinearLayout codeBox = inset(transfer);
        TextView codeCap = text(codeBox, "本侧临时对照码", 12, UiTheme.INK_MUTED);
        codeCap.setTypeface(UiTheme.TYPE_SEMIBOLD);
        UiTheme.crisp(codeCap);
        localCode = UiTheme.mono(text(codeBox, "", 12, INK));
        localCode.setTextIsSelectable(true);
        UiTheme.trimLastBottomMargin(codeBox);

        LinearLayout codeActions = new LinearLayout(this);
        codeActions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cap = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cap.topMargin = dp(4);
        cap.bottomMargin = dp(8);
        transfer.addView(codeActions, cap);

        copyCode = UiTheme.createButton(this, "复制对照码", UiTheme.ButtonStyle.SECONDARY);
        copyCode.setTextSize(13.5f);
        copyCode.setOnClickListener(v -> copyLocalCode());
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cp.setMarginEnd(dp(8));
        codeActions.addView(copyCode, cp);

        refreshCode = UiTheme.createButton(this, getText(R.string.signals_regenerate), UiTheme.ButtonStyle.SECONDARY);
        refreshCode.setTextSize(13.5f);
        refreshCode.setOnClickListener(v -> {
            TactileMotion.hapticTick(v);
            round = SignalComparison.newRound();
            peer = null;
            peerInput.setText("");
            copyCode.setText("复制对照码");
            sample();
        });
        codeActions.addView(refreshCode, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        peerInput = new EditText(this);
        peerInput.setHint(R.string.signals_peer_hint);
        peerInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        peerInput.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        peerInput.setFilters(new InputFilter[]{
                new InputFilter.LengthFilter(SignalComparison.MAX_CODE_LENGTH + 8)
        });
        peerInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        peerInput.setSaveEnabled(false);
        UiTheme.addLabeledInput(this, transfer, "对侧临时对照码", peerInput);

        compareCode = action(transfer, getText(R.string.signals_compare), true, this::applyPeerCode);

        comparisonBox = inset(transfer);
        comparison = UiTheme.tabular(text(comparisonBox, "", 13, INK));
        comparison.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        comparison.setLineSpacing(dp(4), 1.0f);
        UiTheme.trimLastBottomMargin(comparisonBox);
        comparisonBox.setVisibility(View.GONE);
        UiTheme.trimLastBottomMargin(transfer);

        LinearLayout boundaries = card(content);
        UiTheme.sectionTitle(this, boundaries, "可见性边界与 WebRTC");
        text(boundaries, getText(R.string.signals_unmeasured), 13, MUTED);
        listAction(boundaries, getText(R.string.webrtc_title), () ->
                startActivity(new Intent(this, WebRtcDiagnosticsActivity.class)));
        UiTheme.trimLastBottomMargin(boundaries);
    }

    @Override
    protected void onResume() {
        super.onResume();
        sample();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private void applyPeerCode() {
        SignalComparison.Side localSide = currentSide();
        if (localSide == null) return;
        SignalComparison.Code parsed;
        try {
            parsed = SignalComparison.parse(peerInput.getText().toString());
        } catch (IllegalArgumentException invalid) {
            peerInput.setError(getText(R.string.signals_invalid_code));
            TactileMotion.shakeError(peerInput);
            return;
        }
        if (parsed.side() == localSide) {
            peerInput.setError(getText(R.string.signals_other_side_required));
            TactileMotion.shakeError(peerInput);
            return;
        }
        round = parsed.round();
        peer = parsed;
        peerInput.setText("");
        sample();
    }

    private void copyLocalCode() {
        CharSequence value = localCode == null ? null : localCode.getText();
        if (value == null || value.length() == 0) return;
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("对照码", value));
            copyCode.setText("已复制");
            TactileMotion.hapticConfirm(copyCode);
        }
    }

    private void sample() {
        SignalComparison.Side localSide = currentSide();
        String sampleRound = round;
        SignalComparison.Code other = peer;
        int generation = ++sampleGeneration;
        copyCode.setEnabled(false);
        refreshCode.setEnabled(false);
        compareCode.setEnabled(false);
        peerInput.setEnabled(false);
        side.setText(R.string.signals_measuring);
        UiTheme.applyPillTone(this, side, UiTheme.Tone.INFO);
        localCode.setText("");
        comparison.setText("");
        comparisonBox.setVisibility(View.GONE);

        String appLocales = getResources().getConfiguration().getLocales().toLanguageTags();
        var bounds = getWindowManager().getCurrentWindowMetrics().getBounds();
        int density = getResources().getDisplayMetrics().densityDpi;
        String window = getString(R.string.signals_window, bounds.width(), bounds.height(), density);
        worker.execute(() -> {
            LocalReadings readings = readLocal(localSide, sampleRound, appLocales, window);
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed() && sampleGeneration == generation) {
                    showReadings(readings, other);
                }
            });
        });
    }

    private LocalReadings readLocal(SignalComparison.Side localSide, String sampleRound,
                                    String appLocales, String window) {
        String systemLocales = systemLocales();
        String zone = ZoneId.systemDefault().getId();
        String android = getString(R.string.signals_android_release, Build.VERSION.RELEASE, Build.VERSION.SDK_INT);
        String device = Build.MANUFACTURER + " " + Build.MODEL;
        String hardware = Build.HARDWARE;
        String architectures = String.join(", ", Build.SUPPORTED_ABIS);
        SignalComparison.KeyLevel keyLevel = RouteStore.keySecurity();
        SignalComparison.Code code = localSide == null ? null
                : SignalComparison.measure(localSide, sampleRound, readAndroidId(), systemLocales,
                appLocales, zone, String.join("\0", device, hardware, architectures,
                        Build.VERSION.RELEASE, Integer.toString(Build.VERSION.SDK_INT)), keyLevel);
        return new LocalReadings(device, hardware, architectures, android, window, systemLocales,
                appLocales, zone, code, keyLevel);
    }

    private SignalComparison.Side currentSide() {
        if (profile.isBoundWorkProfile()) return SignalComparison.Side.WORK;
        UserManager users = getSystemService(UserManager.class);
        return users != null && !users.isManagedProfile() ? SignalComparison.Side.PERSONAL : null;
    }

    private String systemLocales() {
        if (Build.VERSION.SDK_INT >= 33) {
            LocaleManager manager = getSystemService(LocaleManager.class);
            if (manager != null) return manager.getSystemLocales().toLanguageTags();
        }
        return Resources.getSystem().getConfiguration().getLocales().toLanguageTags();
    }

    @SuppressLint("HardwareIds")
    private String readAndroidId() {
        try {
            return Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private void showReadings(LocalReadings result, SignalComparison.Code other) {
        SignalComparison.Code code = result.code();
        if (code == null) {
            side.setText(R.string.signals_scope_unknown);
            UiTheme.applyPillTone(this, side, UiTheme.Tone.WARN);
        } else {
            boolean isWork = code.side() == SignalComparison.Side.WORK;
            side.setText(isWork ? R.string.signals_scope_work : R.string.signals_scope_personal);
            UiTheme.applyPillTone(this, side, isWork ? UiTheme.Tone.OK : UiTheme.Tone.INFO);
        }
        String fallback = getString(R.string.signals_not_available);
        valModel.setText(orFallback(result.device(), fallback));
        valHardware.setText(orFallback(result.hardware(), fallback));
        valAbis.setText(orFallback(result.architectures(), fallback));
        valAndroid.setText(orFallback(result.android(), fallback));
        String winText = result.window() == null ? fallback : result.window().replace("本窗口 · ", "");
        valWindow.setText(winText);
        valSysLocale.setText(orFallback(result.systemLocales(), fallback));
        valAppLocale.setText(orFallback(result.appLocales(), fallback));
        valTimezone.setText(orFallback(result.zone(), fallback));
        valAndroidId.setText(orFallback(code == null ? null : code.visibleIdDigest(), fallback));
        valKeyLevel.setText(keyLabel(result.keyLevel()));
        valKeyLevel.setTextColor(UiTheme.resolveColor(this,
                result.keyLevel() == SignalComparison.KeyLevel.SOFTWARE
                        || result.keyLevel() == SignalComparison.KeyLevel.NO_KEY
                        ? WARNING : UiTheme.APPLE_GREEN));
        boolean comparable = code != null;
        copyCode.setEnabled(comparable);
        refreshCode.setEnabled(comparable);
        compareCode.setEnabled(comparable);
        peerInput.setEnabled(comparable);
        localCode.setText(comparable ? code.toText() : getText(R.string.signals_not_available));
        if (comparable && other != null && code.side() != other.side()) {
            showComparison(SignalComparison.compare(code, other), other.keyLevel());
        }
    }

    private static String orFallback(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }

    private void showComparison(SignalComparison.Comparison result, SignalComparison.KeyLevel peerKey) {
        comparison.setText(String.join("\n",
                row(R.string.signals_android_id_result, matchLabel(result.androidId())),
                row(R.string.signals_system_languages, matchLabel(result.systemLocales())),
                row(R.string.signals_app_languages, matchLabel(result.appLocales())),
                row(R.string.signals_timezone, matchLabel(result.timeZone())),
                row(R.string.signals_hardware_android, matchLabel(result.hardware())),
                row(R.string.signals_peer_key, keyLabel(peerKey))));
        TactileMotion.animateReveal(comparisonBox);
    }

    private String row(int label, String value) {
        return getString(R.string.signals_value, getString(label),
                value == null || value.isEmpty() ? getString(R.string.signals_not_available) : value);
    }

    private String matchLabel(SignalComparison.Match match) {
        return getString(switch (match) {
            case SAME -> R.string.signals_match;
            case DIFFERENT -> R.string.signals_different;
            case UNAVAILABLE -> R.string.signals_cannot_compare;
        });
    }

    private String keyLabel(SignalComparison.KeyLevel level) {
        return getString(switch (level) {
            case NO_KEY -> R.string.signals_key_missing;
            case SOFTWARE -> R.string.signals_key_software;
            case TEE -> R.string.signals_key_tee;
            case STRONGBOX -> R.string.signals_key_strongbox;
            case HARDWARE -> R.string.signals_key_hardware;
            case UNKNOWN -> R.string.signals_key_unknown;
        });
    }

    private void heading(LinearLayout container, int label) {
        UiTheme.sectionTitle(this, container, getText(label));
    }

    private record LocalReadings(String device, String hardware, String architectures, String android,
                                 String window, String systemLocales, String appLocales, String zone,
                                 SignalComparison.Code code, SignalComparison.KeyLevel keyLevel) {}
}

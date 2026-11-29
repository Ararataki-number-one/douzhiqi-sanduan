package org.fingerprintphone.mvp;

import android.annotation.SuppressLint;
import android.content.pm.PackageInfo;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;

public final class WebRtcDiagnosticsActivity extends ProductPage {
    private static final long SAMPLE_DEADLINE_MILLIS = 7_000;
    private static final long POLL_INTERVAL_MILLIS = 150;
    private static final int MAX_RESULT_CHARS = 100;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable poll = this::readResult;
    private final Runnable timeout = () -> fail(R.string.webrtc_renderer_timeout);
    private LinearLayout content;
    private TextView engine;
    private TextView status;
    private LinearLayout countsBox;
    private TextView counts;
    private Button start;
    private WebView probe;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        content = page(getText(R.string.webrtc_title),
                "核对当前资料内系统 WebView 默认暴露的本机 ICE 候选。", true);

        LinearLayout report = card(content);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.bottomMargin = dp(6);
        report.addView(head, hp);
        TextView title = UiTheme.cardHeading(this, "ICE 候选采样", 16f, UiTheme.INK);
        head.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        engine = UiTheme.pill(this, "WebView 待检测", UiTheme.Tone.NEUTRAL);
        head.addView(engine);

        text(report, getText(R.string.webrtc_measurement_scope), 13, MUTED);
        status = UiTheme.banner(this, report, getText(R.string.webrtc_ready), UiTheme.Tone.NEUTRAL);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        countsBox = inset(report);
        counts = UiTheme.mono(text(countsBox, "", 12.5f, INK));
        UiTheme.trimLastBottomMargin(countsBox);
        countsBox.setVisibility(View.GONE);
        start = action(report, getText(R.string.webrtc_start), true, this::begin);
        UiTheme.trimLastBottomMargin(report);

        LinearLayout limitCard = card(content);
        UiTheme.sectionTitle(this, limitCard, "验证边界");
        text(limitCard, getText(R.string.webrtc_evidence_limit), 13, MUTED);
        UiTheme.trimLastBottomMargin(limitCard);
    }

    @Override
    protected void onPause() {
        if (probe != null) fail(R.string.webrtc_canceled);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        destroyProbe();
        super.onDestroy();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void begin() {
        if (probe != null) return;
        start.setEnabled(false);
        counts.setText("");
        countsBox.setVisibility(View.GONE);
        status.setText(R.string.webrtc_running);
        UiTheme.applyBannerTone(this, status, UiTheme.Tone.INFO);
        try {
            PackageInfo provider = WebView.getCurrentWebViewPackage();
            if (provider == null) {
                fail(R.string.webrtc_provider_unavailable);
                return;
            }
            engine.setText(provider.versionName == null ? getText(R.string.webrtc_engine_unknown)
                    : getString(R.string.webrtc_engine, provider.versionName));
            UiTheme.applyPillTone(this, engine, UiTheme.Tone.INFO);
            WebView.setWebContentsDebuggingEnabled(false);
            WebView view = new WebView(this);
            probe = view;
            view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            WebSettings settings = view.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setJavaScriptCanOpenWindowsAutomatically(false);
            settings.setSupportMultipleWindows(false);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setBlockNetworkLoads(true);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            settings.setDomStorageEnabled(false);
            settings.setGeolocationEnabled(false);
            settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
            view.setWebChromeClient(new WebChromeClient() {
                @Override
                public void onPermissionRequest(PermissionRequest request) {
                    request.deny();
                }
            });
            view.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView ignored, WebResourceRequest request) {
                    return true;
                }

                @Override
                public void onReceivedError(WebView failed, WebResourceRequest request, WebResourceError error) {
                    if (failed == probe && request.isForMainFrame()) fail(R.string.webrtc_error);
                }

                @Override
                public boolean onRenderProcessGone(WebView failed, RenderProcessGoneDetail detail) {
                    if (failed == probe) fail(R.string.webrtc_provider_unavailable);
                    return true;
                }
            });
            content.addView(view, new LinearLayout.LayoutParams(1, 1));
            view.loadDataWithBaseURL(LocalWebRtcProbe.BASE_URL, LocalWebRtcProbe.HTML,
                    "text/html", "UTF-8", null);
            main.postDelayed(timeout, SAMPLE_DEADLINE_MILLIS);
            main.postDelayed(poll, POLL_INTERVAL_MILLIS);
        } catch (RuntimeException | LinkageError unavailable) {
            fail(R.string.webrtc_provider_unavailable);
        }
    }

    private void readResult() {
        WebView view = probe;
        if (view == null) return;
        try {
            view.evaluateJavascript(LocalWebRtcProbe.RESULT_EXPRESSION, encoded -> {
                if (probe != view) return;
                if (encoded == null || "null".equals(encoded)) {
                    main.postDelayed(poll, POLL_INTERVAL_MILLIS);
                    return;
                }
                try {
                    showResult(Result.parse(encoded));
                } catch (JSONException invalid) {
                    fail(R.string.webrtc_error);
                }
            });
        } catch (RuntimeException unavailable) {
            fail(R.string.webrtc_provider_unavailable);
        }
    }

    private void showResult(Result result) {
        destroyProbe();
        start.setEnabled(true);
        switch (result.status()) {
            case "complete" -> {
                status.setText(result.total() == 0 ? R.string.webrtc_no_candidates : R.string.webrtc_complete);
                UiTheme.applyBannerTone(this, status, UiTheme.Tone.OK);
            }
            case "timeout" -> {
                status.setText(R.string.webrtc_partial);
                UiTheme.applyBannerTone(this, status, UiTheme.Tone.WARN);
            }
            case "limit" -> {
                status.setText(R.string.webrtc_sample_limit);
                UiTheme.applyBannerTone(this, status, UiTheme.Tone.WARN);
            }
            case "unavailable" -> {
                status.setText(R.string.webrtc_api_unavailable);
                UiTheme.applyBannerTone(this, status, UiTheme.Tone.WARN);
            }
            default -> {
                status.setText(R.string.webrtc_error);
                UiTheme.applyBannerTone(this, status, UiTheme.Tone.DANGER);
            }
        }
        if (result.hasSample()) {
            counts.setText(getString(R.string.webrtc_counts, result.mdns(), result.ipv4(), result.ipv6(),
                    result.otherHost(), result.otherType()));
            TactileMotion.animateReveal(countsBox);
        }
    }

    private void fail(int message) {
        destroyProbe();
        start.setEnabled(true);
        status.setText(message);
        UiTheme.applyBannerTone(this, status, UiTheme.Tone.WARN);
    }

    private void destroyProbe() {
        main.removeCallbacks(poll);
        main.removeCallbacks(timeout);
        WebView view = probe;
        probe = null;
        if (view != null) {
            content.removeView(view);
            view.destroy();
        }
    }

    private record Result(String status, int mdns, int ipv4, int ipv6, int otherHost, int otherType) {
        static Result parse(String encoded) throws JSONException {
            if (encoded.length() > MAX_RESULT_CHARS) throw new JSONException("Oversized result");
            JSONArray values = new JSONArray(encoded);
            if (values.length() != 6 || !(values.get(0) instanceof String state)
                    || !allowedStatus(state)) {
                throw new JSONException("Unexpected result shape");
            }
            int[] counts = new int[5];
            int total = 0;
            for (int index = 0; index < counts.length; index++) {
                if (!(values.get(index + 1) instanceof Integer count)
                        || count < 0 || count > LocalWebRtcProbe.MAX_CANDIDATES) {
                    throw new JSONException("Unexpected candidate count");
                }
                counts[index] = count;
                total += count;
            }
            if (total > LocalWebRtcProbe.MAX_CANDIDATES) throw new JSONException("Too many candidates");
            return new Result(state, counts[0], counts[1], counts[2], counts[3], counts[4]);
        }

        private static boolean allowedStatus(String state) {
            return switch (state) {
                case "complete", "timeout", "limit", "unavailable", "error" -> true;
                default -> false;
            };
        }

        int total() {
            return mdns + ipv4 + ipv6 + otherHost + otherType;
        }

        boolean hasSample() {
            return "complete".equals(status) || "timeout".equals(status) || "limit".equals(status);
        }
    }
}

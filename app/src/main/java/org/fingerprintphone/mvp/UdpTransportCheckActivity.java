package org.fingerprintphone.mvp;

import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.net.InetAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class UdpTransportCheckActivity extends ProductPage {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private EditText endpoint;
    private TextView status;
    private Button send;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout content = page(getText(R.string.udp_probe_title),
                "在当前锁定 VPN 隧道内实测 UDP 443 报文往返。", true);
        LinearLayout sample = card(content);
        UiTheme.sectionTitle(this, sample, "受控回显测试");
        text(sample, getText(R.string.udp_probe_instructions), 13, MUTED);
        endpoint = new EditText(this);
        endpoint.setHint(R.string.udp_probe_endpoint);
        endpoint.setSingleLine();
        endpoint.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        endpoint.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        endpoint.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        endpoint.setSaveEnabled(false);
        endpoint.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        UiTheme.addLabeledInput(this, sample, "受控回显端点（IPv4 或 IPv6）", endpoint);
        send = action(sample, getText(R.string.udp_probe_start), true, this::check);
        status = UiTheme.banner(this, sample, "", UiTheme.Tone.INFO);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        UiTheme.trimLastBottomMargin(sample);

        LinearLayout scopeCard = card(content);
        UiTheme.sectionTitle(this, scopeCard, "测试边界说明");
        text(scopeCard, getText(R.string.udp_probe_scope), 13, MUTED);
        UiTheme.trimLastBottomMargin(scopeCard);
    }

    private void check() {
        if (!send.isEnabled()) return;
        InetAddress address;
        try {
            address = UdpTransportProbe.parseEndpoint(endpoint.getText().toString());
        } catch (IllegalArgumentException invalid) {
            endpoint.setError(getText(R.string.udp_probe_invalid));
            TactileMotion.shakeError(endpoint);
            return;
        }
        send.setEnabled(false);
        endpoint.setEnabled(false);
        status.setText(R.string.udp_probe_working);
        UiTheme.applyBannerTone(this, status, UiTheme.Tone.INFO);
        status.setVisibility(View.VISIBLE);
        VpnController vpn = ((FingerprintApplication) getApplication()).vpnController();
        worker.execute(() -> {
            String message;
            UiTheme.Tone tone;
            try {
                UdpTransportProbe.Result result = vpn.checkUdpTransport(address);
                message = switch (result.outcome()) {
                    case ECHO -> getString(R.string.udp_probe_echo, result.elapsedMillis());
                    case NO_REPLY -> getString(R.string.udp_probe_no_reply);
                    case WRONG_REPLY -> getString(R.string.udp_probe_wrong_reply);
                    case ROUTE_CHANGED -> getString(R.string.udp_probe_route_changed);
                    case SOCKET_ERROR -> getString(R.string.udp_probe_socket_error);
                };
                tone = result.outcome() == UdpTransportProbe.Outcome.ECHO ? UiTheme.Tone.OK : UiTheme.Tone.WARN;
            } catch (VpnController.Failure blocked) {
                message = blocked.getMessage();
                tone = UiTheme.Tone.DANGER;
            } catch (RuntimeException | LinkageError unavailable) {
                message = getString(R.string.udp_probe_socket_error);
                tone = UiTheme.Tone.DANGER;
            }
            String resultText = message;
            UiTheme.Tone resultTone = tone;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                status.setText(resultText);
                UiTheme.applyBannerTone(this, status, resultTone);
                TactileMotion.animateReveal(status);
                endpoint.setEnabled(true);
                send.setEnabled(true);
            });
        });
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}

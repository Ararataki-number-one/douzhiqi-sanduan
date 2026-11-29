package org.fingerprintphone.mvp;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Process;

/** A single system consent flow shared by Apply and Connect. Never prepares VPN in the background. */
abstract class PersonalVpnPage extends ProductPage {
    private static final int CONSENT = 807;
    private Runnable afterConsent;
    private boolean granted;
    private boolean resumed;

    protected abstract void vpnMessage(String message);

    final boolean waitingForVpn() { return afterConsent != null; }

    final void withPersonalVpn(Runnable action) {
        if (waitingForVpn() || !resumed || isFinishing() || isDestroyed()) return;
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        try {
            var net = cm == null ? null : cm.getActiveNetwork();
            var caps = net == null ? null : cm.getNetworkCapabilities(net);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && caps.getOwnerUid() == Process.myUid()) {
                // Already authorized. If ownership changes after this check, establish() will reject it.
                activate(action);
                return;
            }
        } catch (RuntimeException unavailable) {
            vpnMessage("无法核对当前 VPN，请检查系统 VPN 设置。");
            return;
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("连接个人区 VPN")
                .setMessage("Android 同一资料同时使用一个 VPN。继续可能替换其他应用正在使用的个人区 VPN。")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("继续连接", (d, which) -> prepare(action)).create();
        dialog.setOnShowListener(ignored -> UiTheme.tintDialogButtons(dialog));
        dialog.show();
    }

    private void prepare(Runnable action) {
        if (waitingForVpn() || !resumed || isFinishing() || isDestroyed()) return;
        try {
            Intent permission = new ProfileGate(this).preparePersonalVpnForConnection();
            if (permission == null) {
                activate(action);
                return;
            }
            afterConsent = action;
            startActivityForResult(permission, CONSENT);
        } catch (RuntimeException unavailable) {
            afterConsent = null;
            vpnMessage(unavailable instanceof IllegalStateException && unavailable.getMessage() != null
                    ? unavailable.getMessage() : "无法打开 Android VPN 授权，请检查系统 VPN 设置。");
        }
    }

    private void activate(Runnable action) {
        if (!PersonalRouteAccess.isEnabled(this) && !PersonalRouteAccess.setEnabled(this, true)) {
            vpnMessage("未能启用个人区线路。请重试。");
            return;
        }
        action.run();
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        resumed = true;
        continueGrantedAction();
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != CONSENT) return;
        if (result != RESULT_OK || afterConsent == null) {
            afterConsent = null;
            vpnMessage(result != RESULT_OK ? "VPN 授权已取消。" : "VPN 已授权，请再次确认当前操作。");
            return;
        }
        granted = true;
        continueGrantedAction();
    }

    private void continueGrantedAction() {
        if (!resumed || !granted || afterConsent == null || isFinishing() || isDestroyed()) return;
        Runnable next = afterConsent;
        granted = false;
        afterConsent = null;
        activate(next);
    }
}

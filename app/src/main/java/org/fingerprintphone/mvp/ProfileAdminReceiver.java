package org.fingerprintphone.mvp;

import android.app.admin.DeviceAdminReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

/** Receives Android's protected callback after a new work profile is provisioned. */
public final class ProfileAdminReceiver extends DeviceAdminReceiver {
    private static final String TAG = "FingerprintPhoneProfile";
    private static final int MAX_ATTEMPTS = 3;
    private static final long RETRY_BUDGET_MILLIS = 3_000;

    @Override
    public void onProfileProvisioningComplete(Context context, Intent intent) {
        PendingResult result = goAsync();
        Context app = context.getApplicationContext();
        long deadline = SystemClock.elapsedRealtime() + RETRY_BUDGET_MILLIS;
        new Thread(() -> activateProfile(app, intent, result, deadline), "work-profile-activation").start();
    }

    private void activateProfile(Context context, Intent intent, PendingResult result, long deadline) {
        try {
            ProfileGate gate = new ProfileGate(context);
            for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
                try {
                    gate.completeProvisioning(intent);
                    return;
                } catch (RuntimeException unavailable) {
                    long delay = attempt * 200L;
                    if (attempt == MAX_ATTEMPTS || SystemClock.elapsedRealtime() + delay >= deadline) break;
                    SystemClock.sleep(delay);
                }
            }
            Log.w(TAG, "Android rejected work profile activation or binding.");
        } finally {
            result.finish();
        }
    }
}

package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

/** A positive, version- and target-specific review is never inherited across upgrades or target swaps. */
final class ReverificationState {
    private static final String STORE = "route_review_v1";
    private static final String REVIEWED_VERSION = "reviewed_version";
    private static final String REVIEWED_TARGET = "reviewed_target";

    private ReverificationState() {}

    static synchronized boolean isRequired(Context context) {
        long installed = installedVersion(context);
        String target = targetState(context);
        SharedPreferences data = preferences(context);
        return installed < 0 || target == null || data.getLong(REVIEWED_VERSION, -1) != installed
                || !target.equals(data.getString(REVIEWED_TARGET, null));
    }

    static synchronized boolean require(Context context) {
        return preferences(context).edit().remove(REVIEWED_VERSION).remove(REVIEWED_TARGET).commit();
    }

    static synchronized boolean confirm(Context context) {
        long installed = installedVersion(context);
        String target = targetState(context);
        return installed >= 0 && target != null && preferences(context).edit()
                .putLong(REVIEWED_VERSION, installed).putString(REVIEWED_TARGET, target).commit();
    }

    private static String targetState(Context context) {
        try {
            PersonalTargetApp app = PersonalTargetApp.selected(context);
            PackageManager pm = context.getPackageManager();
            var primary = pm.getPackageInfo(app.primaryPackage, 0);
            String state = app.id + ":" + primary.getLongVersionCode() + ":" + primary.lastUpdateTime;
            if (app.hostPackage != null) {
                var host = pm.getPackageInfo(app.hostPackage, 0);
                state = state + ":" + host.getLongVersionCode() + ":" + host.lastUpdateTime;
            }
            return state;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return null;
        }
    }

    private static long installedVersion(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return -1;
        }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getApplicationContext().getSharedPreferences(STORE, Context.MODE_PRIVATE);
    }
}

package org.fingerprintphone.mvp;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.PatternMatcher;

public final class FingerprintApplication extends Application {
    private VpnController controller;

    @Override
    public void onCreate() {
        super.onCreate();
        controller = new VpnController(this);
        IntentFilter packageChanges = new IntentFilter();
        packageChanges.addAction(Intent.ACTION_PACKAGE_ADDED);
        packageChanges.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packageChanges.addAction(Intent.ACTION_PACKAGE_REPLACED);
        packageChanges.addAction(Intent.ACTION_PACKAGE_CHANGED);
        packageChanges.addDataScheme("package");
        for (String packageName : WorkNetworkApps.watchedPackages()) {
            packageChanges.addDataSchemeSpecificPart(packageName, PatternMatcher.PATTERN_LITERAL);
        }
        BroadcastReceiver observer = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent.getData() == null) return;
                String packageName = intent.getData().getSchemeSpecificPart();
                if (WorkNetworkApps.watchedPackages().contains(packageName))
                    controller.onApprovedPackagesChanged(intent.getAction(), packageName);
            }
        };
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(observer, packageChanges, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(observer, packageChanges);
    }

    VpnController vpnController() {
        return controller;
    }
}

package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;

import java.util.Map;
import java.util.WeakHashMap;

/** Separate, explicit approval to include one complete browser app in the personal VPN. */
final class PersonalLoginBrowser {
    static final String CHROME = "com.android.chrome";
    static final String BRAVE = "com.brave.browser";
    private static final String CUSTOM_TABS = "android.support.customtabs.action.CustomTabsService";
    private static final String PREFERENCES = "personal_login_browser_v1";
    private static final String PACKAGE = "package";
    private static final String UID = "uid";
    private static final Object LOCK = new Object();
    private static final Map<SharedPreferences, Approval> ROLLBACK_OVERRIDES = new WeakHashMap<>();

    record Browser(String packageName, int uid, String name) {}
    enum DefaultBrowserStatus { READY, UNSUPPORTED_DEFAULT, UNTRUSTED_INSTALL, CUSTOM_TABS_UNAVAILABLE, UNAVAILABLE }
    private record Inspection(Browser browser, DefaultBrowserStatus status) {}
    private record Approval(String packageName, int uid) {}

    private PersonalLoginBrowser() {}

    static boolean isSupportedPackage(String name) {
        return CHROME.equals(name) || BRAVE.equals(name);
    }

    static Browser defaultBrowser(Context context) {
        return defaultInspection(context).browser();
    }

    static DefaultBrowserStatus defaultBrowserStatus(Context context) {
        return defaultInspection(context).status();
    }

    private static Inspection defaultInspection(Context context) {
        return PersonalRouteAccess.isAvailable(context) ? inspect(context, null)
                : new Inspection(null, DefaultBrowserStatus.UNAVAILABLE);
    }

    /** The stored choice is useful to explain a disabled app or a change of default handler. */
    static String selectedPackage(Context context) {
        if (!PersonalRouteAccess.isAvailable(context)) return null;
        synchronized (LOCK) {
            try {
                return readApproval(preferences(context)).packageName();
            } catch (RuntimeException unavailable) {
                return null;
            }
        }
    }

    /** A default-browser change does not expand or replace the already approved package. */
    static Browser selected(Context context) {
        if (!PersonalRouteAccess.isAvailable(context)) return null;
        synchronized (LOCK) {
            try {
                Approval approval = readApproval(preferences(context));
                String name = approval.packageName();
                if (name == null) return null;
                Browser browser = inspect(context, name).browser();
                return browser != null && browser.uid() == approval.uid() ? browser : null;
            } catch (RuntimeException unavailable) {
                return null;
            }
        }
    }

    /** Apply a user's confirmed selection only if that exact app is still the current default. */
    static boolean setSelectedPackage(Context context, String expectedDefaultPackage) {
        if (expectedDefaultPackage == null) return clear(context);
        if (!isSupportedPackage(expectedDefaultPackage) || !PersonalRouteAccess.isAvailable(context)) return false;
        synchronized (LOCK) {
            Browser browser = inspect(context, null).browser();
            return browser != null && expectedDefaultPackage.equals(browser.packageName()) && save(context, browser);
        }
    }

    static boolean clear(Context context) {
        if (!PersonalRouteAccess.isAvailable(context)) return false;
        synchronized (LOCK) {
            return save(context, null);
        }
    }

    private static Inspection inspect(Context context, String packageName) {
        try {
            // A synthetic HTTPS link identifies the Android handler without launching it or sending a request.
            Intent web = new Intent(Intent.ACTION_VIEW, Uri.parse("https://personal-login-browser-check.invalid/"))
                    .addCategory(Intent.CATEGORY_BROWSABLE);
            if (packageName != null) web.setPackage(packageName);
            PackageManager packages = context.getPackageManager();
            var resolved = packages.resolveActivity(web, PackageManager.MATCH_DEFAULT_ONLY);
            if (resolved == null || resolved.activityInfo == null)
                return new Inspection(null, DefaultBrowserStatus.UNSUPPORTED_DEFAULT);
            var activity = resolved.activityInfo;
            String name = activity.packageName;
            if (!isSupportedPackage(name) || (packageName != null && !packageName.equals(name)))
                return new Inspection(null, DefaultBrowserStatus.UNSUPPORTED_DEFAULT);
            var app = activity.applicationInfo;
            if (!activity.enabled || !activity.exported || app == null || !app.enabled
                    || (app.flags & ApplicationInfo.FLAG_SUSPENDED) != 0)
                return new Inspection(null, DefaultBrowserStatus.UNAVAILABLE);
            if (!WorkNetworkApps.hasTrustedLoginBrowser(packages, name))
                return new Inspection(null, DefaultBrowserStatus.UNTRUSTED_INSTALL);
            int uid = app.uid;
            if (!PersonalRouteAccess.hasDedicatedCurrentUserUid(packages, name, uid))
                return new Inspection(null, DefaultBrowserStatus.UNAVAILABLE);
            var tabs = packages.resolveService(new Intent(CUSTOM_TABS).setPackage(name), 0);
            if (tabs == null || tabs.serviceInfo == null)
                return new Inspection(null, DefaultBrowserStatus.CUSTOM_TABS_UNAVAILABLE);
            var service = tabs.serviceInfo;
            if (!name.equals(service.packageName) || !service.enabled || !service.exported
                    || service.applicationInfo == null || service.applicationInfo.uid != uid)
                return new Inspection(null, DefaultBrowserStatus.CUSTOM_TABS_UNAVAILABLE);
            return new Inspection(new Browser(name, uid, CHROME.equals(name) ? "Chrome" : "Brave"),
                    DefaultBrowserStatus.READY);
        } catch (RuntimeException unavailable) {
            return new Inspection(null, DefaultBrowserStatus.UNAVAILABLE);
        }
    }

    private static boolean save(Context context, Browser browser) {
        SharedPreferences settings;
        Approval previous;
        try {
            settings = preferences(context);
            previous = readApproval(settings);
        } catch (RuntimeException unavailable) {
            return false;
        }
        Approval requested = browser == null ? new Approval(null, -1) : new Approval(browser.packageName(), browser.uid());
        try {
            if (writeApproval(settings, requested)) {
                ROLLBACK_OVERRIDES.remove(settings);
                return true;
            }
        } catch (RuntimeException unavailable) {
            // The failed commit may have changed Android's in-memory preference values.
        }

        ROLLBACK_OVERRIDES.put(settings, previous);
        try {
            if (writeApproval(settings, previous)) ROLLBACK_OVERRIDES.remove(settings);
        } catch (RuntimeException unavailable) {
            // Readers in this process continue to see the last approved choice.
        }
        return false;
    }

    private static boolean writeApproval(SharedPreferences settings, Approval approval) {
        var edit = settings.edit();
        if (approval.packageName() == null) edit.remove(PACKAGE).remove(UID);
        else edit.putString(PACKAGE, approval.packageName()).putInt(UID, approval.uid());
        return edit.commit();
    }

    private static Approval readApproval(SharedPreferences settings) {
        Approval previous = ROLLBACK_OVERRIDES.get(settings);
        if (previous != null) return previous;
        String configured = settings.getString(PACKAGE, null);
        if (!isSupportedPackage(configured)) return new Approval(null, -1);
        try {
            return new Approval(configured, settings.getInt(UID, -1));
        } catch (ClassCastException invalidUid) {
            return new Approval(configured, -1);
        }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }
}

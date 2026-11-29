package org.fingerprintphone.mvp;

import android.Manifest;
import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.app.admin.PackagePolicy;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Profile-owner controls for the work user created and bound by this app. */
final class WorkPrivacyPolicy {
    static final String CHROME_PACKAGE = "com.android.chrome";
    // Exact optional first-party OEM apps. Never hide by manufacturer or package prefix.
    private static final List<String> OEM_CANDIDATES = List.of(
            "com.mi.globalbrowser", "com.miui.videoplayer", "com.sec.android.app.sbrowser");
    private static final List<String> CONTROLLED_APPS = List.of(ProfileGate.TARGET_PACKAGE, CHROME_PACKAGE);
    private static final Object POLICY_WRITES = new Object();
    private static final String PREFERENCES = "work_privacy_policy";
    private static final String CAMERA_ASK = "camera_ask";
    private static final String MICROPHONE_ASK = "microphone_ask";
    private static final String CLEAR_CLIPBOARD = "clear_clipboard";
    private static final String OWN_FILTERS_CLEARED = "own_filters_cleared";
    private static final String[] LOCATION_PERMISSIONS = {Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION};
    private static final String[] CONTACT_PERMISSIONS = {Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS};

    private final Context context;
    private final ProfileGate gate;
    private final DevicePolicyManager policy;
    private final UserManager users;
    private final PackageManager packages;
    private final ComponentName admin;

    WorkPrivacyPolicy(Context context) {
        this.context = context.getApplicationContext();
        gate = new ProfileGate(this.context);
        policy = this.context.getSystemService(DevicePolicyManager.class);
        users = this.context.getSystemService(UserManager.class);
        packages = this.context.getPackageManager();
        admin = gate.adminComponent();
    }

    Snapshot applyBaseline() {
        requireBoundWorkProfile();
        applyProfileControls();
        return snapshot();
    }

    /** Called only after Android's protected provisioning result has been durably staged. */
    void applyDuringProvisioning() {
        if (!gate.isPendingWorkProfileActivation()) throw new IllegalStateException("尚未确认工作资料激活记录。");
        applyProfileControls();
    }

    private void applyProfileControls() {
        synchronized (POLICY_WRITES) {
            applyProfileControlsLocked();
        }
    }

    private void applyProfileControlsLocked() {
        attempt(() -> policy.addUserRestriction(admin, UserManager.DISALLOW_CROSS_PROFILE_COPY_PASTE));
        attempt(() -> policy.addUserRestriction(admin, UserManager.DISALLOW_SHARE_INTO_MANAGED_PROFILE));
        attempt(() -> policy.addUserRestriction(admin, UserManager.DISALLOW_SHARE_LOCATION));
        attempt(() -> policy.clearUserRestriction(admin, UserManager.ALLOW_PARENT_PROFILE_APP_LINKING));
        attempt(() -> policy.setCrossProfilePackages(admin, Set.of()));
        attempt(() -> new WorkPhotoImportBridge(context).resetForPrivacyBaseline());
        attempt(() -> {
            policy.clearCrossProfileIntentFilters(admin);
            preferences().edit().putBoolean(OWN_FILTERS_CLEARED, true).commit();
        });
        attempt(this::blockContacts);
        attempt(() -> policy.setBluetoothContactSharingDisabled(admin, true));
        for (String permission : LOCATION_PERMISSIONS) {
            attempt(() -> applyPermission(permission, false));
        }
        for (String permission : CONTACT_PERMISSIONS) {
            attempt(() -> applyPermission(permission, false));
        }
        attempt(() -> applyPermission(Manifest.permission.CAMERA, option(CAMERA_ASK)));
        attempt(() -> applyPermission(Manifest.permission.RECORD_AUDIO, option(MICROPHONE_ASK)));
        for (String packageName : OEM_CANDIDATES) {
            attempt(() -> hideOemCandidate(packageName));
        }
    }

    Snapshot snapshot() {
        if (!gate.isBoundWorkProfile()) return Snapshot.unbound();
        boolean clipboardOutBlocked = effectiveRestriction(UserManager.DISALLOW_CROSS_PROFILE_COPY_PASTE);
        boolean inboundShareBlocked = effectiveRestriction(UserManager.DISALLOW_SHARE_INTO_MANAGED_PROFILE);
        boolean contactsBlocked = verifies(this::crossProfileContactsBlocked)
                && verifies(() -> policy.getBluetoothContactSharingDisabled(admin))
                && Arrays.stream(CONTACT_PERMISSIONS).allMatch(this::permissionDeniedIfRequested);
        boolean parentLinkingBlocked = verifies(() ->
                !users.hasUserRestriction(UserManager.ALLOW_PARENT_PROFILE_APP_LINKING)
                        && policy.getCrossProfilePackages(admin).isEmpty() && option(OWN_FILTERS_CLEARED));
        PermissionMode location = effectiveRestriction(UserManager.DISALLOW_SHARE_LOCATION)
                && Arrays.stream(LOCATION_PERMISSIONS).allMatch(this::permissionDeniedIfRequested)
                ? PermissionMode.DENIED : PermissionMode.UNAVAILABLE;
        PermissionMode camera = permissionMode(Manifest.permission.CAMERA);
        PermissionMode microphone = permissionMode(Manifest.permission.RECORD_AUDIO);
        boolean cameraMayAsk = option(CAMERA_ASK);
        boolean microphoneMayAsk = option(MICROPHONE_ASK);
        OemStatus oem = oemStatus();
        boolean ready = clipboardOutBlocked && inboundShareBlocked && contactsBlocked && parentLinkingBlocked
                && location == PermissionMode.DENIED && matchesChoice(camera, cameraMayAsk)
                && matchesChoice(microphone, microphoneMayAsk) && oem.verified && oem.hidden == oem.screened;
        return new Snapshot(true, clipboardOutBlocked, inboundShareBlocked, contactsBlocked, parentLinkingBlocked,
                location, camera, microphone, cameraMayAsk, microphoneMayAsk, option(CLEAR_CLIPBOARD),
                oem.screened, oem.hidden, oem.verified, ready);
    }

    void requireReady() {
        if (!snapshot().ready()) throw new IllegalStateException("请在工作资料应用并核验隐私基线。");
    }

    Snapshot setCameraMayAsk(boolean allow) {
        return changePermission(Manifest.permission.CAMERA, CAMERA_ASK, allow);
    }

    Snapshot setMicrophoneMayAsk(boolean allow) {
        return changePermission(Manifest.permission.RECORD_AUDIO, MICROPHONE_ASK, allow);
    }

    Snapshot setClearClipboardOnFocus(boolean enabled) {
        requireBoundWorkProfile();
        if (!preferences().edit().putBoolean(CLEAR_CLIPBOARD, enabled).commit()) {
            throw new IllegalStateException("无法保存工作资料剪贴板设置。");
        }
        return snapshot();
    }

    boolean clearClipboardOnWindowFocus(Activity activity) {
        if (!gate.isBoundWorkProfile() || !option(CLEAR_CLIPBOARD) || !activity.hasWindowFocus()
                || !effectiveRestriction(UserManager.DISALLOW_CROSS_PROFILE_COPY_PASTE)) return false;
        return verifies(() -> {
            ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
            if (clipboard == null) return false;
            clipboard.clearPrimaryClip();
            return true;
        });
    }

    void openLanguageSettings(Activity activity, boolean forChrome) {
        requireBoundWorkProfile();
        if (Build.VERSION.SDK_INT < 33) throw new IllegalStateException("单应用语言设置需要 Android 13 或以上版本。");
        openAppSettings(activity, Settings.ACTION_APP_LOCALE_SETTINGS, forChrome);
    }

    void openPermissionSettings(Activity activity, boolean forChrome) {
        requireBoundWorkProfile();
        openAppSettings(activity, Settings.ACTION_APPLICATION_DETAILS_SETTINGS, forChrome);
    }

    void openDefaultBrowserSettings(Activity activity) {
        requireBoundWorkProfile();
        openWorkSettings(activity, new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
    }

    private void openAppSettings(Activity activity, String action, boolean forChrome) {
        String packageName = forChrome ? CHROME_PACKAGE : ProfileGate.TARGET_PACKAGE;
        if (workPackage(packageName, 0) == null) throw new IllegalStateException("此应用尚未安装在工作资料中。");
        openWorkSettings(activity, new Intent(action, Uri.fromParts("package", packageName, null)));
    }

    private void openWorkSettings(Activity activity, Intent intent) {
        ResolveInfo target = packages.resolveActivity(intent,
                PackageManager.MATCH_DEFAULT_ONLY | PackageManager.MATCH_SYSTEM_ONLY);
        if (target == null || target.activityInfo == null || !target.activityInfo.exported
                || !belongsToWorkUser(target.activityInfo.applicationInfo)
                || !isSystemApp(target.activityInfo.applicationInfo)
                || "android".equals(target.activityInfo.packageName)) {
            throw new IllegalStateException("当前 Android 工作资料未提供对应系统设置入口。");
        }
        try {
            activity.startActivity(intent.setComponent(new ComponentName(target.activityInfo.packageName,
                    target.activityInfo.name)));
        } catch (RuntimeException unavailable) {
            throw new IllegalStateException("无法打开当前工作资料的系统设置。");
        }
    }

    private Snapshot changePermission(String permission, String optionKey, boolean allow) {
        requireBoundWorkProfile();
        synchronized (POLICY_WRITES) {
            try {
                applyPermission(permission, allow);
                if (!matchesChoice(permissionMode(permission), allow)
                        || !preferences().edit().putBoolean(optionKey, allow).commit()) {
                    throw new IllegalStateException();
                }
                return snapshot();
            } catch (RuntimeException unavailable) {
                attempt(() -> applyPermission(permission, false));
                preferences().edit().putBoolean(optionKey, false).apply();
                throw new IllegalStateException("Android 未确认权限设置。请在工作资料中重新应用隐私基线。");
            }
        }
    }

    private void applyPermission(String permission, boolean allow) {
        int target = allow ? DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
                : DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED;
        for (String packageName : CONTROLLED_APPS) {
            PackageInfo app = workPackage(packageName, PackageManager.GET_PERMISSIONS);
            if (declares(app, permission)) policy.setPermissionGrantState(admin, packageName, permission, target);
        }
    }

    private PermissionMode permissionMode(String permission) {
        boolean installed = false;
        PermissionMode mode = null;
        try {
            for (String packageName : CONTROLLED_APPS) {
                PackageInfo app = workPackage(packageName, PackageManager.GET_PERMISSIONS);
                if (app == null) continue;
                installed = true;
                if (!declares(app, permission)) continue;
                int state = policy.getPermissionGrantState(admin, packageName, permission);
                PermissionMode current;
                if (state == DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
                        && packages.checkPermission(permission, packageName) == PackageManager.PERMISSION_DENIED) {
                    current = PermissionMode.DENIED;
                } else if (state == DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT) {
                    current = PermissionMode.ASK;
                } else {
                    return PermissionMode.UNAVAILABLE;
                }
                if (mode != null && mode != current) return PermissionMode.UNAVAILABLE;
                mode = current;
            }
        } catch (RuntimeException unavailable) {
            return PermissionMode.UNAVAILABLE;
        }
        return mode != null ? mode : installed ? PermissionMode.NOT_REQUESTED : PermissionMode.NOT_INSTALLED;
    }

    private boolean permissionDeniedIfRequested(String permission) {
        return matchesChoice(permissionMode(permission), false);
    }

    private static boolean matchesChoice(PermissionMode mode, boolean allow) {
        return mode == (allow ? PermissionMode.ASK : PermissionMode.DENIED)
                || mode == PermissionMode.NOT_INSTALLED || mode == PermissionMode.NOT_REQUESTED;
    }

    @SuppressWarnings("deprecation")
    private void blockContacts() {
        if (Build.VERSION.SDK_INT >= 34) {
            PackagePolicy none = new PackagePolicy(PackagePolicy.PACKAGE_POLICY_ALLOWLIST, Set.of());
            policy.setManagedProfileContactsAccessPolicy(none);
            policy.setManagedProfileCallerIdAccessPolicy(none);
        } else {
            policy.setCrossProfileContactsSearchDisabled(admin, true);
            policy.setCrossProfileCallerIdDisabled(admin, true);
        }
    }

    @SuppressWarnings("deprecation")
    private boolean crossProfileContactsBlocked() {
        if (Build.VERSION.SDK_INT >= 34) {
            return emptyAllowlist(policy.getManagedProfileContactsAccessPolicy())
                    && emptyAllowlist(policy.getManagedProfileCallerIdAccessPolicy());
        }
        return policy.getCrossProfileContactsSearchDisabled(admin) && policy.getCrossProfileCallerIdDisabled(admin);
    }

    @android.annotation.TargetApi(34)
    private static boolean emptyAllowlist(PackagePolicy value) {
        return value != null && value.getPolicyType() == PackagePolicy.PACKAGE_POLICY_ALLOWLIST
                && value.getPackageNames().isEmpty();
    }

    private void hideOemCandidate(String packageName) {
        if (!eligibleOemCandidate(packageName) || policy.isApplicationHidden(admin, packageName)) return;
        policy.setApplicationHidden(admin, packageName, true);
    }

    private boolean eligibleOemCandidate(String packageName) {
        PackageInfo candidate = workPackage(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES);
        return candidate != null && isSystemApp(candidate.applicationInfo);
    }

    private OemStatus oemStatus() {
        int screened = 0;
        int hidden = 0;
        try {
            for (String candidate : OEM_CANDIDATES) {
                if (!eligibleOemCandidate(candidate)) continue;
                screened++;
                if (policy.isApplicationHidden(admin, candidate)) hidden++;
            }
            return new OemStatus(screened, hidden, true);
        } catch (RuntimeException unavailable) {
            return new OemStatus(screened, hidden, false);
        }
    }

    private PackageInfo workPackage(String packageName, int flags) {
        try {
            PackageInfo app = packages.getPackageInfo(packageName, flags);
            return belongsToWorkUser(app.applicationInfo) ? app : null;
        } catch (PackageManager.NameNotFoundException missing) {
            return null;
        }
    }

    private static boolean belongsToWorkUser(ApplicationInfo info) {
        return info != null && (info.flags & ApplicationInfo.FLAG_INSTALLED) != 0
                && UserHandle.getUserHandleForUid(info.uid).equals(Process.myUserHandle());
    }

    private static boolean isSystemApp(ApplicationInfo info) {
        return (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
    }

    private static boolean declares(PackageInfo info, String permission) {
        return info != null && info.requestedPermissions != null
                && Arrays.asList(info.requestedPermissions).contains(permission);
    }

    private boolean effectiveRestriction(String name) {
        return verifies(() -> users.hasUserRestriction(name));
    }

    private boolean option(String key) {
        return verifies(() -> preferences().getBoolean(key, false));
    }

    private SharedPreferences preferences() {
        return context.createDeviceProtectedStorageContext().getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    private void requireBoundWorkProfile() {
        if (!gate.isBoundWorkProfile()) throw new IllegalStateException("请在已绑定的工作资料中操作。");
    }

    private static void attempt(Runnable control) {
        try {
            control.run();
        } catch (RuntimeException unavailable) {
            // Each control is read back independently; one unsupported control must not skip the others.
        }
    }

    private static boolean verifies(BooleanSupplier check) {
        try {
            return check.getAsBoolean();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    enum PermissionMode { DENIED, ASK, NOT_INSTALLED, NOT_REQUESTED, UNAVAILABLE }

    private record OemStatus(int screened, int hidden, boolean verified) {}

    record Snapshot(boolean workOwner, boolean clipboardOutBlocked, boolean inboundShareBlocked,
                    boolean contactsBlocked, boolean parentLinkingBlocked, PermissionMode location,
                    PermissionMode camera, PermissionMode microphone, boolean cameraMayAsk,
                    boolean microphoneMayAsk, boolean clearClipboardOnFocus,
                    int oemScreened, int oemHidden, boolean oemVerified, boolean ready) {
        static Snapshot unbound() {
            return new Snapshot(false, false, false, false, false, PermissionMode.UNAVAILABLE,
                    PermissionMode.UNAVAILABLE, PermissionMode.UNAVAILABLE, false, false, false, 0, 0, false, false);
        }
    }
}

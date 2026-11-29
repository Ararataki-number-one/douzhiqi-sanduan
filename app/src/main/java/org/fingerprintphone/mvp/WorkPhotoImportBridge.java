package org.fingerprintphone.mvp;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PatternMatcher;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** One explicit personal-to-work exception for a bounded, sanitized photo. */
final class WorkPhotoImportBridge {
    static final String MIME = "application/vnd.douzhiqi-sanduan.photo";
    static final String EXTRA_CODE = "work_photo_code";
    private static final String ACTION_SUFFIX = ".action.IMPORT_WORK_PHOTO";
    private static final String WORK_FORWARDER = "com.android.internal.app.ForwardIntentToManagedProfile";
    private static final String PREFS = "work_photo_import_session";
    private static final String CODE = "code";
    private static final String ARMED_AT = "armed_at";
    private static final String BOOT = "boot";
    private static final String ATTEMPTS = "attempts";
    private static final long VALID_MILLIS = 5 * 60_000;
    private static final int MAX_WRONG_ATTEMPTS = 3;
    private static final Object SESSION_LOCK = new Object();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Context context;
    private final ProfileGate gate;
    private final DevicePolicyManager policy;
    private final UserManager users;
    private final ComponentName receiver;

    WorkPhotoImportBridge(Context context) {
        this.context = context.getApplicationContext();
        gate = new ProfileGate(this.context);
        policy = this.context.getSystemService(DevicePolicyManager.class);
        users = this.context.getSystemService(UserManager.class);
        receiver = new ComponentName(this.context, WorkPhotoReceiveActivity.class);
    }

    String arm() {
        requireWorkOwner();
        new WorkPrivacyPolicy(context).requireReady();
        requireGenericSharingBlocked();
        synchronized (SESSION_LOCK) {
            int boot = bootCount();
            if (boot < 0) throw new IllegalStateException("Android 未提供可核验的导入时限。");
            if (!disarmLocked()) throw new IllegalStateException("系统未确认旧的照片导入入口已关闭。");
            String code = String.format(Locale.ROOT, "%08d", RANDOM.nextInt(100_000_000));
            IntentFilter filter = new IntentFilter(action(context));
            filter.addCategory(Intent.CATEGORY_DEFAULT);
            try {
                filter.addDataType(MIME);
                filter.addDataScheme("content");
                filter.addDataAuthority(WorkPhotoImportProvider.authority(context), null);
                filter.addDataPath(WorkPhotoImportProvider.PHOTO_PATH, PatternMatcher.PATTERN_PREFIX);
                if (!preferences().edit().putString(CODE, code).putInt(BOOT, boot)
                        .putLong(ARMED_AT, SystemClock.elapsedRealtime()).putInt(ATTEMPTS, 0).commit()) {
                    throw new IllegalStateException();
                }
                context.getPackageManager().setComponentEnabledSetting(receiver,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
                // The flag names the receiving profile: work receives an intent sent from personal.
                policy.addCrossProfileIntentFilter(gate.adminComponent(), filter,
                        DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT);
            } catch (RuntimeException | IntentFilter.MalformedMimeTypeException unavailable) {
                disarmLocked();
                throw new IllegalStateException("Android 未能打开限时的单张照片导入入口。");
            }
            new Handler(Looper.getMainLooper()).postDelayed(() -> expire(code), VALID_MILLIS);
            return code;
        }
    }

    String activeCode() {
        if (!gate.isBoundWorkProfile()) return null;
        synchronized (SESSION_LOCK) {
            String code = preferences().getString(CODE, null);
            if (code != null && !isCurrentLocked()) {
                disarmLocked();
                return null;
            }
            return code;
        }
    }

    void cancel() {
        requireWorkOwner();
        synchronized (SESSION_LOCK) {
            if (!disarmLocked()) throw new IllegalStateException("系统未确认照片导入入口已关闭。");
        }
    }

    /** The protected receiving activity exchanges the code for one work-side photo write. */
    boolean consume(String providedCode) {
        requireWorkOwner();
        requireGenericSharingBlocked();
        synchronized (SESSION_LOCK) {
            if (!isCurrentLocked()) {
                disarmLocked(false);
                return false;
            }
            SharedPreferences stored = preferences();
            String code = stored.getString(CODE, "");
            if (!validCode(providedCode) || !MessageDigest.isEqual(code.getBytes(StandardCharsets.US_ASCII),
                    providedCode.getBytes(StandardCharsets.US_ASCII))) {
                int attempts = stored.getInt(ATTEMPTS, 0) + 1;
                if (attempts >= MAX_WRONG_ATTEMPTS || !stored.edit().putInt(ATTEMPTS, attempts).commit()) {
                    disarmLocked(false);
                }
                return false;
            }
            // Close the route and consume the code now. Keep the receipt window alive until it exits.
            return disarmLocked(false);
        }
    }

    void closeConsumedReceiver() {
        if (!gate.isVerifiedProfileOwner()) return;
        synchronized (SESSION_LOCK) {
            if (!preferences().contains(CODE)) {
                try {
                    disableReceiver();
                } catch (RuntimeException ignored) {
                    // The consumed code and forwarding rule are already closed.
                }
            }
        }
    }

    /** Called by privacy repair before it clears the device owner's custom intent filters. */
    void resetForPrivacyBaseline() {
        if (!gate.isVerifiedProfileOwner()) return;
        synchronized (SESSION_LOCK) {
            disarmLocked();
        }
    }

    static String action(Context context) {
        return context.getPackageName() + ACTION_SUFFIX;
    }

    static boolean validCode(String value) {
        return value != null && value.matches("[0-9]{8}");
    }

    static boolean sendFromPersonal(Activity activity, String code, Uri uri) {
        UserManager users = activity.getSystemService(UserManager.class);
        if (users == null || users.isManagedProfile() || !validCode(code)
                || !WorkPhotoImportProvider.isPhotoUri(activity, uri)) return false;
        Intent handoff = new Intent(action(activity)).setDataAndType(uri, MIME).addCategory(Intent.CATEGORY_DEFAULT);
        ResolveInfo destination = activity.getPackageManager().resolveActivity(handoff,
                PackageManager.MATCH_DEFAULT_ONLY);
        if (destination == null || destination.activityInfo == null || !destination.activityInfo.exported
                || !"android".equals(destination.activityInfo.packageName)
                || !WORK_FORWARDER.equals(destination.activityInfo.name)
                || (destination.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0) {
            return false;
        }
        // Android resolves the original intent, then independently checks whether its policy
        // permits forwarding. Pin that checked system activity to avoid a local resolver race.
        handoff.setComponent(new ComponentName(destination.activityInfo.packageName, destination.activityInfo.name))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(EXTRA_CODE, code);
        try {
            activity.startActivity(handoff);
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void expire(String code) {
        if (!gate.isVerifiedProfileOwner()) return;
        synchronized (SESSION_LOCK) {
            if (code.equals(preferences().getString(CODE, null)) && !isCurrentLocked()) disarmLocked();
        }
    }

    private boolean isCurrentLocked() {
        SharedPreferences stored = preferences();
        long start = stored.getLong(ARMED_AT, -1);
        long now = SystemClock.elapsedRealtime();
        int boot = bootCount();
        return start >= 0 && now >= start && now - start < VALID_MILLIS && boot >= 0
                && boot == stored.getInt(BOOT, -1) && validCode(stored.getString(CODE, null));
    }

    private boolean disarmLocked() {
        return disarmLocked(true);
    }

    private boolean disarmLocked(boolean closeReceiver) {
        boolean cleared = preferences().edit().clear().commit();
        try {
            policy.clearCrossProfileIntentFilters(gate.adminComponent());
        } catch (RuntimeException unavailable) {
            cleared = false;
        }
        if (closeReceiver) {
            try {
                disableReceiver();
            } catch (RuntimeException unavailable) {
                cleared = false;
            }
        }
        return cleared;
    }

    private void disableReceiver() {
        context.getPackageManager().setComponentEnabledSetting(receiver,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
    }

    private int bootCount() {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    private SharedPreferences preferences() {
        return context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private void requireWorkOwner() {
        if (!gate.isBoundWorkProfile()) throw new IllegalStateException("请先打开本应用创建的工作资料。");
    }

    private void requireGenericSharingBlocked() {
        if (users == null || !users.hasUserRestriction(UserManager.DISALLOW_SHARE_INTO_MANAGED_PROFILE)) {
            throw new IllegalStateException("先核验常规跨资料分享已阻断，再导入照片。");
        }
    }
}

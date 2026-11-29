package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.PersistableBundle;

import org.json.JSONException;
import org.json.JSONObject;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Local environment display preferences. Physical work-profile ownership stays in ProfileGate. */
final class EnvironmentStore {
    private static final String TARGET = "com.openai.chatgpt";
    private static final String PREFERENCES = "environment_metadata_v1";
    private static final String NAME = "name";
    private static final String GROUP = "group";
    private static final String EXPECTED_ZONE = "expectedTimeZone";
    private static final String STRICT_ZONE = "strictTimeZone";
    private static final String ENVIRONMENT_ID = "environmentId";
    private static final String PROFILE_SEED = "environment_provisioning_seed_v1";
    private static final String LABEL_DEFAULT = "ChatGPT · 专用环境";
    private static final String GROUP_DEFAULT = "AI 工具";
    private static final Object METADATA_LOCK = new Object();

    private final Context app;
    private final SharedPreferences data;

    EnvironmentStore(Context context) {
        app = context.getApplicationContext();
        data = app.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        applyProvisionedIdentity(app);
    }

    String name() { return data.getString(NAME, LABEL_DEFAULT); }

    String group() { return data.getString(GROUP, GROUP_DEFAULT); }

    String expectedTimeZone() { return data.getString(EXPECTED_ZONE, ""); }

    boolean strictTimeZone() { return data.getBoolean(STRICT_ZONE, false); }

    boolean timezoneMatches() {
        String expected = expectedTimeZone();
        return expected.isEmpty() || expected.equals(ZoneId.systemDefault().getId());
    }

    boolean saveIdentity(String name, String group) {
        return commitMetadata(data.edit().putString(NAME, checkedLabel(name, 48)).putString(GROUP, checkedLabel(group, 24)));
    }

    boolean resetPrivateMetadata() {
        return PrivateProfileAccess.isEnabled(app) && commitMetadata(data.edit().clear());
    }

    void appendProvisioningMetadata(PersistableBundle extras) {
        synchronized (METADATA_LOCK) {
            String id = data.getString(ENVIRONMENT_ID, "");
            if (id.isEmpty()) id = UUID.randomUUID().toString();
            if (!data.edit().putString(ENVIRONMENT_ID, id).commit()) {
                throw new IllegalStateException("无法保存本地环境身份。请重试。");
            }
            extras.putString(ENVIRONMENT_ID, id);
            extras.putString(NAME, name());
            extras.putString(GROUP, group());
        }
    }

    static void stageProvisionedIdentity(SharedPreferences.Editor pending, PersistableBundle approvedExtras) {
        String id = approvedExtras.getString(ENVIRONMENT_ID);
        if (id == null) return; // A profile requested by an earlier installed version.
        copyProvisioningIdentity(pending, id, approvedExtras.getString(NAME, ""),
                approvedExtras.getString(GROUP, ""));
    }

    static void recordProvisionedIdentity(Context context, SharedPreferences pending) {
        synchronized (METADATA_LOCK) {
            String id = pending.getString(ENVIRONMENT_ID, null);
            if (id == null) return;
            SharedPreferences.Editor destination = seed(context).edit();
            copyProvisioningIdentity(destination, id, pending.getString(NAME, ""), pending.getString(GROUP, ""));
            if (!destination.commit()) {
                throw new IllegalStateException("无法保存工作资料的环境名称。请重试激活。");
            }
        }
    }

    static void clearStagedProvisionedIdentity(SharedPreferences.Editor staged) {
        staged.remove(ENVIRONMENT_ID).remove(NAME).remove(GROUP);
    }

    private static void copyProvisioningIdentity(SharedPreferences.Editor destination, String id,
                                                 String name, String group) {
        try {
            if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException();
            destination.putString(ENVIRONMENT_ID, id).putString(NAME, checkedLabel(name, 48))
                    .putString(GROUP, checkedLabel(group, 24));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("工作资料的环境名称未通过核对。");
        }
    }

    private void applyProvisionedIdentity(Context app) {
        synchronized (METADATA_LOCK) {
            SharedPreferences source = seed(app);
            String id = source.getString(ENVIRONMENT_ID, null);
            if (id == null) return;
            SharedPreferences.Editor destination = data.edit();
            if (!data.contains(ENVIRONMENT_ID)) {
                destination.putString(ENVIRONMENT_ID, id).putString(NAME, source.getString(NAME, LABEL_DEFAULT))
                        .putString(GROUP, source.getString(GROUP, GROUP_DEFAULT));
            }
            // A failed commit can leave an ID visible in memory. A synchronous
            // commit retries that outstanding write without overwriting later edits.
            if (destination.commit()) source.edit().clear().apply();
        }
    }

    private static SharedPreferences seed(Context context) {
        return context.createDeviceProtectedStorageContext().getSharedPreferences(PROFILE_SEED, Context.MODE_PRIVATE);
    }

    boolean saveTimeZone(String zone, boolean strict) {
        return commitMetadata(data.edit().putString(EXPECTED_ZONE, checkedTimeZone(zone)).putBoolean(STRICT_ZONE, strict));
    }

    JSONObject exportMetadata() throws JSONException {
        synchronized (METADATA_LOCK) {
            Map<String, ?> snapshot = data.getAll();
            return new JSONObject().put("version", 1).put("target", TARGET)
                    .put(NAME, snapshot.containsKey(NAME) ? (String) snapshot.get(NAME) : LABEL_DEFAULT)
                    .put(GROUP, snapshot.containsKey(GROUP) ? (String) snapshot.get(GROUP) : GROUP_DEFAULT)
                    .put(EXPECTED_ZONE, snapshot.containsKey(EXPECTED_ZONE) ? (String) snapshot.get(EXPECTED_ZONE) : "")
                    .put(STRICT_ZONE, snapshot.containsKey(STRICT_ZONE) && (Boolean) snapshot.get(STRICT_ZONE));
        }
    }

    void validateBackupMetadata(JSONObject snapshot) throws JSONException {
        if (snapshot.getInt("version") != 1 || !TARGET.equals(snapshot.getString("target"))) {
            throw new JSONException("Unsupported environment metadata");
        }
        try {
            checkedLabel(snapshot.getString(NAME), 48);
            checkedLabel(snapshot.getString(GROUP), 24);
            checkedTimeZone(snapshot.getString(EXPECTED_ZONE));
            snapshot.getBoolean(STRICT_ZONE);
        } catch (IllegalArgumentException invalid) {
            throw new JSONException("Invalid environment metadata");
        }
    }

    void restoreMetadata(JSONObject snapshot) throws JSONException {
        validateBackupMetadata(snapshot);
        if (!commitMetadata(data.edit().putString(NAME, snapshot.getString(NAME).trim())
                .putString(GROUP, snapshot.getString(GROUP).trim())
                .putString(EXPECTED_ZONE, snapshot.getString(EXPECTED_ZONE).trim())
                .putBoolean(STRICT_ZONE, snapshot.getBoolean(STRICT_ZONE)))) {
            throw new JSONException("Could not save environment metadata");
        }
    }

    private boolean commitMetadata(SharedPreferences.Editor changes) {
        synchronized (METADATA_LOCK) {
            Map<String, ?> previous = data.getAll();
            if (changes.commit()) return true;
            // SharedPreferences publishes the new values in memory before it
            // knows whether the disk write succeeded. Restore the visible state.
            SharedPreferences.Editor rollback = data.edit();
            for (String key : List.of(NAME, GROUP, EXPECTED_ZONE, ENVIRONMENT_ID)) {
                if (previous.containsKey(key)) rollback.putString(key, (String) previous.get(key));
                else rollback.remove(key);
            }
            if (previous.containsKey(STRICT_ZONE)) rollback.putBoolean(STRICT_ZONE, (Boolean) previous.get(STRICT_ZONE));
            else rollback.remove(STRICT_ZONE);
            rollback.commit();
            return false;
        }
    }

    private static String checkedLabel(String value, int maximum) {
        String text = value.trim();
        if (text.isEmpty() || text.codePointCount(0, text.length()) > maximum
                || text.codePoints().anyMatch(character -> Character.isISOControl(character)
                || Character.getType(character) == Character.FORMAT)) {
            throw new IllegalArgumentException("Invalid display name");
        }
        return text;
    }

    private static String checkedTimeZone(String input) {
        String timezone = input.trim();
        if (!timezone.isEmpty() && !ZoneId.getAvailableZoneIds().contains(timezone)) {
            throw new IllegalArgumentException("Invalid time zone");
        }
        return timezone;
    }
}

package org.fingerprintphone.mvp;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public final class BackupPersistenceCheck {
    private static final String ID = "environmentId";
    private static final String EXAMPLE_ID = "11111111-1111-4111-8111-111111111111";

    public static void main(String[] args) throws Exception {
        Path files = Path.of(args[0]);
        Context context = new Context(new Preferences(), new Preferences(), files.toFile());
        Preferences metadata = (Preferences) context.getSharedPreferences("metadata", 0);
        Preferences seed = (Preferences) context.createDeviceProtectedStorageContext().getSharedPreferences("seed", 0);
        seed.edit().putString(ID, EXAMPLE_ID).putString("name", "Staged name").putString("group", "Staged group").commit();
        metadata.failures = 2;
        new EnvironmentStore(context);
        require(metadata.contains(ID) && !metadata.disk.containsKey(ID) && seed.disk.containsKey(ID), "first failure keeps seed");
        new EnvironmentStore(context);
        require(!metadata.disk.containsKey(ID) && seed.disk.containsKey(ID), "in-memory ID does not discard seed");
        EnvironmentStore environment = new EnvironmentStore(context);
        require("Staged name".equals(metadata.disk.get("name")) && !seed.disk.containsKey(ID), "retry persists before consumption");

        seed.edit().putString(ID, EXAMPLE_ID).putString("name", "Old name").putString("group", "Old group").commit();
        require(environment.saveIdentity("Later name", "Later group"), "new metadata persisted");
        new EnvironmentStore(context);
        require("Later name".equals(environment.name()) && !seed.disk.containsKey(ID), "legacy seed does not overwrite later edits");

        metadata.afterRead = () -> environment.saveIdentity("Concurrent name", "Concurrent group");
        JSONObject exported = environment.exportMetadata();
        require("Later name".equals(exported.getString("name")) && "Later group".equals(exported.getString("group")),
                "export cannot tear a pair of committed preferences");
        require("Concurrent name".equals(environment.name()), "concurrent writer happened");

        JSONObject incoming = new JSONObject().put("version", 1).put("target", "com.openai.chatgpt")
                .put("name", "Restored name").put("group", "Restored group").put("expectedTimeZone", "Asia/Shanghai")
                .put("strictTimeZone", true);
        metadata.failures = 2;
        try {
            environment.restoreMetadata(incoming);
            throw new AssertionError("expected failed restore");
        } catch (JSONException expected) {
            require("Concurrent name".equals(environment.name()) && "Concurrent group".equals(environment.group())
                            && environment.expectedTimeZone().isEmpty() && !environment.strictTimeZone(),
                    "failed restore also rolls back the in-memory metadata");
            require("Concurrent name".equals(metadata.disk.get("name")), "previous persisted metadata retained");
        }
        environment.restoreMetadata(incoming);
        require("Restored name".equals(metadata.disk.get("name")) && Boolean.TRUE.equals(metadata.disk.get("strictTimeZone")),
                "metadata restore retries to a consistent state");

        RouteStore route = new RouteStore(context);
        Path staged = files.resolve("route.v1.new");
        Path legacy = files.resolve("route.v1.bak");
        Files.write(staged, new byte[]{1});
        require(!route.exists(), "uncommitted AtomicFile staging is not a route");
        Files.write(legacy, new byte[]{2});
        require(route.exists() && Files.isRegularFile(legacy) && Files.isRegularFile(staged),
                "legacy backup is recognized without mutating recovery files");
        Path base = files.resolve("route.v1");
        Files.write(base, new byte[]{3});
        Files.delete(legacy);
        require(route.exists(), "normal committed route still recognized");
        System.out.println("Backup persistence checks passed (memory/disk failures, snapshot consistency, and route file recovery).");
    }

    private static void require(boolean condition, String expected) {
        if (!condition) throw new AssertionError(expected);
    }

    private static final class Preferences implements SharedPreferences {
        private final Map<String, Object> memory = new HashMap<>();
        private Map<String, Object> disk = Map.of();
        int failures;
        Runnable afterRead;

        private void updateAfterRead() {
            Runnable action = afterRead;
            afterRead = null;
            if (action != null) action.run();
        }

        @Override public Map<String, ?> getAll() {
            Map<String, ?> snapshot = Map.copyOf(memory);
            updateAfterRead();
            return snapshot;
        }

        @Override public String getString(String key, String def) {
            String value = (String) memory.getOrDefault(key, def);
            updateAfterRead();
            return value;
        }

        @Override public Set<String> getStringSet(String key, Set<String> def) { return def; }
        @Override public int getInt(String key, int def) { return (Integer) memory.getOrDefault(key, def); }
        @Override public long getLong(String key, long def) { return (Long) memory.getOrDefault(key, def); }
        @Override public float getFloat(String key, float def) { return (Float) memory.getOrDefault(key, def); }
        @Override public boolean getBoolean(String key, boolean def) { return (Boolean) memory.getOrDefault(key, def); }
        @Override public boolean contains(String key) { return memory.containsKey(key); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}

        @Override public Editor edit() {
            return new Editor() {
                private final Map<String, Object> changes = new HashMap<>();
                private boolean clear;

                @Override public Editor putString(String key, String value) { changes.put(key, value); return this; }
                @Override public Editor putStringSet(String key, Set<String> value) { changes.put(key, value); return this; }
                @Override public Editor putInt(String key, int value) { changes.put(key, value); return this; }
                @Override public Editor putLong(String key, long value) { changes.put(key, value); return this; }
                @Override public Editor putFloat(String key, float value) { changes.put(key, value); return this; }
                @Override public Editor putBoolean(String key, boolean value) { changes.put(key, value); return this; }
                @Override public Editor remove(String key) { changes.put(key, null); return this; }
                @Override public Editor clear() { clear = true; return this; }

                @Override public boolean commit() {
                    if (clear) memory.clear();
                    changes.forEach((key, value) -> {
                        if (value == null) memory.remove(key);
                        else memory.put(key, value);
                    });
                    if (failures > 0) {
                        failures--;
                        return false;
                    }
                    disk = Map.copyOf(memory);
                    return true;
                }

                @Override public void apply() { commit(); }
            };
        }
    }
}

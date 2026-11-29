package org.fingerprintphone.mvp;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Local resources for personal mode. Applying a route takes a separate, immutable snapshot. */
final class PersonalNetworkLibrary {
    private static final Object LOCK = new Object();
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "org.fingerprintphone.mvp.personal_network_library.v1";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final byte VERSION = 1;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int HEADER_BYTES = 1 + IV_BYTES;
    private static final int MIN_RECORD_BYTES = HEADER_BYTES + TAG_BITS / 8;
    private static final int MAX_PLAINTEXT_BYTES = 32 * 1024 * 1024;
    private static final int MAX_SUBSCRIPTIONS = 64;
    private static final int MAX_EXITS = 128;

    private final Context context;
    private final AtomicFile file;

    PersonalNetworkLibrary(Context context) {
        this.context = context.getApplicationContext();
        file = new AtomicFile(new File(this.context.getNoBackupFilesDir(), "personal-network-library.v1"));
    }

    enum Source { HTTPS, FILE, LEGACY }

    static final class Subscription {
        private final String id, revision, name, url;
        private final Source source;
        private final List<ClashRoute.Node> nodes;

        private Subscription(String id, String revision, String name, Source source, String url,
                             List<ClashRoute.Node> nodes) {
            this.id = id;
            this.revision = revision;
            this.name = name;
            this.source = source;
            this.url = url;
            this.nodes = nodes;
        }

        String id() { return id; }
        String revision() { return revision; }
        String name() { return name; }
        Source source() { return source; }
        List<ClashRoute.Node> nodes() { return nodes; }
    }

    static final class FixedExit {
        private final String id, revision, name, host, username, password, expectedIp;
        private final int port;

        private FixedExit(String id, String revision, String name, String host, int port, String username,
                          String password, String expectedIp) {
            this.id = id;
            this.revision = revision;
            this.name = name;
            this.host = host;
            this.port = port;
            this.username = username;
            this.password = password;
            this.expectedIp = expectedIp;
        }

        String id() { return id; }
        String revision() { return revision; }
        String name() { return name; }
        String host() { return host; }
        int port() { return port; }
        String expectedIp() { return expectedIp; }
        boolean hasAuthentication() { return !username.isEmpty(); }
    }

    record Snapshot(List<Subscription> subscriptions, List<FixedExit> exits) {
        Snapshot {
            subscriptions = List.copyOf(subscriptions);
            exits = List.copyOf(exits);
        }

        Subscription matchingSubscription(ClashRoute active) {
            if (active == null) return null;
            Subscription match = null;
            for (Subscription row : subscriptions) {
                if (!matchesEntries(row, active)) continue;
                if (match != null) return null;
                match = row;
            }
            return match;
        }

        FixedExit matchingExit(ClashRoute active) {
            if (active == null) return null;
            FixedExit match = null;
            for (FixedExit row : exits) {
                if (!matchesExit(row, active)) continue;
                if (match != null) return null;
                match = row;
            }
            return match;
        }
    }

    private static final class State {
        private final List<Subscription> subscriptions = new ArrayList<>();
        private final List<FixedExit> exits = new ArrayList<>();
        private boolean migrated;
    }

    Snapshot load() throws VpnController.Failure {
        synchronized (LOCK) {
            State state = read();
            return new Snapshot(state.subscriptions, state.exits);
        }
    }

    /** Take the route snapshot before taking the library lock. Never write to the active route. */
    boolean importLegacyRoute() throws VpnController.Failure {
        synchronized (LOCK) {
            if (read().migrated) return false;
        }
        RouteConfiguration saved;
        try {
            if (!(context instanceof FingerprintApplication app) || app.vpnController() == null) {
                throw new IOException();
            }
            synchronized (app.vpnController()) {
                saved = new RouteStore(context).load();
            }
        } catch (Exception | LinkageError unavailable) {
            throw new VpnController.Failure("暂时无法导入旧线路，可以重新打开后再试。");
        }
        return importStoredRoute(saved);
    }

    boolean importStoredRoute(RouteConfiguration saved) throws VpnController.Failure {
        if (saved == null || saved.clash == null) return false;
        synchronized (LOCK) {
            State state = read();
            if (state.migrated) return false;
            if (saved.binding != null) {
                state.migrated = true;
                write(state);
                return false;
            }
            ClashRoute active = saved.clash;
            if (state.subscriptions.stream().noneMatch(row -> matchesEntries(row, active))) {
                requireRoom(state.subscriptions.size(), MAX_SUBSCRIPTIONS);
                state.subscriptions.add(new Subscription(newId(), newId(), "已保存的入口", Source.LEGACY, "",
                        ClashRoute.normalizedEntries(active.availableEntries())));
            }
            if (state.exits.stream().noneMatch(row -> matchesExit(row, active))) {
                requireRoom(state.exits.size(), MAX_EXITS);
                state.exits.add(new FixedExit(newId(), newId(), "已保存的固定出口", active.exitHost(),
                        active.exitPort(), active.exitUsername(), active.exitPassword(), active.exitExpectedIp()));
            }
            state.migrated = true;
            write(state);
            return true;
        }
    }

    ClashRoute buildRoute(Subscription chosen, ClashRoute.Node node, FixedExit exit) throws VpnController.Failure {
        if (chosen == null || node == null || exit == null) throw changed();
        synchronized (LOCK) {
            State state = read();
            Subscription current = state.subscriptions.get(subscriptionIndex(state, chosen.id, chosen.revision));
            FixedExit fixed = state.exits.get(exitIndex(state, exit.id, exit.revision));
            for (ClashRoute.Node candidate : current.nodes) {
                if (!candidate.sameIdentity(node)) continue;
                return ClashRoute.create(candidate, fixed.host, Integer.toString(fixed.port), fixed.username,
                        fixed.password, fixed.expectedIp).withSubscriptionEntries(current.nodes, candidate);
            }
            throw changed();
        }
    }

    Subscription saveLink(Subscription previous, String name, String input) throws VpnController.Failure {
        requireScope();
        String title = checkedName(name);
        if (input.isBlank() && previous != null) {
            synchronized (LOCK) {
                State state = read();
                int index = subscriptionIndex(state, previous.id, previous.revision);
                Subscription current = state.subscriptions.get(index);
                Subscription renamed = new Subscription(current.id, newId(), title, current.source,
                        current.url, current.nodes);
                state.subscriptions.set(index, renamed);
                write(state);
                return renamed;
            }
        }
        String https = ClashRoute.normalizedSubscriptionUrl(input);
        return replaceSubscription(previous == null ? null : previous.id, previous == null ? null : previous.revision,
                title, Source.HTTPS, https, ClashRoute.fetchNodes(https));
    }

    Subscription refreshLink(Subscription previous) throws VpnController.Failure {
        Subscription saved;
        synchronized (LOCK) {
            State state = read();
            saved = state.subscriptions.get(subscriptionIndex(state, previous.id, previous.revision));
            if (saved.source != Source.HTTPS) throw changed();
        }
        return saveLink(saved, saved.name, saved.url);
    }

    Subscription saveFile(String id, String revision, String name, InputStream input)
            throws VpnController.Failure, IOException {
        List<ClashRoute.Node> nodes;
        String title;
        try (input) {
            requireScope();
            title = checkedName(name);
            nodes = ClashRoute.readSubscriptionFile(input);
        }
        return replaceSubscription(id, revision, title, Source.FILE, "", nodes);
    }

    private Subscription replaceSubscription(String id, String revision, String name, Source source, String url,
                                             List<ClashRoute.Node> nodes) throws VpnController.Failure {
        List<ClashRoute.Node> unique = ClashRoute.normalizedEntries(nodes);
        synchronized (LOCK) {
            State state = read();
            Subscription replacement = new Subscription(id == null ? newId() : id, newId(), name, source, url, unique);
            if (id == null) {
                requireRoom(state.subscriptions.size(), MAX_SUBSCRIPTIONS);
                state.subscriptions.add(replacement);
            } else {
                state.subscriptions.set(subscriptionIndex(state, id, revision), replacement);
            }
            write(state);
            return replacement;
        }
    }

    void deleteSubscription(Subscription previous) throws VpnController.Failure {
        synchronized (LOCK) {
            State state = read();
            state.subscriptions.remove(subscriptionIndex(state, previous.id, previous.revision));
            write(state);
        }
    }

    FixedExit saveExit(FixedExit previous, String name, String host, String port, String username, String password,
                       String expectedIp, boolean clearAuth) throws VpnController.Failure {
        String title = checkedName(name);
        String server;
        int number;
        try {
            server = ClashRoute.checkedHost(host.trim());
            number = ClashRoute.checkedPort(port.trim());
        } catch (IllegalArgumentException invalid) {
            throw new VpnController.Failure("请输入有效的 SOCKS5 地址和端口。");
        }
        String ip = checkedExpectedIp(expectedIp);
        synchronized (LOCK) {
            State state = read();
            int index = previous == null ? -1 : exitIndex(state, previous.id, previous.revision);
            FixedExit current = index < 0 ? null : state.exits.get(index);
            if (clearAuth) {
                username = "";
                password = "";
            } else if (current != null && current.host.equals(server) && current.port == number) {
                if (username.isEmpty()) username = current.username;
                if (password.isEmpty()) password = current.password;
            }
            if (!ClashRoute.validExitCredentials(username, password)) {
                throw new VpnController.Failure("用户名和密码须同时留空，或各填写 1 至 255 字节。");
            }
            FixedExit replacement = new FixedExit(current == null ? newId() : current.id, newId(), title, server,
                    number, username, password, ip);
            if (index < 0) {
                requireRoom(state.exits.size(), MAX_EXITS);
                state.exits.add(replacement);
            } else {
                state.exits.set(index, replacement);
            }
            write(state);
            return replacement;
        }
    }

    void deleteExit(FixedExit previous) throws VpnController.Failure {
        synchronized (LOCK) {
            State state = read();
            state.exits.remove(exitIndex(state, previous.id, previous.revision));
            write(state);
        }
    }

    private static boolean matchesEntries(Subscription row, ClashRoute active) {
        List<ClashRoute.Node> saved = active.availableEntries();
        if (row.nodes.size() != saved.size()) return false;
        for (int index = 0; index < saved.size(); index++) {
            if (!saved.get(index).sameIdentity(row.nodes.get(index))) return false;
        }
        return true;
    }

    static boolean matchesExit(FixedExit row, ClashRoute active) {
        if (!row.host.equals(active.exitHost()) || row.port != active.exitPort()
                || !row.username.equals(active.exitUsername()) || !row.password.equals(active.exitPassword())) return false;
        if (row.expectedIp.equals(active.exitExpectedIp())) return true;
        if (!row.expectedIp.isEmpty()) return false;
        try {
            return RouteConfiguration.parseAddress(row.host).getHostAddress().equals(active.exitExpectedIp());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static int subscriptionIndex(State state, String id, String revision) throws VpnController.Failure {
        for (int index = 0; index < state.subscriptions.size(); index++) {
            Subscription row = state.subscriptions.get(index);
            if (row.id.equals(id) && row.revision.equals(revision)) return index;
        }
        throw changed();
    }

    private static int exitIndex(State state, String id, String revision) throws VpnController.Failure {
        for (int index = 0; index < state.exits.size(); index++) {
            FixedExit row = state.exits.get(index);
            if (row.id.equals(id) && row.revision.equals(revision)) return index;
        }
        throw changed();
    }

    private State read() throws VpnController.Failure {
        requireScope();
        byte[] plaintext = null;
        try {
            byte[] record = readRecord();
            if (record[0] != VERSION) throw new IOException();
            SecretKey key = key(false);
            if (key == null) throw new IOException();
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, record, 1, IV_BYTES));
            cipher.updateAAD(new byte[]{VERSION});
            plaintext = cipher.doFinal(record, HEADER_BYTES, record.length - HEADER_BYTES);
            return decode(new JSONObject(new String(plaintext, StandardCharsets.UTF_8)));
        } catch (FileNotFoundException empty) {
            File base = file.getBaseFile();
            if (!base.exists() && !new File(base.getPath() + ".bak").exists()) return new State();
            throw unreadable();
        } catch (Exception | LinkageError unavailable) {
            throw unreadable();
        } finally {
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }

    private void write(State state) throws VpnController.Failure {
        byte[] plaintext = null;
        try {
            plaintext = encode(state).toString().getBytes(StandardCharsets.UTF_8);
            if (plaintext.length > MAX_PLAINTEXT_BYTES) {
                throw new VpnController.Failure("网络库空间已满，请删减条目后重试。");
            }
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            cipher.updateAAD(new byte[]{VERSION});
            byte[] iv = cipher.getIV();
            if (iv.length != IV_BYTES) throw new IOException();
            byte[] encrypted = cipher.doFinal(plaintext);
            byte[] record = ByteBuffer.allocate(HEADER_BYTES + encrypted.length).put(VERSION).put(iv).put(encrypted).array();
            FileOutputStream output = file.startWrite();
            try {
                output.write(record);
                file.finishWrite(output);
            } catch (IOException failed) {
                file.failWrite(output);
                throw failed;
            }
            if (!Arrays.equals(record, readRecord())) throw new IOException();
        } catch (VpnController.Failure rejected) {
            throw rejected;
        } catch (Exception | LinkageError unavailable) {
            throw new VpnController.Failure("暂时无法保存网络库，请重新打开后重试。");
        } finally {
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }

    private byte[] readRecord() throws IOException {
        try (FileInputStream input = file.openRead()) {
            long size = input.getChannel().size();
            if (size < MIN_RECORD_BYTES || size > MAX_PLAINTEXT_BYTES + MIN_RECORD_BYTES) throw new IOException();
            byte[] record = new byte[(int) size];
            new DataInputStream(input).readFully(record);
            if (input.read() != -1) throw new IOException();
            return record;
        }
    }

    private static JSONObject encode(State state) throws JSONException {
        JSONArray entries = new JSONArray();
        JSONArray exits = new JSONArray();
        for (Subscription row : state.subscriptions) {
            JSONObject entry = new JSONObject().put("id", row.id).put("revision", row.revision).put("name", row.name)
                    .put("source", row.source.name()).put("nodes", ClashRoute.storedEntries(row.nodes));
            if (row.source == Source.HTTPS) entry.put("url", row.url);
            entries.put(entry);
        }
        for (FixedExit row : state.exits) {
            exits.put(new JSONObject().put("id", row.id).put("revision", row.revision).put("name", row.name)
                    .put("host", row.host).put("port", row.port).put("username", row.username)
                    .put("password", row.password).put("expectedIp", row.expectedIp));
        }
        return new JSONObject().put("version", VERSION).put("migrated", state.migrated)
                .put("subscriptions", entries).put("exits", exits);
    }

    private static State decode(JSONObject json) throws Exception {
        JSONArray entries = json.getJSONArray("subscriptions"), exits = json.getJSONArray("exits");
        if (json.getInt("version") != VERSION || entries.length() > MAX_SUBSCRIPTIONS || exits.length() > MAX_EXITS) {
            throw new IOException();
        }
        State state = new State();
        state.migrated = json.getBoolean("migrated");
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < entries.length(); index++) {
            JSONObject row = entries.getJSONObject(index);
            String id = checkedId(row.getString("id"));
            if (!ids.add(id)) throw new IOException();
            Source source = Source.valueOf(row.getString("source"));
            String url = source == Source.HTTPS ? ClashRoute.normalizedSubscriptionUrl(row.getString("url")) : "";
            state.subscriptions.add(new Subscription(id, checkedId(row.getString("revision")),
                    checkedName(row.getString("name")), source, url, ClashRoute.readStoredEntries(row.getJSONArray("nodes"))));
        }
        for (int index = 0; index < exits.length(); index++) {
            JSONObject row = exits.getJSONObject(index);
            String id = checkedId(row.getString("id"));
            String username = row.getString("username"), password = row.getString("password");
            if (!ids.add(id) || !ClashRoute.validExitCredentials(username, password)) throw new IOException();
            state.exits.add(new FixedExit(id, checkedId(row.getString("revision")), checkedName(row.getString("name")),
                    ClashRoute.checkedHost(row.getString("host")), ClashRoute.checkedPort(row.getInt("port")),
                    username, password, checkedExpectedIp(row.getString("expectedIp"))));
        }
        return state;
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(KEY_ALIAS, null);
        if (existing != null || !create) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }

    private void requireScope() throws VpnController.Failure {
        if (!PersonalRouteAccess.isAvailable(context)) throw new VpnController.Failure("请在已解锁的手机个人区打开网络库。");
    }

    private static void requireRoom(int count, int limit) throws VpnController.Failure {
        if (count >= limit) throw new VpnController.Failure("网络库条目已满，请删减后重试。");
    }

    private static String checkedName(String input) throws VpnController.Failure {
        String value = input.trim();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > 80 || value.codePoints().anyMatch(
                character -> Character.isISOControl(character) || Character.getType(character) == Character.FORMAT)) {
            throw new VpnController.Failure("名称须为 1 至 80 个可见字符。");
        }
        return value;
    }

    private static String checkedExpectedIp(String input) throws VpnController.Failure {
        String value = input.trim();
        if (value.isEmpty()) return "";
        try {
            return RouteConfiguration.parseAddress(value).getHostAddress();
        } catch (IllegalArgumentException invalid) {
            throw new VpnController.Failure("请输入有效的预期公网 IPv4 或 IPv6 地址。");
        }
    }

    private static String newId() { return UUID.randomUUID().toString(); }

    private static String checkedId(String value) throws IOException {
        if (!UUID.fromString(value).toString().equals(value)) throw new IOException();
        return value;
    }

    private static VpnController.Failure changed() {
        return new VpnController.Failure("该库条目已变更，请重新选择。");
    }

    private static VpnController.Failure unreadable() {
        return new VpnController.Failure("暂时无法读取加密的网络库，请重试。");
    }
}

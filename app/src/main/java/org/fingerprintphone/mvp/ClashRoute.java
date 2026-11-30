package org.fingerprintphone.mvp;

import android.net.InetAddresses;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.IDN;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import javax.net.ssl.HttpsURLConnection;

final class ClashRoute {
    private static final int MAX_SUBSCRIPTION_BYTES = 2_097_152;
    private static final int MAX_SUBSCRIPTION_URL_LENGTH = 4096;
    private static final int MAX_NODES = 512;
    private static final String SAVED_ENTRIES = "entryChoices";
    private static final int IO_TIMEOUT_MILLIS = 6000;
    private static final int BODY_TIMEOUT_MILLIS = 20_000;
    private static final String ENTRY = "FP-ENTRY";
    static final String EXIT = "FP-EXIT";
    private static final String BOOTSTRAP_DOH = "https://1.1.1.1/dns-query";
    private static final String SECONDARY_BOOTSTRAP_DOH = "https://223.5.5.5/dns-query";
    private static final String TUNNELED_DOH = BOOTSTRAP_DOH + "#" + EXIT;
    private static final Set<String> BASE_OPTIONS = Set.of(
            "name", "type", "server", "port", "udp", "skip-cert-verify");
    private static final Map<String, Set<String>> ENTRY_OPTIONS = Map.of(
            "ss", Set.of("cipher", "password", "plugin", "plugin-opts"),
            "vmess", Set.of("uuid", "alterId", "cipher", "tls", "servername", "client-fingerprint",
                    "alpn", "network", "ws-opts", "grpc-opts"),
            "vless", Set.of("uuid", "flow", "tls", "servername", "client-fingerprint", "alpn",
                    "network", "ws-opts", "grpc-opts", "reality-opts"),
            "trojan", Set.of("password", "sni", "client-fingerprint", "alpn", "network", "ws-opts", "grpc-opts"),
            "socks5", Set.of("username", "password", "tls"),
            "http", Set.of("username", "password", "tls", "sni"));
    private static final Map<String, Set<String>> NESTED_OPTIONS = Map.of(
            "plugin-opts", Set.of("mode", "host"),
            "ws-opts", Set.of("path", "headers", "max-early-data", "early-data-header-name"),
            "grpc-opts", Set.of("grpc-service-name"),
            "reality-opts", Set.of("public-key", "short-id"),
            "headers", Set.of("Host", "host", "User-Agent", "user-agent"));

    final InetAddress expectedEgress;
    private final Node entry;
    private final List<Node> savedEntries;
    private final String exitHost;
    private final int exitPort;
    private final String username;
    private final String password;

    private ClashRoute(Node entry, List<Node> savedEntries, String exitHost, int exitPort, String username,
                       String password, InetAddress expectedEgress) {
        this.entry = entry;
        this.savedEntries = savedEntries;
        this.exitHost = exitHost;
        this.exitPort = exitPort;
        this.username = username;
        this.password = password;
        this.expectedEgress = expectedEgress;
    }

    static List<Node> fetchNodes(String httpsSubscription) throws VpnController.Failure {
        URI uri = subscriptionUri(httpsSubscription);
        String yaml;
        try {
            yaml = fetchSubscription(uri);
        } catch (IOException | RuntimeException unavailable) {
            throw new VpnController.Failure("无法读取 Clash 订阅。请核对链接、HTTPS 连接和订阅大小。");
        }
        return parseNodes(yaml);
    }

    static String normalizedSubscriptionUrl(String input) throws VpnController.Failure {
        return subscriptionUri(input).toString();
    }

    private static URI subscriptionUri(String httpsSubscription) throws VpnController.Failure {
        try {
            String value = httpsSubscription.trim();
            if (value.length() > MAX_SUBSCRIPTION_URL_LENGTH) {
                throw new IllegalArgumentException();
            }
            URI uri = URI.create(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || uri.getPort() == 0 || uri.getPort() > 65_535) {
                throw new IllegalArgumentException();
            }
            return uri;
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new VpnController.Failure("请输入有效的 HTTPS Clash 订阅链接。");
        }
    }

    private static String fetchSubscription(URI uri) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection(Proxy.NO_PROXY);
        try {
            connection.setConnectTimeout(IO_TIMEOUT_MILLIS);
            connection.setReadTimeout(IO_TIMEOUT_MILLIS);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", "Clash.Meta-compatible FingerprintPhone");
            connection.setRequestProperty("Accept", "application/yaml, text/yaml, text/plain, */*");
            if (connection.getResponseCode() != HttpsURLConnection.HTTP_OK
                    || connection.getContentLengthLong() > MAX_SUBSCRIPTION_BYTES) {
                throw new IOException();
            }
            long deadline = SystemClock.elapsedRealtime() + BODY_TIMEOUT_MILLIS;
            try (InputStream input = connection.getInputStream()) {
                return readSubscription(input, deadline);
            }
        } finally {
            connection.disconnect();
        }
    }

    static List<Node> readSubscriptionFile(InputStream input) throws IOException, VpnController.Failure {
        return parseNodes(readSubscription(input, SystemClock.elapsedRealtime() + BODY_TIMEOUT_MILLIS));
    }

    private static String readSubscription(InputStream input, long deadline) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count > MAX_SUBSCRIPTION_BYTES - body.size() || SystemClock.elapsedRealtime() > deadline
                    || Thread.currentThread().isInterrupted()) throw new IOException();
            body.write(buffer, 0, count);
        }
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(body.toByteArray())).toString();
    }

    static List<Node> parseNodes(String yaml) throws VpnController.Failure {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(24);
        options.setCodePointLimit(MAX_SUBSCRIPTION_BYTES);
        Object parsed;
        try {
            parsed = new Yaml(new SafeConstructor(options)).load(yaml);
        } catch (RuntimeException invalid) {
            throw new VpnController.Failure("Clash 订阅不是可读取的 YAML 节点列表。");
        }
        if (!(parsed instanceof Map<?, ?> profile)
                || !(profile.get("proxies") instanceof List<?> nodes) || nodes.size() > MAX_NODES) {
            throw new VpnController.Failure("Clash 订阅须包含至多 512 个明确列出的代理节点。");
        }

        List<Node> supported = new ArrayList<>();
        for (Object raw : nodes) {
            if (!(raw instanceof Map<?, ?> node)) continue;
            try {
                supported.add(readNode(node));
            } catch (IllegalArgumentException | JSONException invalid) {
                // A mixed subscription can contain entries the fixed two-hop route cannot use.
            }
        }
        if (supported.isEmpty()) {
            throw new VpnController.Failure("订阅中没有支持的节点。请选择符合固定双跳配置的 TCP 节点。");
        }
        return List.copyOf(supported);
    }

    static ClashRoute create(Node entry, String socksServer, String socksPort, String user,
                             String password, String expectedIp) throws VpnController.Failure {
        return create(entry, socksServer, socksPort, user, password, expectedIp, null);
    }

    String entryLabel() {
        return entry.label();
    }

    List<Node> availableEntries() {
        return savedEntries == null ? List.of(entry) : savedEntries;
    }

    boolean hasSavedEntryList() {
        return savedEntries != null;
    }

    boolean isSelectedEntry(Node node) {
        return entry.sameIdentity(node);
    }

    String exitHost() {
        return exitHost;
    }

    int exitPort() {
        return exitPort;
    }

    String exitUsername() { return username; }

    String exitPassword() { return password; }

    String exitExpectedIp() { return expectedEgress == null ? "" : expectedEgress.getHostAddress(); }

    boolean supportsIpv6Egress() { return expectedEgress instanceof Inet6Address; }

    ClashRoute withEntry(Node newEntry) throws VpnController.Failure {
        Objects.requireNonNull(newEntry);
        if (savedEntries == null) {
            return new ClashRoute(newEntry, null, exitHost, exitPort, username, password, expectedEgress);
        }
        for (Node saved : savedEntries) {
            if (saved.sameIdentity(newEntry)) {
                return new ClashRoute(saved, savedEntries, exitHost, exitPort, username, password, expectedEgress);
            }
        }
        throw new VpnController.Failure("此入口已不在保存的节点列表中，请重新选择。");
    }

    ClashRoute withSubscriptionEntries(List<Node> choices, Node selected) throws VpnController.Failure {
        Map<Map<String, Object>, Node> unique = indexEntries(choices);
        if (selected == null || !unique.containsKey(selected.identity)) {
            throw new VpnController.Failure("所选入口不在本次订阅中，请重新选择。");
        }
        unique.put(selected.identity, selected);
        return new ClashRoute(selected, List.copyOf(unique.values()), exitHost, exitPort, username,
                password, expectedEgress);
    }

    static List<Node> normalizedEntries(List<Node> choices) throws VpnController.Failure {
        return List.copyOf(indexEntries(choices).values());
    }

    private static Map<Map<String, Object>, Node> indexEntries(List<Node> choices) throws VpnController.Failure {
        if (choices == null || choices.isEmpty() || choices.size() > MAX_NODES) {
            throw new VpnController.Failure("请选择包含 1 至 512 个有效入口的订阅。");
        }
        Map<Map<String, Object>, Node> unique = new LinkedHashMap<>();
        for (Node candidate : choices) {
            if (candidate == null) throw new VpnController.Failure("订阅节点列表无效，请重新导入。");
            unique.putIfAbsent(candidate.identity, candidate);
        }
        return unique;
    }

    byte[] editRevision(String nonce) throws VpnController.Failure {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateRevision(digest, nonce);
            updateRevision(digest, toJson().toString());
            if (savedEntries != null) {
                for (Node node : savedEntries) updateRevision(digest, node.json);
            }
            return digest.digest();
        } catch (JSONException | NoSuchAlgorithmException unavailable) {
            throw new VpnController.Failure("无法核对已保存线路，请重新打开设置。");
        }
    }

    private static void updateRevision(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(bytes);
        digest.update((byte) 0);
        Arrays.fill(bytes, (byte) 0);
    }

    ClashRoute withExit(String host, String port, String username, String password, String expectedIp)
            throws VpnController.Failure {
        return create(entry, host, port, username, password, expectedIp, this);
    }

    private static ClashRoute create(Node entry, String socksServer, String socksPort, String user,
                                     String password, String expectedIp, ClashRoute previous)
            throws VpnController.Failure {
        if (entry == null) throw new VpnController.Failure("请选择一个固定的 Clash 入口节点。");
        String exit;
        int port;
        try {
            exit = checkedHost(socksServer.trim());
            port = checkedPort(socksPort.trim());
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new VpnController.Failure("请输入有效的 SOCKS5 出口地址和端口。");
        }
        boolean sameTarget = previous != null && exit.equals(previous.exitHost) && port == previous.exitPort;
        if (sameTarget) {
            if ("".equals(user)) user = previous.username;
            if ("".equals(password)) password = previous.password;
        }
        if (!validExitCredentials(user, password)) {
            throw new VpnController.Failure("SOCKS5 用户名和密码须同时留空，或各填写 1 至 255 字节。");
        }
        InetAddress egress;
        try {
            String supplied = expectedIp.trim();
            egress = sameTarget && supplied.isEmpty() ? previous.expectedEgress
                    : RouteConfiguration.parseAddress(supplied.isEmpty() ? exit : supplied);
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new VpnController.Failure("请输入受控探针应看到的出口 IP，域名出口需要单独填写。");
        }
        return new ClashRoute(entry, previous == null ? null : previous.savedEntries, exit, port, user, password, egress);
    }

    static ClashRoute fromJson(JSONObject recorded) throws VpnController.Failure {
        try {
            Node entry = readNode(readObject(recorded.getJSONObject("entry")));
            ClashRoute route = create(entry, recorded.getString("exitHost"), Integer.toString(recorded.getInt("exitPort")),
                    recorded.getString("username"), recorded.getString("password"),
                    recorded.getString("expectedEgress"));
            if (!recorded.has(SAVED_ENTRIES)) return route;
            return route.withSubscriptionEntries(readStoredEntries(recorded.getJSONArray(SAVED_ENTRIES)), entry);
        } catch (IllegalArgumentException | JSONException invalid) {
            throw new VpnController.Failure("无法读取已保存的 Clash 双跳配置。");
        }
    }

    JSONObject toJson() throws JSONException {
        return new JSONObject()
                .put("entry", entry.definition())
                .put("exitHost", exitHost)
                .put("exitPort", exitPort)
                .put("username", username)
                .put("password", password)
                .put("expectedEgress", expectedEgress.getHostAddress());
    }

    /** Extra subscription credentials are retained only in the device's encrypted route store. */
    JSONObject toStoredJson() throws JSONException {
        JSONObject stored = toJson();
        if (savedEntries != null) stored.put(SAVED_ENTRIES, storedEntries(savedEntries));
        return stored;
    }

    static JSONArray storedEntries(List<Node> entries) throws JSONException {
        JSONArray choices = new JSONArray();
        for (Node node : entries) choices.put(node.definition());
        return choices;
    }

    static List<Node> readStoredEntries(JSONArray entries) throws JSONException, VpnController.Failure {
        if (entries.length() == 0 || entries.length() > MAX_NODES) throw new IllegalArgumentException();
        List<Node> choices = new ArrayList<>(entries.length());
        for (int index = 0; index < entries.length(); index++) {
            choices.add(readNode(readObject(entries.getJSONObject(index))));
        }
        return normalizedEntries(choices);
    }

    /** Only plaintext TCP VMess has no hostname-bound TLS or outer transport options to preserve. */
    String retryableEntryHostname() {
        Map<String, Object> node = entry.identity;
        String server = (String) node.get("server");
        if (!"vmess".equals(node.get("type")) || !"tcp".equals(node.getOrDefault("network", "tcp"))
                || !Boolean.FALSE.equals(node.getOrDefault("tls", false)) || InetAddresses.isNumericAddress(server)) return null;
        return server;
    }

    JSONObject runtimeProfile() throws JSONException {
        return runtimeProfile(null);
    }

    JSONObject runtimeProfile(java.net.Inet4Address sessionAddress) throws JSONException {
        JSONObject entryProxy = entry.definition().put("name", ENTRY);
        if (sessionAddress != null) {
            if (retryableEntryHostname() == null) throw new IllegalArgumentException("Ineligible endpoint override");
            entryProxy.put("server", sessionAddress.getHostAddress());
        }
        JSONObject exitProxy = new JSONObject()
                .put("name", EXIT)
                .put("type", "socks5")
                .put("server", exitHost)
                .put("port", exitPort)
                .put("dialer-proxy", ENTRY)
                .put("udp", false);
        if (!username.isEmpty()) exitProxy.put("username", username).put("password", password);
        boolean ipv6Egress = supportsIpv6Egress();
        JSONObject dns = new JSONObject()
                .put("enable", true)
                .put("ipv6", ipv6Egress)
                .put("use-hosts", false)
                .put("use-system-hosts", false)
                .put("respect-rules", true)
                .put("enhanced-mode", "fake-ip")
                .put("fake-ip-range", "198.18.0.1/16")
                .put("default-nameserver", new JSONArray().put(TUNNELED_DOH))
                .put("nameserver", new JSONArray().put(TUNNELED_DOH))
                .put("proxy-server-nameserver", new JSONArray().put(TUNNELED_DOH))
                .put("fallback", new JSONArray());
        if (ipv6Egress) {
            dns.put("fake-ip-range6", "fdfe:dcba:9875::1/64");
        }
        String entryHost = entryProxy.getString("server");
        if (!InetAddresses.isNumericAddress(entryHost)) {
            // Bootstrap an unresolved entry hostname only. Other DNS uses the chained exit.
            dns.put("proxy-server-nameserver-policy", new JSONObject()
                    .put(entryHost, new JSONArray().put(BOOTSTRAP_DOH).put(SECONDARY_BOOTSTRAP_DOH)));
        }
        JSONArray rules = new JSONArray().put("NETWORK,udp,REJECT").put("DST-PORT,53,REJECT");
        if (!ipv6Egress) {
            // Keep IPv6 destinations off an IPv4-verified exit; VerifiedTunRelay also fast-resets IPv6.
            rules.put("IP-CIDR6,::/0,REJECT,no-resolve");
        }
        rules.put("MATCH," + EXIT);
        return new JSONObject()
                .put("mode", "rule")
                .put("ipv6", true)
                .put("allow-lan", false)
                .put("geo-auto-update", false)
                .put("log-level", "silent")
                .put("find-process-mode", "off")
                .put("profile", new JSONObject().put("store-selected", false).put("store-fake-ip", false))
                .put("clash-for-android", new JSONObject().put("append-system-dns", false))
                .put("dns", dns)
                .put("proxies", new JSONArray().put(entryProxy).put(exitProxy))
                .put("rules", rules);
    }

    private static Node readNode(Map<?, ?> raw) throws JSONException {
        String label = checkedText(raw.get("name"), 120).trim();
        String type = checkedText(raw.get("type"), 16).toLowerCase(Locale.ROOT);
        Set<String> options = ENTRY_OPTIONS.get(type);
        if (options == null || label.isEmpty() || (raw.containsKey("skip-cert-verify")
                && !Boolean.FALSE.equals(raw.get("skip-cert-verify")))) {
            throw new IllegalArgumentException();
        }
        JSONObject profile = new JSONObject()
                .put("name", label)
                .put("type", type)
                .put("server", checkedHost(checkedText(raw.get("server"), 253)))
                .put("port", checkedPort(raw.get("port")))
                .put("udp", false);
        for (var field : raw.entrySet()) {
            if (!(field.getKey() instanceof String key)) throw new IllegalArgumentException();
            if (BASE_OPTIONS.contains(key)) continue;
            if (!options.contains(key)) throw new IllegalArgumentException();
            profile.put(key, checkedOption(key, field.getValue()));
        }
        if (("ss".equals(type) && (!profile.has("cipher") || !profile.has("password")))
                || ("trojan".equals(type) && !profile.has("password"))
                || (Set.of("vmess", "vless").contains(type) && !profile.has("uuid"))
                || (profile.has("plugin-opts") && !profile.has("plugin"))) {
            throw new IllegalArgumentException();
        }
        return new Node(label, profile);
    }

    private static Object checkedOption(String key, Object value) throws JSONException {
        Set<String> nestedOptions = NESTED_OPTIONS.get(key);
        if (nestedOptions != null) {
            if (!(value instanceof Map<?, ?> fields)) throw new IllegalArgumentException();
            JSONObject nested = new JSONObject();
            for (var field : fields.entrySet()) {
                if (!(field.getKey() instanceof String name) || !nestedOptions.contains(name)) {
                    throw new IllegalArgumentException();
                }
                nested.put(name, checkedOption(name, field.getValue()));
            }
            return nested;
        }
        if ("tls".equals(key)) {
            if (!(value instanceof Boolean)) throw new IllegalArgumentException();
            return value;
        }
        if ("alpn".equals(key)) {
            if (!(value instanceof List<?> items) || items.isEmpty() || items.size() > 8) {
                throw new IllegalArgumentException();
            }
            JSONArray tokens = new JSONArray();
            for (Object item : items) tokens.put(checkedText(item, 32));
            return tokens;
        }
        if (Set.of("alterId", "max-early-data").contains(key)) return checkedInteger(value, 0, 65_535);
        String text = checkedText(value, 1024);
        boolean supported = switch (key) {
            case "network" -> Set.of("tcp", "ws", "grpc").contains(text);
            case "plugin" -> "obfs".equals(text);
            case "mode" -> Set.of("http", "tls").contains(text);
            case "uuid" -> UUID.fromString(text).toString().equalsIgnoreCase(text);
            case "username", "password" -> validCredential(text);
            default -> true;
        };
        if (!supported) throw new IllegalArgumentException();
        return text;
    }

    private static String checkedText(Object value, int maxLength) {
        if (!(value instanceof String text) || text.length() > maxLength
                || text.codePoints().anyMatch(character -> Character.isISOControl(character)
                || Character.getType(character) == Character.FORMAT)) {
            throw new IllegalArgumentException();
        }
        return text;
    }

    static String checkedHost(String host) {
        String value = host;
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        if (value.isEmpty() || value.length() > 253 || value.contains("%")) {
            throw new IllegalArgumentException();
        }
        if (InetAddresses.isNumericAddress(value)) {
            InetAddress address = InetAddresses.parseNumericAddress(value);
            if (address.isAnyLocalAddress() || address.isLinkLocalAddress() || address.isMulticastAddress()) {
                throw new IllegalArgumentException();
            }
            return address.getHostAddress();
        }
        String domain = IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
        if (!domain.contains(".") || domain.length() > 253 || domain.endsWith(".")
                || domain.matches("[0-9.]+")) throw new IllegalArgumentException();
        return domain;
    }

    static int checkedPort(Object value) {
        return checkedInteger(value, 1, 65_535);
    }

    private static int checkedInteger(Object value, int minimum, int maximum) {
        if (!(value instanceof Integer || value instanceof Long || value instanceof String)
                || !value.toString().matches("[0-9]{1,5}")) throw new IllegalArgumentException();
        int result = Integer.parseInt(value.toString());
        if (result < minimum || result > maximum) throw new IllegalArgumentException();
        return result;
    }

    private static boolean validCredential(String value) {
        return value != null && !value.isEmpty() && value.length() <= 255
                && StandardCharsets.UTF_8.newEncoder().canEncode(value)
                && value.getBytes(StandardCharsets.UTF_8).length <= 255
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    static boolean validExitCredentials(String username, String password) {
        return ("".equals(username) && "".equals(password)) || (validCredential(username) && validCredential(password));
    }

    private static Map<String, Object> readObject(JSONObject json) throws JSONException {
        Map<String, Object> fields = new LinkedHashMap<>();
        var names = json.keys();
        while (names.hasNext()) {
            String key = names.next();
            Object value = json.get(key);
            if (value instanceof JSONObject nested) {
                value = readObject(nested);
            } else if (value instanceof JSONArray array) {
                List<Object> elements = new ArrayList<>();
                for (int index = 0; index < array.length(); index++) elements.add(array.get(index));
                value = elements;
            }
            fields.put(key, value);
        }
        return fields;
    }

    static final class Node {
        private final String label;
        private final String json;
        private final Map<String, Object> identity;
        private final String endpointLabel;

        private Node(String label, JSONObject definition) throws JSONException {
            this.label = label;
            json = definition.toString();
            identity = Map.copyOf(readObject(definition));
            String host = definition.getString("server");
            if (host.contains(":")) host = "[" + host + "]";
            endpointLabel = definition.getString("type") + " · " + host + ":" + definition.getInt("port");
        }

        String label() {
            return label;
        }

        String endpointLabel() {
            return endpointLabel;
        }

        boolean sameIdentity(Node other) {
            return other != null && identity.equals(other.identity);
        }

        private JSONObject definition() throws JSONException {
            return new JSONObject(json);
        }
    }
}

package org.fingerprintphone.mvp;

import android.net.InetAddresses;

import com.wireguard.config.Config;
import com.wireguard.config.InetEndpoint;
import com.wireguard.config.InetNetwork;
import com.wireguard.config.Interface;
import com.wireguard.config.Peer;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.StringReader;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;

final class RouteConfiguration {
    private static final int MAX_TUNNEL_LENGTH = 16_384;
    private static final int MAX_PROBE_LENGTH = 1_024;

    final Config tunnel;
    final ClashRoute clash;
    final URI probeUri;
    final InetAddress expectedEgress;
    final boolean probeOnly;
    final Binding binding;

    private RouteConfiguration(Config tunnel, ClashRoute clash, URI probeUri, InetAddress expectedEgress,
                               boolean probeOnly, Binding binding) {
        this.tunnel = tunnel;
        this.clash = clash;
        this.probeUri = probeUri;
        this.expectedEgress = expectedEgress;
        this.probeOnly = probeOnly;
        this.binding = binding;
    }

    static RouteConfiguration parse(String tunnelText, String probeUrl, String egressIp,
                                    boolean probeOnly) throws VpnController.Failure {
        Config tunnel = parseTunnel(tunnelText);
        URI probeUri = parseProbeUri(probeUrl);
        InetAddress expectedEgress;
        try {
            expectedEgress = parseAddress(egressIp.trim());
        } catch (IllegalArgumentException invalid) {
            throw new VpnController.Failure("请输入受控端点实际观察到的出口 IP。");
        }
        return new RouteConfiguration(tunnel, null, probeUri, expectedEgress, probeOnly, null);
    }

    static RouteConfiguration fromClash(ClashRoute clash) {
        return fromClash(clash, null);
    }

    static RouteConfiguration fromClash(ClashRoute clash, Binding binding) {
        String endpoint = clash.expectedEgress instanceof Inet6Address ? "api6.ipify.org" : "api.ipify.org";
        return new RouteConfiguration(null, clash, URI.create("https://" + endpoint + "/?format=json"),
                clash.expectedEgress, false, binding);
    }

    static RouteConfiguration fromJson(String plaintext) throws Exception {
        return parseJson(new JSONObject(plaintext), false);
    }

    static RouteConfiguration fromStoredJson(String plaintext) throws Exception {
        return parseJson(new JSONObject(plaintext), true);
    }

    private static RouteConfiguration parseJson(JSONObject json, boolean fromStore) throws Exception {
        if (json.has("clash")) {
            Binding binding = fromStore && json.has("binding") ? Binding.fromJson(json.getJSONObject("binding")) : null;
            return fromClash(ClashRoute.fromJson(json.getJSONObject("clash")), binding);
        }
        return parse(json.getString("wireGuard"), json.getString("probeUrl"),
                json.getString("expectedEgress"), json.getBoolean("probeOnly"));
    }

    JSONObject toJson() throws Exception {
        if (clash != null) return new JSONObject().put("clash", clash.toJson());
        return new JSONObject()
                .put("wireGuard", tunnel.toWgQuickString())
                .put("probeUrl", probeUri.toString())
                .put("expectedEgress", expectedEgress.getHostAddress())
                .put("probeOnly", probeOnly);
    }

    JSONObject toStoredJson() throws Exception {
        if (clash == null) return toJson();
        JSONObject record = new JSONObject().put("clash", clash.toStoredJson());
        if (binding != null) record.put("binding", binding.toJson());
        return record;
    }

    record Binding(String environmentId, String subscriptionId, String fixedExitId,
                   String subscriptionName, String fixedExitName) {
        Binding {
            if (!"personal-chatgpt".equals(environmentId) || !validId(subscriptionId) || !validId(fixedExitId)
                    || !validLabel(subscriptionName) || !validLabel(fixedExitName)) {
                throw new IllegalArgumentException("Invalid personal route binding");
            }
        }

        private static boolean validId(String value) {
            return value != null && value.matches("[a-zA-Z0-9_-]{1,96}");
        }

        private static boolean validLabel(String value) {
            return value != null && !value.isBlank() && value.length() <= 120
                    && value.codePoints().noneMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT);
        }

        private JSONObject toJson() throws Exception {
            return new JSONObject().put("environmentId", environmentId).put("subscriptionId", subscriptionId)
                    .put("fixedExitId", fixedExitId).put("subscriptionName", subscriptionName).put("fixedExitName", fixedExitName);
        }

        private static Binding fromJson(JSONObject value) throws Exception {
            return new Binding(value.getString("environmentId"), value.getString("subscriptionId"), value.getString("fixedExitId"),
                    value.getString("subscriptionName"), value.getString("fixedExitName"));
        }

        @Override public String toString() { return "Binding[personal]"; }
    }

    static InetAddress parseAddress(String text) {
        if (text.length() > 64 || text.contains("%")) {
            throw new IllegalArgumentException("Invalid numeric address");
        }
        InetAddress address = InetAddresses.parseNumericAddress(text);
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isMulticastAddress()) {
            throw new IllegalArgumentException("Unusable address");
        }
        return address;
    }

    private static Config parseTunnel(String tunnelText) throws VpnController.Failure {
        if (tunnelText.trim().isEmpty() || tunnelText.length() > MAX_TUNNEL_LENGTH) {
            throw new VpnController.Failure("请输入单个 WireGuard 客户端配置。");
        }

        Config tunnel;
        try (BufferedReader reader = new BufferedReader(new StringReader(tunnelText))) {
            tunnel = Config.parse(reader);
        } catch (Exception invalid) {
            throw new VpnController.Failure("WireGuard 配置格式有误。请在设备上核对。");
        }

        Interface settings = tunnel.getInterface();
        if (settings.getAddresses().isEmpty() || settings.getDnsServers().isEmpty()
                || !settings.getDnsSearchDomains().isEmpty()
                || !settings.getExcludedApplications().isEmpty()
                || !settings.getIncludedApplications().isEmpty()) {
            throw new VpnController.Failure("配置须提供隧道地址和数字 DNS 地址，并覆盖整个工作资料。");
        }
        for (InetAddress dns : settings.getDnsServers()) {
            try {
                parseAddress(dns.getHostAddress());
            } catch (IllegalArgumentException invalid) {
                throw new VpnController.Failure("DNS 必须使用隧道内可达的数字地址。");
            }
        }

        if (tunnel.getPeers().size() != 1) {
            throw new VpnController.Failure("只支持一个固定的 WireGuard 入口。");
        }
        Peer peer = tunnel.getPeers().get(0);
        if (!peer.getEndpoint().isPresent()) {
            throw new VpnController.Failure("请输入 WireGuard 入口的数字 IP 和端口。");
        }
        try {
            InetEndpoint endpoint = peer.getEndpoint().get();
            String host = endpoint.getHost();
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            parseAddress(host);
            if (endpoint.getPort() == 0) {
                throw new IllegalArgumentException("Invalid endpoint port");
            }
        } catch (IllegalArgumentException invalid) {
            throw new VpnController.Failure("WireGuard 入口必须使用数字 IP 和有效端口。");
        }

        boolean hasV4 = false;
        boolean hasV6 = false;
        for (InetNetwork route : peer.getAllowedIps()) {
            InetAddress address = route.getAddress();
            if (route.getMask() == 0 && address.isAnyLocalAddress()) {
                hasV4 |= address instanceof Inet4Address;
                hasV6 |= address instanceof Inet6Address;
            }
        }
        if (!hasV4 || !hasV6 || peer.getAllowedIps().size() != 2) {
            throw new VpnController.Failure("AllowedIPs 须为 0.0.0.0/0, ::/0。");
        }
        return tunnel;
    }

    private static URI parseProbeUri(String probeUrl) throws VpnController.Failure {
        try {
            String value = probeUrl.trim();
            if (value.length() <= MAX_PROBE_LENGTH) {
                URI uri = URI.create(value);
                if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                        && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                        && uri.getRawQuery() == null && uri.getPort() != 0
                        && uri.getPort() <= 65_535 && "/probe".equals(uri.getRawPath())) {
                    return uri;
                }
            }
        } catch (IllegalArgumentException ignored) {
            // The displayed message never includes the configured endpoint.
        }
        throw new VpnController.Failure("请输入受控 HTTPS 探针地址（以 /probe 结尾）。");
    }
}

package org.fingerprintphone.mvp;

import org.json.JSONObject;

import java.io.EOFException;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.security.cert.CertificateException;
import java.util.EnumSet;
import java.util.List;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;

/** Offline host tests of the actual dev30 route recipe and HTTPS error classifier. */
public final class EntryIpv4RuntimeTest {
    private static final String ENTRY_HOST = "relay.fixture.invalid";
    private static final String EXIT_HOST = "exit.fixture.invalid";
    private static final String EXIT_IP = "192.0.2.33";
    private static final String UUID = "01234567-89ab-4def-a123-456789abcdef";

    private EntryIpv4RuntimeTest() { }

    public static void main(String[] args) throws Exception {
        Inet4Address override = (Inet4Address) InetAddress.getByAddress(new byte[]{8, 8, 4, 4});
        proveScopedOverride(override);
        proveIpv6ExitRetainsDualStack();
        proveIneligibleRoutesReject(override);
        proveRetryPolicy();
        System.out.println("PASS dev30 runtime: scoped numeric VMess override, original persisted route, IPv4/IPv6 egress DNS scoping, and retry policy");
    }

    private static void proveScopedOverride(Inet4Address override) throws Exception {
        List<ClashRoute.Node> entries = ClashRoute.parseNodes("proxies:\n"
                + vmess("Synthetic A", ENTRY_HOST, ", network: tcp, tls: false")
                + vmess("Synthetic B", "second.fixture.invalid", ""));
        ClashRoute route = makeRoute(entries.get(0)).withSubscriptionEntries(entries, entries.get(0));
        check(ENTRY_HOST.equals(route.retryableEntryHostname()), "plaintext VMess TCP domain qualifies");
        check("second.fixture.invalid".equals(makeRoute(entries.get(1)).retryableEntryHostname()), "implicit TCP and TLS defaults qualify");

        String storedBefore = route.toStoredJson().toString();
        JSONObject baseline = route.runtimeProfile();
        JSONObject numeric = route.runtimeProfile(override);
        var originalProxies = baseline.getJSONArray("proxies");
        var numericProxies = numeric.getJSONArray("proxies");
        check(originalProxies.length() == 2 && numericProxies.length() == 2, "exactly two runtime hops");
        JSONObject originalEntry = originalProxies.getJSONObject(0);
        JSONObject runtimeEntry = numericProxies.getJSONObject(0);
        check(ENTRY_HOST.equals(originalEntry.getString("server")) && override.getHostAddress().equals(runtimeEntry.getString("server")),
                "only session contains the numeric entry");
        originalEntry.remove("server");
        runtimeEntry.remove("server");
        check(same(originalEntry, runtimeEntry), "VMess credentials, transport, port, name all unchanged");

        JSONObject exit = numericProxies.getJSONObject(1);
        check(same(originalProxies.getJSONObject(1), exit) && EXIT_HOST.equals(exit.getString("server"))
                && "FP-ENTRY".equals(exit.getString("dialer-proxy")) && "socks5".equals(exit.getString("type"))
                && "fixture-user".equals(exit.getString("username")) && "fixture-pass".equals(exit.getString("password")),
                "authenticated fixed SOCKS5 definition unchanged");
        var rules = numeric.getJSONArray("rules");
        check(rules.length() == 4 && "NETWORK,udp,REJECT".equals(rules.get(0))
                && "DST-PORT,53,REJECT".equals(rules.get(1))
                && "IP-CIDR6,::/0,REJECT,no-resolve".equals(rules.get(2))
                && "MATCH,FP-EXIT".equals(rules.get(3)), "IPv4 egress rules must block IPv6 destinations and keep exit-only match");

        JSONObject originalDns = baseline.getJSONObject("dns");
        JSONObject runtimeDns = numeric.getJSONObject("dns");
        check(!runtimeDns.getBoolean("ipv6") && !runtimeDns.has("fake-ip-range6"),
                "IPv4 egress must disable IPv6 DNS and fake-ip-range6");
        check(numeric.getBoolean("ipv6"), "top-level ipv6 stays enabled for IPv6 entry nodes");
        JSONObject scoped = originalDns.getJSONObject("proxy-server-nameserver-policy");
        var directResolvers = scoped.getJSONArray(ENTRY_HOST);
        check(!scoped.has(EXIT_HOST) && directResolvers.length() == 2
                && "https://1.1.1.1/dns-query".equals(directResolvers.get(0))
                && "https://223.5.5.5/dns-query".equals(directResolvers.get(1)), "only existing domain entry gets its own bootstrap");
        check(!runtimeDns.has("proxy-server-nameserver-policy"), "numeric entry has no domain bootstrap exception");
        originalDns.remove("proxy-server-nameserver-policy");
        check(same(originalDns, runtimeDns), "application and exit-wide DNS policies identical");
        for (String group : List.of("default-nameserver", "nameserver", "proxy-server-nameserver")) {
            var resolver = runtimeDns.getJSONArray(group);
            check(resolver.length() == 1 && ((String) resolver.get(0)).endsWith("#FP-EXIT"), "all ordinary DNS stays on the exit");
        }

        baseline.remove("proxies");
        baseline.remove("dns");
        numeric.remove("proxies");
        numeric.remove("dns");
        check(same(baseline, numeric), "all remaining runtime settings including rules are identical");
        check(storedBefore.equals(route.toStoredJson().toString()), "no saved route or catalog mutation");
        check(ENTRY_HOST.equals(route.runtimeProfile(null).getJSONArray("proxies").getJSONObject(0).getString("server")),
                "domain fallback unchanged after session override");
        ClashRoute roundTrip = ClashRoute.fromJson(new JSONObject(storedBefore));
        check(roundTrip.hasSavedEntryList() && roundTrip.availableEntries().size() == 2
                && ENTRY_HOST.equals(roundTrip.retryableEntryHostname()) && EXIT_IP.equals(roundTrip.exitExpectedIp()),
                "old domain and expected exit survive storage round trip");
    }

    private static void proveIpv6ExitRetainsDualStack() throws Exception {
        List<ClashRoute.Node> entries = ClashRoute.parseNodes("proxies:\n"
                + vmess("Synthetic V6 Exit", ENTRY_HOST, ", network: tcp, tls: false"));
        ClashRoute v6Route = ClashRoute.create(entries.get(0), EXIT_HOST, "1080", "fixture-user", "fixture-pass", "2001:db8::33");
        check(v6Route.supportsIpv6Egress(), "IPv6 expected egress should enable IPv6 mode");
        JSONObject profile = v6Route.runtimeProfile();
        JSONObject dns = profile.getJSONObject("dns");
        check(dns.getBoolean("ipv6") && "fdfe:dcba:9875::1/64".equals(dns.getString("fake-ip-range6")),
                "IPv6 expected egress must keep dns.ipv6 and fake-ip-range6");
        var rules = profile.getJSONArray("rules");
        check(rules.length() == 3 && "NETWORK,udp,REJECT".equals(rules.get(0))
                && "DST-PORT,53,REJECT".equals(rules.get(1)) && "MATCH,FP-EXIT".equals(rules.get(2)),
                "IPv6 expected egress must not reject IPv6 destinations");
    }

    private static void proveIneligibleRoutesReject(Inet4Address override) throws Exception {
        String yaml = "proxies:\n"
                + vmess("TLS", ENTRY_HOST, ", network: tcp, tls: true, servername: relay.fixture.invalid")
                + vmess("WebSocket", ENTRY_HOST, ", network: ws, tls: false, ws-opts: {path: /fixture}")
                + vmess("gRPC", ENTRY_HOST, ", network: grpc, tls: false, grpc-opts: {grpc-service-name: fixture}")
                + vmess("Numeric IPv4", "192.0.2.71", ", network: tcp, tls: false")
                + vmess("Numeric IPv6", "2001:db8::71", ", network: tcp, tls: false")
                + "  - {name: SS, type: ss, server: relay.fixture.invalid, port: 443, cipher: aes-128-gcm, password: fixture}\n";
        List<ClashRoute.Node> rows = ClashRoute.parseNodes(yaml);
        check(rows.size() == 6, "all negative fixtures parsed as valid routes");
        for (ClashRoute.Node node : rows) {
            ClashRoute route = makeRoute(node);
            check(route.retryableEntryHostname() == null, "ineligible source cannot receive runtime IPv4");
            route.runtimeProfile();
            try {
                route.runtimeProfile(override);
                throw new AssertionError("ineligible override accepted");
            } catch (IllegalArgumentException rejected) {
                // The original route can still be configured using its own transport.
            }
        }
    }

    private static void proveRetryPolicy() {
        var retryable = EnumSet.of(ProbeIssue.DNS, ProbeIssue.TIMEOUT, ProbeIssue.TRANSPORT,
                ProbeIssue.TLS_HANDSHAKE_EARLY_CLOSE, ProbeIssue.TLS_EARLY_CLOSE);
        for (ProbeIssue issue : ProbeIssue.values()) {
            check(issue.canRetryEntryAddress() == retryable.contains(issue), "retryable error whitelist");
        }
        assertClassification(ProbeIssue.TIMEOUT, new SocketTimeoutException(), true);
        assertClassification(ProbeIssue.TLS_HANDSHAKE_EARLY_CLOSE, causedBy(new SSLHandshakeException("fixture"), new EOFException()), true);
        assertClassification(ProbeIssue.TLS_EARLY_CLOSE, causedBy(new SSLException("fixture"), new EOFException()), true);
        assertClassification(ProbeIssue.TLS_CERTIFICATE, causedBy(new SSLHandshakeException("fixture"), new CertificateException()), false);
        assertClassification(ProbeIssue.INVALID_RESPONSE, new ProtocolException(), false);
        check(!ProbeIssue.EXIT_MISMATCH.canRetryEntryAddress() && !ProbeIssue.HTTP_RESPONSE.canRetryEntryAddress(),
                "conclusive exit and HTTP failures stop");
    }

    private static void assertClassification(ProbeIssue expected, IOException error, boolean retryable) {
        ProbeIssue classified = ProbeIssue.classify(error);
        check(classified == expected && classified.canRetryEntryAddress() == retryable, "classified exception respects retry policy");
    }

    private static IOException causedBy(IOException error, Throwable cause) {
        error.initCause(cause);
        return error;
    }

    private static ClashRoute makeRoute(ClashRoute.Node entry) throws Exception {
        return ClashRoute.create(entry, EXIT_HOST, "1080", "fixture-user", "fixture-pass", EXIT_IP);
    }

    private static String vmess(String label, String host, String settings) {
        return "  - {name: '" + label + "', type: vmess, server: '" + host + "', port: 443, uuid: " + UUID
                + ", alterId: 0, cipher: auto" + settings + "}\n";
    }

    private static boolean same(Object first, Object second) throws Exception {
        return new JSONObject().put("value", first).toString().equals(new JSONObject().put("value", second).toString());
    }

    private static void check(boolean satisfied, String detail) {
        if (!satisfied) throw new AssertionError(detail);
    }
}

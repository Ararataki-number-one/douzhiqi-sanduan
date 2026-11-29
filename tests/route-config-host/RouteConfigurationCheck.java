package org.fingerprintphone.mvp;

import java.util.Base64;

public final class RouteConfigurationCheck {
    private static final String PROBE = "https://probe.example.invalid/probe";
    private static final String EGRESS = "198.51.100.20";

    public static void main(String[] args) throws Exception {
        byte[] one = new byte[32];
        byte[] two = new byte[32];
        one[0] = 17;
        two[0] = 29;
        String first = Base64.getEncoder().encodeToString(one);
        String second = Base64.getEncoder().encodeToString(two);
        String settings = "[Interface]\nPrivateKey = " + first
                + "\nAddress = 192.0.2.10/32\nDNS = 192.0.2.9\n";
        String peer = "[Peer]\nPublicKey = " + second
                + "\nEndpoint = 203.0.113.10:51820\nAllowedIPs = 0.0.0.0/0, ::/0\n";
        String valid = settings + peer;
        if (!RouteConfiguration.parse(valid, PROBE, EGRESS, true).probeOnly
                || RouteConfiguration.parse(valid, PROBE, EGRESS, false).probeOnly) {
            throw new AssertionError("Probe-only mode was not preserved");
        }
        reject("missing IPv6 default", valid.replace(", ::/0", ""), PROBE, EGRESS);
        reject("non-default IPv4", valid.replace("0.0.0.0/0", "192.0.2.0/24"), PROBE, EGRESS);
        reject("extra route", valid.replace("::/0", "::/0, 198.51.100.0/24"), PROBE, EGRESS);
        reject("excluded app", settings + "ExcludedApplications = com.example.app\n" + peer, PROBE, EGRESS);
        reject("included app", settings + "IncludedApplications = com.example.app\n" + peer, PROBE, EGRESS);
        reject("DNS hostname", valid.replace("DNS = 192.0.2.9", "DNS = resolver.example.invalid"), PROBE, EGRESS);
        reject("two peers", valid + peer, PROBE, EGRESS);
        reject("entry hostname", valid.replace("203.0.113.10", "entry.example.invalid"), PROBE, EGRESS);
        reject("entry port zero", valid.replace("51820", "0"), PROBE, EGRESS);
        reject("probe HTTP", valid, PROBE.replace("https", "http"), EGRESS);
        reject("probe credentials", valid, PROBE.replace("//", "//user@"), EGRESS);
        reject("probe query", valid, PROBE + "?token=placeholder", EGRESS);
        reject("non-numeric egress", valid, PROBE, "exit.example.invalid");
        System.out.println("VPN route validation 15/15 (host JVM, numeric-address shim)");
    }

    private static void reject(String name, String tunnel, String url, String egress) throws Exception {
        try {
            RouteConfiguration.parse(tunnel, url, egress, true);
        } catch (VpnController.Failure expected) {
            return;
        }
        throw new AssertionError("Unexpectedly accepted " + name);
    }
}
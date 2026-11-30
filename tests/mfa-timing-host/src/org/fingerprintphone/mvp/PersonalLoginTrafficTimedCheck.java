package org.fingerprintphone.mvp;

import android.net.ConnectivityManager;
import android.os.Handler;
import android.os.SystemClock;
import android.system.OsConstants;

import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** Local packet fixtures exercise accounting without sockets or Android credentials. */
public final class PersonalLoginTrafficTimedCheck {
    private static final int CHATGPT = 10123;
    private static final int GOOGLE = 10124;
    private static final int BROWSER = 10125;
    private static final int STORE = 10126;
    private static final int GEMINI_HOST = 10127;
    private static final int MANAGER = 10444;
    private static final int HTTPS = 443;
    private static final int DNS = 53;
    private static final int DOT = 853;
    private static final int FIN_ACK = 0x11;
    private static final int SYN = 0x02;
    private static final int SYN_ACK = 0x12;
    private static final int RST = 0x04;
    private static final int ACK = 0x10;
    private static final int PSH_ACK = 0x18;
    private static final byte[] LOCAL4 = {(byte) 192, 0, 2, 1};
    private static final byte[] PEER4 = {(byte) 198, 51, 100, 2};
    private static final byte[] LOCAL6 = {0x20, 1, 0x0d, (byte) 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1};
    private static final byte[] PEER6 = {0x20, 1, 0x0d, (byte) 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2};

    private PersonalLoginTrafficTimedCheck() {}

    public static void main(String[] args) throws InterruptedException {
        OwnerLookup lookups = new OwnerLookup();
        AtomicInteger cueCalls = new AtomicInteger();
        require(PersonalLoginTrafficCapture.snapshot() == null, "recorded before opt-in");
        long started = begin(() -> { cueCalls.incrementAndGet(); return true; });
        require(PersonalLoginTrafficCapture.snapshot().cueInMillis() == 15_000, "unexpected initial cue delay");
        require(!PersonalLoginTrafficCapture.start(CHATGPT, GOOGLE, BROWSER,
                () -> { throw new AssertionError("second capture played a cue"); }), "active capture restarted");

        at(started, 11_999);
        send(lookups, tcp(false, true, 50123, HTTPS, PSH_ACK, 90), true, true, true);
        at(started, 12_000);
        send(lookups, tcp(false, true, 50123, HTTPS, PSH_ACK, 11), true, true, true);
        at(started, 14_999);
        send(lookups, tcp(false, true, 50128, HTTPS, PSH_ACK, 13), true, true, true);
        require(!PersonalLoginTrafficCapture.snapshot().cuePlayed() && cueCalls.get() == 0,
                "cue fired prematurely");
        at(started, 15_000);
        require(PersonalLoginTrafficCapture.snapshot().cuePlayed() && cueCalls.get() == 1,
                "scheduled cue was not recorded");

        send(lookups, tcp(false, false, 50125, HTTPS, PSH_ACK, 17), false, true, true);
        send(lookups, tcp(false, false, 50128, HTTPS, PSH_ACK, 19), false, true, true);
        at(started, 15_008);
        send(lookups, tcp(false, true, 50123, HTTPS, PSH_ACK, 23), true, true, true);
        send(lookups, tcp(true, true, 50124, HTTPS, PSH_ACK, 29), true, true, true);
        send(lookups, tcp(false, true, 50125, HTTPS, PSH_ACK, 31), true, true, true);
        send(lookups, tcp(false, true, 50126, HTTPS, PSH_ACK, 37), true, true, true);
        send(lookups, tcp(false, true, 50129, HTTPS, PSH_ACK, 100), true, false, false);
        send(lookups, tcp(false, true, 50134, HTTPS, PSH_ACK, 100), true, true, true);
        send(lookups, tcp(false, true, 50135, HTTPS, PSH_ACK, 100), true, true, true);
        send(lookups, tcp(false, false, 50123, HTTPS, ACK, 0), false, true, true);
        send(lookups, udp(50125, HTTPS, 9), true, true, true);
        at(started, 16_000);
        send(lookups, tcp(false, false, 50123, HTTPS, PSH_ACK, 41), false, true, true);
        send(lookups, tcp(true, false, 50124, HTTPS, PSH_ACK, 43), false, true, true);
        send(lookups, tcp(false, false, 50127, HTTPS, PSH_ACK, 47), false, true, true);
        at(started, 32_999);
        send(lookups, tcp(true, false, 50124, HTTPS, PSH_ACK, 53), false, true, true);

        await(() -> {
            var capture = PersonalLoginTrafficCapture.snapshot();
            return capture.chatGptReplyFlows() > 0 && capture.googleReplyFlows() > 0
                    && second(capture, 0).browser().udp443Sent() == 1
                    && second(capture, 0).chatGpt().blockedPackets() == 1
                    && second(capture, 1).chatGpt().tcpDownBytes() >= 88
                    && second(capture, 17).google().tcpDownBytes() == 53;
        });
        at(started, 33_000);
        require(!PersonalLoginTrafficCapture.snapshot().running(), "capture did not expire after last bucket");
        send(lookups, tcp(true, false, 50124, HTTPS, PSH_ACK, 100), false, true, true);
        var done = PersonalLoginTrafficCapture.snapshot();
        require(done.timeline().size() == 21 && done.timeline().stream().allMatch(PersonalLoginTrafficCapture.Second::covered),
                "completed capture should cover all 21 seconds");
        require(done.chatGptReplyFlows() == 1 && done.googleReplyFlows() == 1 && done.browserReplyFlows() == 0,
                "reply flow counted uplink before cue, reversed order or two different tuples");
        require(second(done, -3).chatGpt().tcpUpBytes() == 11 && second(done, -1).chatGpt().tcpUpBytes() == 13,
                "incorrect sample boundaries before cue");
        require(second(done, 0).chatGpt().tcpUpBytes() == 60 && second(done, 0).chatGpt().tcpDownBytes() == 19
                && second(done, 0).google().tcpUpBytes() == 29 && second(done, 0).browser().tcpUpBytes() == 31,
                "incorrect role/direction partition at cue");
        require(second(done, 1).chatGpt().tcpDownBytes() == 88 && second(done, 1).google().tcpDownBytes() == 43
                && second(done, 17).google().tcpDownBytes() == 53, "incorrect post-cue sample boundary");

        long shifted = begin(() -> { cueCalls.incrementAndGet(); return true; });
        at(shifted, 12_499);
        send(lookups, tcp(false, true, 50123, HTTPS, PSH_ACK, 99), true, true, true);
        at(shifted, 12_500);
        send(lookups, tcp(false, true, 50123, HTTPS, PSH_ACK, 5), true, true, true);
        at(shifted, 15_500);
        require(PersonalLoginTrafficCapture.snapshot().cuePlayed(), "inclusive 500 ms cue delay refused");
        at(shifted, 33_000);
        require(PersonalLoginTrafficCapture.snapshot().running(), "shifted capture expired at planned deadline");
        at(shifted, 33_499);
        send(lookups, tcp(false, false, 50123, HTTPS, PSH_ACK, 7), false, true, true);
        await(() -> second(PersonalLoginTrafficCapture.snapshot(), 17).chatGpt().tcpDownBytes() != 0);
        at(shifted, 33_500);
        var shiftedResult = PersonalLoginTrafficCapture.snapshot();
        require(!shiftedResult.running() && second(shiftedResult, -3).chatGpt().tcpUpBytes() == 5
                && second(shiftedResult, 17).chatGpt().tcpDownBytes() == 7,
                "buckets were not anchored to actual audible cue");

        long late = begin(() -> { cueCalls.incrementAndGet(); return true; });
        at(late, 15_501);
        require(!PersonalLoginTrafficCapture.snapshot().cuePlayed(), "late cue was accepted");
        at(late, 33_000);
        require(PersonalLoginTrafficCapture.snapshot().timeline().isEmpty(), "invalid timing produced evidence");

        long silent = begin(() -> false);
        at(silent, 15_000);
        require(!PersonalLoginTrafficCapture.snapshot().cuePlayed(), "failed sound callback marked cue valid");
        at(silent, 33_000);
        require(PersonalLoginTrafficCapture.snapshot().timeline().isEmpty(), "silent cue produced evidence");

        long slow = begin(() -> { SystemClock.advance(501); return true; });
        at(slow, 15_000);
        require(!PersonalLoginTrafficCapture.snapshot().cuePlayed(), "cue callback that took over 500 ms was accepted");
        at(slow, 33_000);
        require(PersonalLoginTrafficCapture.snapshot().timeline().isEmpty(), "slow sound startup produced evidence");

        int called = cueCalls.get();
        long cancelled = begin(() -> { cueCalls.incrementAndGet(); return true; });
        at(cancelled, 2_000);
        var stopped = PersonalLoginTrafficCapture.finish();
        require(!stopped.running() && !stopped.cuePlayed() && stopped.timeline().isEmpty(), "early stop kept evidence");
        at(cancelled, 33_000);
        require(cueCalls.get() == called && PersonalLoginTrafficCapture.snapshot().equals(stopped),
                "canceled callback modified completed result");

        long partial = begin(() -> true);
        at(partial, 15_000);
        at(partial, 16_100);
        var partialResult = PersonalLoginTrafficCapture.finish();
        require(partialResult.cuePlayed() && second(partialResult, 0).covered()
                && !second(partialResult, 1).covered() && !second(partialResult, 17).covered(),
                "incomplete or future second was marked fully covered");

        verifyControlDnsAndLifecycle(lookups);
        verifyGeminiHostAttribution(lookups);
        System.out.println("PASS: cue timing, 21s window boundaries, Play Store & Gemini host attribution, role/tuple/time ordering, control/DNS/lifecycle metadata, silent/late cue, expiry and cancellation.");
    }

    private static void verifyGeminiHostAttribution(OwnerLookup lookups) throws InterruptedException {
        long started = SystemClock.elapsedRealtime();
        require(PersonalLoginTrafficCapture.start(CHATGPT, GEMINI_HOST, "Gemini", GOOGLE, BROWSER, STORE, MANAGER,
                () -> true, null), "could not start Gemini capture");
        at(started, 15_000);
        at(started, 16_000);
        send(lookups, tcp(false, true, 50138, HTTPS, PSH_ACK, 300), true, true, true);
        send(lookups, tcp(false, false, 50138, HTTPS, PSH_ACK, 600), false, true, true);
        await(() -> PersonalLoginTrafficCapture.snapshot().chatGpt().tcpDownBytes() == 600);
        at(started, 33_000);
        var snap = PersonalLoginTrafficCapture.snapshot();
        require("Gemini".equals(snap.targetLabel()) && snap.chatGpt().tcpUpBytes() == 300
                && snap.chatGpt().tcpDownBytes() == 600 && snap.chatGptReplyFlows() == 1,
                "Gemini host attribution mismatch: " + snap);
    }

    private static void verifyControlDnsAndLifecycle(OwnerLookup lookups) throws InterruptedException {
        VpnTrace trace = new VpnTrace();
        long[] gen = { 5 };
        long[] tEpoch = { 2 };
        long[] nEpoch = { 10 };
        long started = SystemClock.elapsedRealtime();
        require(PersonalLoginTrafficCapture.start(CHATGPT, GOOGLE, BROWSER, STORE, MANAGER, () -> true,
                () -> new PersonalLoginTrafficCapture.LifecycleState(gen[0], tEpoch[0], nEpoch[0], trace.entriesSnapshot())),
                "could not start metadata capture");

        at(started, 5_000);
        trace.add(VpnTrace.Event.LEASE_PUBLISHED, VpnTrace.Scope.ROUTE, nEpoch[0], tEpoch[0]);
        at(started, 15_000); // cue
        require(PersonalLoginTrafficCapture.snapshot().cuePlayed(), "metadata capture cue failed");

        // Post-cue IPv6 SYN with no SYN-ACK, IPv4 SYN + SYN-ACK + RST + FIN, Play Store reply flow past +8s, DNS, DoT, non-443, manager, other UID, relay retry/drop.
        at(started, 16_000);
        send(lookups, tcp(false, true, 50123, HTTPS, SYN, 0), true, true, true, 2, false);
        send(lookups, tcp(false, false, 50123, HTTPS, SYN_ACK, 0), false, true, true, 0, false);
        send(lookups, tcp(false, false, 50123, HTTPS, RST, 0), false, true, true, 0, false);
        send(lookups, tcp(false, true, 50123, HTTPS, FIN_ACK, 0), true, true, true, 0, false);
        send(lookups, tcp(true, true, 50126, HTTPS, SYN, 0), true, true, false, 0, false, true); // IPv6 fast-rejected
        send(lookups, tcp(false, true, 50139, HTTPS, SYN, 0), true, true, true, 0, true, false); // UNRESOLVED flow with drop
        send(lookups, udp(51000, DNS, 32), true, true, true, 0, false);
        send(lookups, udpReply(51000, DNS, 48), false, true, true, 0, false);
        send(lookups, tcp(false, true, 51001, DOT, PSH_ACK, 40), true, true, true, 0, false);
        send(lookups, tcp(false, true, 51002, 80, PSH_ACK, 20), true, true, true, 0, false);
        send(lookups, tcp(false, true, 51004, 8443, PSH_ACK, 20), true, true, true, 0, false);
        send(lookups, udp(51003, 3478, 12), true, false, false, 0, false);
        send(lookups, tcp(false, true, 50136, HTTPS, PSH_ACK, 50), true, true, true, 0, false); // MANAGER
        send(lookups, tcp(false, true, 50134, HTTPS, PSH_ACK, 60), true, true, true, 0, false); // OTHER
        send(lookups, tcp(false, true, 50137, HTTPS, SYN, 0), true, true, true, 0, false); // STORE
        send(lookups, tcp(false, false, 50137, HTTPS, SYN_ACK, 0), false, true, true, 0, false);
        send(lookups, tcp(false, true, 50137, HTTPS, PSH_ACK, 120), true, true, true, 0, false);
        at(started, 27_500); // +12.5s (beyond previous +8s cutoff)
        send(lookups, tcp(false, false, 50137, HTTPS, PSH_ACK, 240), false, true, true, 0, false);

        gen[0] = 6;
        tEpoch[0] = 3;
        nEpoch[0] = 12;
        trace.add(VpnTrace.Event.CALLBACK_LINK, VpnTrace.Scope.BEST_UNDERLAY, nEpoch[0], tEpoch[0]);
        trace.add(VpnTrace.Event.VERIFY_BLOCKED, VpnTrace.Scope.ROUTE, nEpoch[0], tEpoch[0]);
        trace.add(VpnTrace.Event.FORWARDING_STOPPED, VpnTrace.Scope.ROUTE, nEpoch[0], tEpoch[0]);
        trace.add(VpnTrace.Event.TUN_ATTACHED, VpnTrace.Scope.ROUTE, nEpoch[0], tEpoch[0]);

        await(() -> {
            var snap = PersonalLoginTrafficCapture.snapshot();
            return snap.chatGpt().tcpSynSent() == 2 && snap.tunnelMeta().manager443Packets() == 1
                    && snap.tunnelMeta().otherUid443Packets() == 1 && snap.storeReplyFlows() == 1;
        });
        at(started, 33_000);
        var snap = PersonalLoginTrafficCapture.snapshot();
        require(!snap.running(), "metadata capture should finish at +18s");
        require(snap.storeIncluded() && snap.store().tcpUpBytes() == 120 && snap.store().tcpDownBytes() == 240
                && snap.store().tcpSynSent() == 1 && snap.store().tcpSynAckRecv() == 1
                && snap.storeReplyFlows() == 1 && second(snap, 12).store().tcpDownBytes() == 240,
                "Play Store attribution or extended +12s bucket mismatch: " + snap.store());
        require(snap.chatGpt().tcpSynSent() == 2 && snap.chatGpt().tcpSynAckRecv() == 1,
                "TCP SYN / SYN-ACK mismatch: " + snap.chatGpt());
        require(snap.chatGpt().tcpRstRecv() == 1 && snap.chatGpt().tcpFinPackets() == 1
                && snap.chatGpt().ipv6TcpPackets() == 1, "TCP RST/FIN/IPv6 mismatch: " + snap.chatGpt());
        require(snap.chatGpt().postCueSynSent() == 2 && snap.chatGpt().postCueSynAckRecv() == 1
                && snap.chatGpt().postCueRst() == 1 && snap.chatGpt().postCueFin() == 1,
                "post-cue control counts mismatch: " + snap.chatGpt());
        var meta = snap.tunnelMeta();
        require(meta.dnsQueries() == 1 && meta.dnsReplies() == 1 && meta.dnsBlocked() == 0, "DNS meta mismatch: " + meta);
        require(meta.dot853Packets() == 1 && meta.http80TcpPackets() == 1 && meta.otherPortTcpPackets() == 1
                && meta.otherPortUdpPackets() == 1 && meta.otherPortBlocked() == 1, "non-443 meta mismatch: " + meta);
        require(meta.manager443Packets() == 1 && meta.otherUid443Packets() == 1, "UID split mismatch: " + meta);
        require(meta.relayWriteRetries() == 2 && meta.relayWriteDrops() == 1, "relay retry/drop mismatch: " + meta);
        require(meta.ipv6FastRejects() == 1 && meta.fakeIpv6TcpPackets() == 0 && meta.otherIpv6TcpPackets() == 1,
                "IPv6 fast-reject/prefix meta mismatch: " + meta);
        require(snap.chatGpt().blockedPackets() == 0 && snap.unattributedPackets() == 1
                && snap.unattributed443().tcpSynSent() == 1, "unresolved443 breakdown mismatch: " + snap);
        var life = snap.lifecycle();
        require(life.available() && life.routeGenerationChanged() && life.transportEpochChanged()
                && life.networkEpochDelta() == 2 && life.leaseRenewals() == 1 && life.verifyBlocks() == 1
                && life.forwardingStops() == 1 && life.tunAttaches() == 1 && life.underlayCallbacks() == 1
                && life.recentStages().size() == 5, "lifecycle mismatch: " + life);
    }

    private static long begin(BooleanSupplier cue) {
        long started = SystemClock.elapsedRealtime();
        require(PersonalLoginTrafficCapture.start(CHATGPT, GOOGLE, BROWSER, cue), "could not begin new capture");
        return started;
    }

    private static void at(long started, long offset) {
        SystemClock.moveTo(started + offset);
        Handler.runDue();
    }

    private static PersonalLoginTrafficCapture.Second second(PersonalLoginTrafficCapture.Snapshot snapshot,
                                                            int relative) {
        return snapshot.timeline().stream().filter(row -> row.relativeSecond() == relative).findFirst()
                .orElseThrow(() -> new AssertionError("missing relative second " + relative));
    }

    private static void send(ConnectivityManager manager, byte[] packet, boolean outbound, boolean verified,
                             boolean forwarded) {
        PersonalLoginTrafficCapture.observe(manager, packet, packet.length, outbound, verified, forwarded);
    }

    private static void send(ConnectivityManager manager, byte[] packet, boolean outbound, boolean verified,
                             boolean forwarded, int writeRetries, boolean writeDropped) {
        send(manager, packet, outbound, verified, forwarded, writeRetries, writeDropped, false);
    }

    private static void send(ConnectivityManager manager, byte[] packet, boolean outbound, boolean verified,
                             boolean forwarded, int writeRetries, boolean writeDropped, boolean ipv6FastRejected) {
        PersonalLoginTrafficCapture.observe(manager, packet, packet.length, outbound, verified, forwarded,
                writeRetries, writeDropped, ipv6FastRejected);
    }

    private static byte[] tcp(boolean ipv6, boolean outbound, int localPort, int remotePort, int flags,
                              int payloadBytes) {
        int ipHeader = ipv6 ? 40 : 20;
        int tcpHeader = 20;
        byte[] packet = new byte[ipHeader + tcpHeader + payloadBytes];
        header(packet, ipv6, outbound, OsConstants.IPPROTO_TCP);
        ports(packet, ipHeader, outbound, localPort, remotePort);
        packet[ipHeader + 12] = 0x50;
        packet[ipHeader + 13] = (byte) flags;
        return packet;
    }

    private static byte[] udp(int localPort, int remotePort, int payloadBytes) {
        int ipHeader = 20;
        int udpHeader = 8;
        byte[] packet = new byte[ipHeader + udpHeader + payloadBytes];
        header(packet, false, true, OsConstants.IPPROTO_UDP);
        ports(packet, ipHeader, true, localPort, remotePort);
        put16(packet, ipHeader + 4, udpHeader + payloadBytes);
        return packet;
    }

    private static byte[] udpReply(int localPort, int remotePort, int payloadBytes) {
        int ipHeader = 20;
        int udpHeader = 8;
        byte[] packet = new byte[ipHeader + udpHeader + payloadBytes];
        header(packet, false, false, OsConstants.IPPROTO_UDP);
        ports(packet, ipHeader, false, localPort, remotePort);
        put16(packet, ipHeader + 4, udpHeader + payloadBytes);
        return packet;
    }

    private static void header(byte[] packet, boolean ipv6, boolean outbound, int protocol) {
        byte[] local = ipv6 ? LOCAL6 : LOCAL4;
        byte[] peer = ipv6 ? PEER6 : PEER4;
        int addresses = ipv6 ? 8 : 12;
        packet[0] = (byte) (ipv6 ? 0x60 : 0x45);
        put16(packet, ipv6 ? 4 : 2, ipv6 ? packet.length - 40 : packet.length);
        packet[ipv6 ? 6 : 9] = (byte) protocol;
        System.arraycopy(outbound ? local : peer, 0, packet, addresses, local.length);
        System.arraycopy(outbound ? peer : local, 0, packet, addresses + local.length, peer.length);
    }

    private static void ports(byte[] packet, int offset, boolean outbound, int localPort, int remotePort) {
        put16(packet, offset, outbound ? localPort : remotePort);
        put16(packet, offset + 2, outbound ? remotePort : localPort);
    }

    private static void put16(byte[] data, int offset, int value) {
        data[offset] = (byte) (value >>> 8);
        data[offset + 1] = (byte) value;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void await(BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!ready.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        if (!ready.getAsBoolean()) {
            throw new AssertionError("capture counters did not settle: " + PersonalLoginTrafficCapture.snapshot());
        }
    }

    private static final class OwnerLookup extends ConnectivityManager {
        @Override public int getConnectionOwnerUid(int protocol, InetSocketAddress local, InetSocketAddress remote) {
            require(remote.getPort() == HTTPS, "expected only normalized remote HTTPS port");
            require(local.getAddress().getAddress().length == remote.getAddress().getAddress().length,
                    "address families mixed when normalizing tuple");
            boolean ipv6 = local.getAddress().getAddress().length == 16;
            require(Arrays.equals(local.getAddress().getAddress(), ipv6 ? LOCAL6 : LOCAL4)
                    && Arrays.equals(remote.getAddress().getAddress(), ipv6 ? PEER6 : PEER4),
                    "IP addresses reconstructed incorrectly or reversed");
            return switch (local.getPort()) {
                case 50123, 50126, 50127, 50128, 50129 -> CHATGPT;
                case 50124 -> GOOGLE;
                case 50125 -> BROWSER;
                case 50134 -> 10999;
                case 50136 -> MANAGER;
                case 50137 -> STORE;
                case 50138 -> GEMINI_HOST;
                default -> -1;
            };
        }
    }
}

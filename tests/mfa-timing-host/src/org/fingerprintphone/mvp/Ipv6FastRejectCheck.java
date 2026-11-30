package org.fingerprintphone.mvp;

import java.net.InetAddress;
import java.util.Arrays;

/** Host unit checks for Ipv6FastReject TCP RST / ICMPv6 No Route packet synthesis. */
public final class Ipv6FastRejectCheck {
    private static final byte[] SRC6 = addr("fdfe:dcba:9876::1");
    private static final byte[] DST6 = addr("2606:4700::6812:202f");
    private static final byte[] MCAST6 = addr("ff02::1");

    private Ipv6FastRejectCheck() { }

    public static void main(String[] args) {
        byte[] reply = new byte[Ipv6FastReject.MAX_REPLY_BYTES];

        // 1. IPv4 packet must return -1 (pass through untouched).
        byte[] ipv4 = new byte[40];
        ipv4[0] = 0x45;
        require(!Ipv6FastReject.isIpv6(ipv4, ipv4.length), "IPv4 misclassified as IPv6");
        require(Ipv6FastReject.buildReply(ipv4, ipv4.length, reply) == -1, "IPv4 should return -1");

        // 2. IPv6 TCP SYN -> 60-byte IPv6 TCP RST+ACK with swapped addresses/ports, seq=0, ack=origSeq+1, valid checksum.
        byte[] syn = ipv6Tcp(SRC6, DST6, 51234, 443, 0x11223344, 0, 0x02, new byte[0]);
        int len = Ipv6FastReject.buildReply(syn, syn.length, reply);
        require(len == 60, "expected 60-byte TCP RST+ACK, got " + len);
        require((reply[0] & 0xf0) == 0x60 && u16(reply, 4) == 20 && reply[6] == 6, "bad IPv6 TCP RST header");
        require(Arrays.equals(Arrays.copyOfRange(reply, 8, 24), DST6), "RST src IPv6 != orig dst");
        require(Arrays.equals(Arrays.copyOfRange(reply, 24, 40), SRC6), "RST dst IPv6 != orig src");
        require(u16(reply, 40) == 443 && u16(reply, 42) == 51234, "RST ports not swapped");
        require(i32(reply, 44) == 0 && i32(reply, 48) == 0x11223345, "RST seq/ack mismatch");
        require((reply[53] & 0xff) == 0x14, "expected RST|ACK (0x14), got " + (reply[53] & 0xff));
        require(Ipv6FastReject.ipv6UpperChecksum(reply, 8, 24, 6, 40, 20) == 0, "TCP RST+ACK checksum invalid");

        // 3. IPv6 TCP ACK with data -> 60-byte TCP RST (0x04) with seq=origAck, ack=0, valid checksum.
        byte[] ackPkt = ipv6Tcp(SRC6, DST6, 51234, 443, 1000, 7777, 0x18, new byte[]{1, 2, 3});
        int ackLen = Ipv6FastReject.buildReply(ackPkt, ackPkt.length, reply);
        require(ackLen == 60 && (reply[53] & 0xff) == 0x04
                && i32(reply, 44) == 7777 && i32(reply, 48) == 0
                && Ipv6FastReject.ipv6UpperChecksum(reply, 8, 24, 6, 40, 20) == 0, "ACK->RST invalid");

        // 4. IPv6 TCP RST -> drop silently (0), never cause RST loop.
        byte[] rst = ipv6Tcp(SRC6, DST6, 51234, 443, 1000, 0, 0x04, new byte[0]);
        require(Ipv6FastReject.buildReply(rst, rst.length, reply) == 0, "RST must not trigger another RST");

        // 5. IPv6 UDP -> ICMPv6 Destination Unreachable (Type 1, Code 0) with valid checksum.
        byte[] udp = ipv6Udp(SRC6, DST6, 54000, 443, new byte[120]);
        int icmpLen = Ipv6FastReject.buildReply(udp, udp.length, reply);
        require(icmpLen == 48 + udp.length, "unexpected ICMPv6 length " + icmpLen);
        require((reply[0] & 0xf0) == 0x60 && reply[6] == 58, "bad ICMPv6 IPv6 header");
        require(reply[40] == 1 && reply[41] == 0, "expected ICMPv6 Type 1 Code 0");
        require(Arrays.equals(Arrays.copyOfRange(reply, 24, 40), SRC6), "ICMPv6 dst != orig src");
        require(Ipv6FastReject.ipv6UpperChecksum(reply, 8, 24, 58, 40, icmpLen - 40) == 0, "ICMPv6 checksum invalid");

        // 6. Multicast IPv6 -> silent drop (0).
        byte[] mcast = ipv6Udp(SRC6, MCAST6, 5353, 5353, new byte[16]);
        require(Ipv6FastReject.buildReply(mcast, mcast.length, reply) == 0, "multicast must drop silently");

        // 7. IPv6 TCP SYN behind a Hop-by-Hop extension header -> still produces valid RST+ACK.
        byte[] extSyn = new byte[40 + 8 + 20];
        extSyn[0] = 0x60;
        put16(extSyn, 4, 28);
        extSyn[6] = 0; // Hop-by-Hop
        extSyn[7] = 64;
        System.arraycopy(SRC6, 0, extSyn, 8, 16);
        System.arraycopy(DST6, 0, extSyn, 24, 16);
        extSyn[40] = 6; // next header = TCP
        extSyn[41] = 0; // 8 bytes total
        put16(extSyn, 48, 52000);
        put16(extSyn, 50, 443);
        put32(extSyn, 52, 900);
        extSyn[60] = 0x50;
        extSyn[61] = 0x02;
        int extLen = Ipv6FastReject.buildReply(extSyn, extSyn.length, reply);
        require(extLen == 60 && u16(reply, 40) == 443 && u16(reply, 42) == 52000
                && i32(reply, 48) == 901 && Ipv6FastReject.ipv6UpperChecksum(reply, 8, 24, 6, 40, 20) == 0,
                "extension header TCP SYN fast-reject failed");

        System.out.println("PASS: Ipv6FastReject TCP RST+ACK, ACK->RST, RST drop, ICMPv6 No Route, multicast drop, and extension headers.");
    }

    private static byte[] ipv6Tcp(byte[] src, byte[] dst, int sp, int dp, int seq, int ack, int flags, byte[] payload) {
        int tcpLen = 20 + payload.length;
        byte[] p = new byte[40 + tcpLen];
        p[0] = 0x60; put16(p, 4, tcpLen); p[6] = 6; p[7] = 64;
        System.arraycopy(src, 0, p, 8, 16);
        System.arraycopy(dst, 0, p, 24, 16);
        put16(p, 40, sp); put16(p, 42, dp); put32(p, 44, seq); put32(p, 48, ack);
        p[52] = 0x50; p[53] = (byte) flags;
        System.arraycopy(payload, 0, p, 60, payload.length);
        put16(p, 56, Ipv6FastReject.ipv6UpperChecksum(p, 8, 24, 6, 40, tcpLen));
        return p;
    }

    private static byte[] ipv6Udp(byte[] src, byte[] dst, int sp, int dp, byte[] payload) {
        int udpLen = 8 + payload.length;
        byte[] p = new byte[40 + udpLen];
        p[0] = 0x60; put16(p, 4, udpLen); p[6] = 17; p[7] = 64;
        System.arraycopy(src, 0, p, 8, 16);
        System.arraycopy(dst, 0, p, 24, 16);
        put16(p, 40, sp); put16(p, 42, dp); put16(p, 44, udpLen);
        System.arraycopy(payload, 0, p, 48, payload.length);
        put16(p, 46, Ipv6FastReject.ipv6UpperChecksum(p, 8, 24, 17, 40, udpLen));
        return p;
    }

    private static byte[] addr(String s) {
        try { return InetAddress.getByName(s).getAddress(); } catch (Exception e) { throw new AssertionError(e); }
    }
    private static int u16(byte[] b, int o) { return ((b[o] & 0xff) << 8) | (b[o + 1] & 0xff); }
    private static int i32(byte[] b, int o) {
        return ((b[o] & 0xff) << 24) | ((b[o + 1] & 0xff) << 16) | ((b[o + 2] & 0xff) << 8) | (b[o + 3] & 0xff);
    }
    private static void put16(byte[] b, int o, int v) { b[o] = (byte) (v >>> 8); b[o + 1] = (byte) v; }
    private static void put32(byte[] b, int o, int v) {
        b[o] = (byte) (v >>> 24); b[o + 1] = (byte) (v >>> 16); b[o + 2] = (byte) (v >>> 8); b[o + 3] = (byte) v;
    }
    private static void require(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
}

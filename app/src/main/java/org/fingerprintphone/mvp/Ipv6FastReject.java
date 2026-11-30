package org.fingerprintphone.mvp;

import java.util.Arrays;

/**
 * Generates local IPv6 TCP RST / ICMPv6 Destination Unreachable replies inside the TUN relay
 * for IPv4-only verified exits. This keeps ::/0 captured inside the VPN (zero IPv6 leak) while
 * avoiding gVisor's SYN-ACK -> ClientHello -> FIN stall so dual-stack clients fall back to IPv4.
 */
final class Ipv6FastReject {
    static final int MAX_REPLY_BYTES = 1280;
    private static final int PROTO_TCP = 6;
    private static final int PROTO_UDP = 17;
    private static final int PROTO_ICMPV6 = 58;
    private static final int FLAG_FIN = 0x01;
    private static final int FLAG_SYN = 0x02;
    private static final int FLAG_RST = 0x04;
    private static final int FLAG_ACK = 0x10;
    // Peer router address inside ClashVpnService's fdfe:dcba:9876::1/126 link.
    private static final byte[] ROUTER_PEER6 = {
            (byte) 0xfd, (byte) 0xfe, (byte) 0xdc, (byte) 0xba, (byte) 0x98, 0x76, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 2
    };

    private Ipv6FastReject() { }

    static boolean isIpv6(byte[] packet, int count) {
        return packet != null && count >= 1 && count <= packet.length && ((packet[0] & 0xff) >>> 4) == 6;
    }

    /**
     * Inspects an outbound packet.
     * Returns -1 if not IPv6, 0 if IPv6 should be dropped silently without forwarding,
     * or the positive byte length written to {@code reply} for injection back into the TUN.
     */
    static int buildReply(byte[] packet, int count, byte[] reply) {
        if (!isIpv6(packet, count)) return -1;
        if (count < 40 || reply == null || reply.length < 60) return 0;
        if (u16(packet, 4) + 40 != count) return 0;
        // Never reply to multicast destinations or unspecified/multicast sources.
        if ((packet[24] & 0xff) == 0xff || (packet[8] & 0xff) == 0xff || isUnspecified(packet, 8)) return 0;

        int offset = 40;
        int protocol = packet[6] & 0xff;
        for (int extensions = 0; protocol == 0 || protocol == 43 || protocol == 60; extensions++) {
            if (extensions == 8 || count - offset < 8) return 0;
            protocol = packet[offset] & 0xff;
            offset += 8 * (1 + (packet[offset + 1] & 0xff));
            if (offset > count) return 0;
        }

        if (protocol == PROTO_TCP) {
            return buildTcpReset(packet, count, offset, reply);
        }
        if (protocol == PROTO_UDP) {
            return buildIcmpv6NoRoute(packet, count, offset, reply);
        }
        return 0;
    }

    private static int buildTcpReset(byte[] packet, int count, int offset, byte[] reply) {
        if (count - offset < 20) return 0;
        int tcpHeader = ((packet[offset + 12] & 0xff) >>> 4) * 4;
        if (tcpHeader < 20 || offset + tcpHeader > count) return 0;
        int flags = packet[offset + 13] & 0xff;
        // RFC 9293: never emit a RST in response to a RST.
        if ((flags & FLAG_RST) != 0) return 0;

        Arrays.fill(reply, 0, 60, (byte) 0);
        reply[0] = 0x60;
        put16(reply, 4, 20);
        reply[6] = PROTO_TCP;
        reply[7] = 64;
        // Swap IPv6 source and destination.
        System.arraycopy(packet, 24, reply, 8, 16);
        System.arraycopy(packet, 8, reply, 24, 16);

        // Swap TCP ports.
        reply[40] = packet[offset + 2];
        reply[41] = packet[offset + 3];
        reply[42] = packet[offset];
        reply[43] = packet[offset + 1];

        int origSeq = i32(packet, offset + 4);
        int origAck = i32(packet, offset + 8);
        if ((flags & FLAG_ACK) != 0) {
            put32(reply, 44, origAck);
            put32(reply, 48, 0);
            reply[53] = FLAG_RST;
        } else {
            int payloadLen = count - offset - tcpHeader;
            int segLen = payloadLen + (((flags & FLAG_SYN) != 0) ? 1 : 0) + (((flags & FLAG_FIN) != 0) ? 1 : 0);
            put32(reply, 44, 0);
            put32(reply, 48, origSeq + segLen);
            reply[53] = (byte) (FLAG_RST | FLAG_ACK);
        }
        reply[52] = 0x50; // 20-byte TCP header
        put16(reply, 56, ipv6UpperChecksum(reply, 8, 24, PROTO_TCP, 40, 20));
        return 60;
    }

    private static int buildIcmpv6NoRoute(byte[] packet, int count, int offset, byte[] reply) {
        if (count - offset < 8 || reply.length < 48) return 0;
        int quoted = Math.min(count, Math.min(reply.length, MAX_REPLY_BYTES) - 48);
        int icmpLen = 8 + quoted;
        Arrays.fill(reply, 0, 48, (byte) 0);
        reply[0] = 0x60;
        put16(reply, 4, icmpLen);
        reply[6] = PROTO_ICMPV6;
        reply[7] = 64;
        System.arraycopy(ROUTER_PEER6, 0, reply, 8, 16);
        System.arraycopy(packet, 8, reply, 24, 16);

        // RFC 4443 Type 1 (Destination Unreachable), Code 0 (No route to destination -> ENETUNREACH).
        reply[40] = 1;
        reply[41] = 0;
        System.arraycopy(packet, 0, reply, 48, quoted);
        put16(reply, 42, ipv6UpperChecksum(reply, 8, 24, PROTO_ICMPV6, 40, icmpLen));
        return 40 + icmpLen;
    }

    private static boolean isUnspecified(byte[] packet, int offset) {
        for (int i = 0; i < 16; i++) {
            if (packet[offset + i] != 0) return false;
        }
        return true;
    }

    static int ipv6UpperChecksum(byte[] packet, int srcOff, int dstOff, int nextHeader, int bodyOff, int bodyLen) {
        int sum = 0;
        for (int i = 0; i < 16; i += 2) {
            sum += u16(packet, srcOff + i);
            sum += u16(packet, dstOff + i);
        }
        sum += (bodyLen >>> 16) & 0xffff;
        sum += bodyLen & 0xffff;
        sum += nextHeader & 0xff;

        int i = 0;
        while (i + 1 < bodyLen) {
            sum += u16(packet, bodyOff + i);
            i += 2;
        }
        if (i < bodyLen) {
            sum += (packet[bodyOff + i] & 0xff) << 8;
        }
        while ((sum >>> 16) != 0) {
            sum = (sum & 0xffff) + (sum >>> 16);
        }
        return (~sum) & 0xffff;
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xff) << 8) | (b[off + 1] & 0xff);
    }

    private static int i32(byte[] b, int off) {
        return ((b[off] & 0xff) << 24) | ((b[off + 1] & 0xff) << 16)
                | ((b[off + 2] & 0xff) << 8) | (b[off + 3] & 0xff);
    }

    private static void put16(byte[] b, int off, int value) {
        b[off] = (byte) (value >>> 8);
        b[off + 1] = (byte) value;
    }

    private static void put32(byte[] b, int off, int value) {
        b[off] = (byte) (value >>> 24);
        b[off + 1] = (byte) (value >>> 16);
        b[off + 2] = (byte) (value >>> 8);
        b[off + 3] = (byte) value;
    }
}

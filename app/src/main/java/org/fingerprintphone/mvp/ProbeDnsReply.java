package org.fingerprintphone.mvp;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.Map;

/** Answers the temporary TUN's DNS requests using its already validated probe addresses. */
final class ProbeDnsReply {
    private static final int IPV4_HEADER = 20;
    private static final int UDP_HEADER = 8;
    private static final int UDP_PROTOCOL = 17;
    private static final int DNS_PORT = 53;
    private static final int DNS_HEADER = 12;
    private static final int MAX_QUERY = 1232;
    private static final int MAX_REPLY = 512;
    private static final int MAX_NAME = 255;
    private static final int CLASS_IN = 1;
    private static final int TYPE_A = 1;
    private static final int TYPE_AAAA = 28;
    private static final int TYPE_OPT = 41;
    private static final int OPT_HEADER = 11;
    private static final int RECORD_HEADER = 12;
    private static final int FLAG_RD = 0x0100;
    private static final int FLAG_AD = 0x0020;
    private static final int FLAG_CD = 0x0010;
    private static final int FLAG_DO = 0x8000;
    private static final int FLAG_REPLY = 0x8000;

    private ProbeDnsReply() {}

    /** Cache keys are lowercase ASCII hostnames without a trailing dot. */
    static int write(byte[] packet, int length, byte[] reply, Map<String, InetAddress[]> answers) {
        if (packet == null || reply == null || answers == null || length > packet.length
                || length < IPV4_HEADER + UDP_HEADER + DNS_HEADER + 7) return 0;
        int ipHeader = (octet(packet, 0) & 15) * 4;
        if ((octet(packet, 0) >>> 4) != 4 || ipHeader < IPV4_HEADER
                || ipHeader + UDP_HEADER + DNS_HEADER + 7 > length
                || u16(packet, 2) != length || (u16(packet, 6) & 0xbfff) != 0
                || octet(packet, 8) == 0 || octet(packet, 9) != UDP_PROTOCOL
                || u16(packet, 16) != 0xac13 || u16(packet, 18) != 2
                || !validIpv4Options(packet, ipHeader) || checksum(packet, 0, ipHeader, 0) != 0) return 0;

        int udpLength = length - ipHeader;
        if (udpLength > UDP_HEADER + MAX_QUERY || u16(packet, ipHeader + 4) != udpLength
                || u16(packet, ipHeader + 2) != DNS_PORT || u16(packet, ipHeader) == 0
                || (u16(packet, ipHeader + 6) != 0 && udpChecksum(packet, ipHeader, udpLength) != 0)) return 0;

        int dns = ipHeader + UDP_HEADER;
        Question question = parseQuestion(packet, dns, length);
        if (question == null) return 0;
        InetAddress[] cached = answers.get(question.hostname);
        if (cached == null) return 0;

        int addressBytes = question.type == TYPE_A ? 4 : 16;
        int optBytes = question.optFlags < 0 ? 0 : OPT_HEADER;
        int answerStart = DNS_HEADER + question.bytes;
        byte[][] records = new byte[(MAX_REPLY - answerStart - optBytes) / (RECORD_HEADER + addressBytes)][];
        int count = 0;
        for (InetAddress address : cached) {
            if (address == null) return 0;
            byte[] raw = address.getAddress();
            if (raw.length != 4 && raw.length != 16) return 0;
            if (raw.length != addressBytes) continue;
            if (count == records.length) return 0;
            records[count++] = raw;
        }

        int outputDns = IPV4_HEADER + UDP_HEADER;
        int outputLength = outputDns + answerStart + count * (RECORD_HEADER + addressBytes) + optBytes;
        if (reply.length < outputLength) return 0;
        int sourceHigh = u16(packet, 12);
        int sourceLow = u16(packet, 14);
        int sourcePort = u16(packet, ipHeader);
        int ipId = u16(packet, 4);
        int dnsId = u16(packet, dns);
        int dnsFlags = u16(packet, dns + 2);

        // Copy the question before writing the headers so a reusable in-place buffer also works.
        System.arraycopy(packet, dns + DNS_HEADER, reply, outputDns + DNS_HEADER, question.bytes);
        Arrays.fill(reply, 0, outputDns + DNS_HEADER, (byte) 0);
        reply[0] = 0x45;
        putU16(reply, 2, outputLength);
        putU16(reply, 4, ipId);
        putU16(reply, 6, 0x4000);
        reply[8] = 64;
        reply[9] = UDP_PROTOCOL;
        putU16(reply, 12, 0xac13);
        putU16(reply, 14, 2);
        putU16(reply, 16, sourceHigh);
        putU16(reply, 18, sourceLow);
        putU16(reply, IPV4_HEADER, DNS_PORT);
        putU16(reply, IPV4_HEADER + 2, sourcePort);
        int outputUdpLength = outputLength - IPV4_HEADER;
        putU16(reply, IPV4_HEADER + 4, outputUdpLength);

        putU16(reply, outputDns, dnsId);
        putU16(reply, outputDns + 2, FLAG_REPLY | (dnsFlags & (FLAG_RD | FLAG_CD)));
        putU16(reply, outputDns + 4, 1);
        putU16(reply, outputDns + 6, count);
        int cursor = outputDns + answerStart;
        for (int i = 0; i < count; i++) {
            putU16(reply, cursor, 0xc00c); // Name points to the copied question in this reply.
            putU16(reply, cursor + 2, question.type);
            putU16(reply, cursor + 4, CLASS_IN);
            Arrays.fill(reply, cursor + 6, cursor + 10, (byte) 0); // TTL is always zero.
            putU16(reply, cursor + 10, addressBytes);
            System.arraycopy(records[i], 0, reply, cursor + RECORD_HEADER, addressBytes);
            cursor += RECORD_HEADER + addressBytes;
        }
        if (optBytes != 0) {
            putU16(reply, outputDns + 10, 1);
            Arrays.fill(reply, cursor, cursor + OPT_HEADER, (byte) 0);
            putU16(reply, cursor + 1, TYPE_OPT);
            putU16(reply, cursor + 3, MAX_REPLY);
            putU16(reply, cursor + 7, question.optFlags);
        }

        putU16(reply, 10, checksum(reply, 0, IPV4_HEADER, 0));
        int udpChecksum = udpChecksum(reply, IPV4_HEADER, outputUdpLength);
        putU16(reply, IPV4_HEADER + 6, udpChecksum == 0 ? 0xffff : udpChecksum);
        return outputLength;
    }

    private static Question parseQuestion(byte[] packet, int dns, int end) {
        int allowedFlags = FLAG_RD | FLAG_AD | FLAG_CD;
        int additional = u16(packet, dns + 10);
        if ((u16(packet, dns + 2) & ~allowedFlags) != 0 || u16(packet, dns + 4) != 1
                || u16(packet, dns + 6) != 0 || u16(packet, dns + 8) != 0 || additional > 1) return null;

        int start = dns + DNS_HEADER;
        int cursor = start;
        StringBuilder hostname = new StringBuilder();
        while (cursor < end - 4 && cursor - start < MAX_NAME) {
            int labelLength = octet(packet, cursor++);
            if (labelLength == 0) {
                if (hostname.length() == 0 || u16(packet, cursor + 2) != CLASS_IN) return null;
                int type = u16(packet, cursor);
                if (type != TYPE_A && type != TYPE_AAAA) return null;
                int questionEnd = cursor + 4;
                if (additional == 0) {
                    return questionEnd == end ? new Question(hostname.toString(), questionEnd - start, type, -1) : null;
                }
                int optFlags = parseOpt(packet, questionEnd, end);
                return optFlags >= 0 ? new Question(hostname.toString(), questionEnd - start, type, optFlags) : null;
            }
            if (labelLength > 63 || cursor + labelLength >= end - 4
                    || cursor + labelLength - start >= MAX_NAME || octet(packet, cursor) == '-'
                    || octet(packet, cursor + labelLength - 1) == '-') return null;
            if (hostname.length() != 0) hostname.append('.');
            for (int i = 0; i < labelLength; i++) {
                int ch = octet(packet, cursor++);
                if (ch >= 'A' && ch <= 'Z') ch += 'a' - 'A';
                if ((ch < 'a' || ch > 'z') && (ch < '0' || ch > '9') && ch != '-') return null;
                hostname.append((char) ch);
            }
        }
        return null;
    }

    private static int parseOpt(byte[] packet, int start, int end) {
        if (end - start < OPT_HEADER || octet(packet, start) != 0 || u16(packet, start + 1) != TYPE_OPT
                || u16(packet, start + 5) != 0 || end - start - OPT_HEADER != u16(packet, start + 9)) return -1;
        int flags = u16(packet, start + 7);
        if ((flags & ~FLAG_DO) != 0) return -1;
        // Validate framing only. No option code or payload is copied to the response.
        for (int cursor = start + OPT_HEADER; cursor < end;) {
            if (end - cursor < 4) return -1;
            int optionLength = u16(packet, cursor + 2);
            cursor += 4 + optionLength;
            if (cursor > end) return -1;
        }
        return flags;
    }

    private static boolean validIpv4Options(byte[] packet, int end) {
        for (int cursor = IPV4_HEADER; cursor < end;) {
            int type = octet(packet, cursor++);
            if (type == 0) {
                while (cursor < end) if (packet[cursor++] != 0) return false;
                return true;
            }
            if (type == 1) continue;
            if (cursor == end) return false;
            int length = octet(packet, cursor);
            if (length < 2 || cursor + length - 1 > end) return false;
            cursor += length - 1;
        }
        return true;
    }

    private static int udpChecksum(byte[] bytes, int offset, int length) {
        int pseudoHeader = u16(bytes, 12) + u16(bytes, 14) + u16(bytes, 16) + u16(bytes, 18)
                + UDP_PROTOCOL + length;
        return checksum(bytes, offset, length, pseudoHeader);
    }

    private static int checksum(byte[] bytes, int offset, int length, int sum) {
        int end = offset + length;
        for (; offset + 1 < end; offset += 2) sum += u16(bytes, offset);
        if (offset < end) sum += octet(bytes, offset) << 8;
        while (sum > 0xffff) sum = (sum & 0xffff) + (sum >>> 16);
        return (~sum) & 0xffff;
    }

    private static int octet(byte[] bytes, int offset) {
        return bytes[offset] & 0xff;
    }

    private static int u16(byte[] bytes, int offset) {
        return (octet(bytes, offset) << 8) | octet(bytes, offset + 1);
    }

    private static void putU16(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) (value >>> 8);
        bytes[offset + 1] = (byte) value;
    }

    private record Question(String hostname, int bytes, int type, int optFlags) {}
}
